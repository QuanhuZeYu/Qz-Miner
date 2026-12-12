package club.heiqi.qz_miner.chain.client.render;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.LinkedHashSet;
import java.util.Set;

import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.chain.client.ChainPreviewMesh;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.renderer.entity.RenderManager;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

/**
 * 渲染线程持有 shader、VAO 与位置/语义/方向缓冲，GPU 计算距离淡出、生长、语义色和屏幕外扩。
 * mesh 以 quad 表达业务面，上传时展开三角形索引以适配 Angelica GLSM core profile。
 *
 * <p>draw 在原点换基后显式读取并上传相机矩阵，按可信性检查决定本帧绘制；
 * 初始化或矩阵可信性失败锁存不可用状态并交 renderer 选择后续路径；普通绘制异常计数后结束本帧。
 * 帧内绑定和状态由 renderer 围栏恢复，帧外 dispose 自带围栏，GPU 资源经渲染线程释放。</p>
 */
public final class ChainPreviewShaderBackend implements ChainPreviewRenderBackend {

    public static final String ID = "shader";

    private static final int INITIAL_CAPACITY = 16 * 1024;

    /** 顶点属性显式 stride（字节）：core profile 下不依赖 stride=0 的"紧凑"语义。 */
    private static final int POSITION_STRIDE_BYTES = 3 * 4;
    private static final int AUX_STRIDE_BYTES = 4;
    private static final int DIRECTION_STRIDE_BYTES = ChainPreviewMesh.DIRECTION_BYTES_PER_VERTEX;

    private final ChainPreviewShaderProgram program;
    private final ChainPreviewGlFences.Access glAccess;

    /** 程序首次就绪的能力对账日志是否已输出（一次性）。 */
    private boolean programReadyReported;

    /** 页仅持有几何句柄，所有页共用上面的 program 与下面的 staging。 */
    private static final class ShaderPage implements PageResource {

        private int vao;
        private int vbo;
        private int abo;
        private int dbo;
        private int ebo;
        private int indexCount;
        private int vertexCount;
    }

    private final Set<ShaderPage> pages = new LinkedHashSet<ShaderPage>();
    private ShaderPage compatibilityPage;

    private boolean initialized;
    private boolean unavailable;
    private String failureReason = "";
    private long drawFailures;

    /** 相机矩阵回读 / 相乘缓冲（渲染线程复用，零每帧分配）。 */
    private final float[] projectionMatrix = new float[ChainPreviewShaderMatrixMath.MATRIX_ELEMENTS];
    private final float[] modelViewMatrix = new float[ChainPreviewShaderMatrixMath.MATRIX_ELEMENTS];
    private final float[] modelViewProjectionMatrix = new float[ChainPreviewShaderMatrixMath.MATRIX_ELEMENTS];
    /** 最近一次自检的实际 / 期望模长（诊断用；未自检时为 NaN）。 */
    private float matrixTranslationMagnitude = Float.NaN;
    private double matrixExpectedMagnitude = Double.NaN;
    /** 自检失败原因（一次性）；空串表示从未失败。 */
    private String matrixSourceFailure = "";
    /** 旧单页入口的跨度；生产场景统一读取 plan 的全代跨度。 */
    private float compatibilityAppearSpan = -1.0F;

    /** 生长 uniform 复用缓冲：out[0] = uAnimProgress，out[1] = uAppearSpan（每帧零分配）。 */
    private final float[] animationUniform = new float[2];
    /** config 档六槽调色板复用缓冲（每帧零分配；builtin 档直接复用静态精确常量表）。 */
    private final float[][] colorPaletteScratch = new float[ChainPreviewShaderMath.PALETTE_SLOT_COUNT][3];
    /** 相机相对 origin 复用缓冲（double 域相减结果，每帧零分配）。 */
    private final double[] originRelative = new double[3];
    private float framePixelScale;
    private double frameCameraX;
    private double frameCameraY;
    private double frameCameraZ;
    private boolean frameCameraWarp;
    private double frameDirectionSlack = ChainPreviewShaderMatrixMath.TRANSLATION_DIRECTION_SLACK;
    private ChainPreviewDrawPlan.Visuals commonUniformVisuals;
    private float commonUniformSpan = -1.0F;
    private boolean commonUniformDistanceFade;

    /*
     * shader 后端统一使用三角形。Mesh 和 ChainPreviewDrawPlan 继续以 quad 索引为
     * 业务语义，在上传 EBO 时一次性展开为 [a,b,c, a,c,d]。不能在当前 Angelica GLSM +
     * core profile 环境依赖 GL_QUADS；legacy 后端仍保留原始 quad 路径。
     */
    /** 三角形索引展开缓冲（渲染线程复用）。 */
    private int[] triangleIndexScratch;
    private FloatBuffer vertexStaging;
    private IntBuffer indexStaging;
    private ByteBuffer auxStaging;
    private ByteBuffer directionStaging;

    /** buffer 分配 seam：默认走 LWJGL BufferUtils（native 支撑），测试可注入纯 JVM 实现。 */
    interface BufferAllocator {

        FloatBuffer floatBuffer(int capacity);

        IntBuffer intBuffer(int capacity);

        ByteBuffer byteBuffer(int capacity);
    }

    /** 默认分配器在分配调用时加载 LWJGL native。 */
    private static final BufferAllocator LWJGL_ALLOCATOR = new BufferAllocator() {

        @Override
        public FloatBuffer floatBuffer(int capacity) {
            return BufferUtils.createFloatBuffer(capacity);
        }

        @Override
        public IntBuffer intBuffer(int capacity) {
            return BufferUtils.createIntBuffer(capacity);
        }

        @Override
        public ByteBuffer byteBuffer(int capacity) {
            return BufferUtils.createByteBuffer(capacity);
        }
    };

    private final BufferAllocator allocator;

    /**
     * T50 运行时属性槽位（链接后查询得到；0/1/2 只是「请求」而非事实）。
     *
     * <p>真机实测：{@code glBindAttribLocation} 无错返回却不生效，驱动把 {@code aPos} 分到槽位 1、
     * {@code aAux} 分到槽位 2。此前按 0/1/2 硬编码写指针，等于让 GPU 把 <b>aux 的 uint8 字节值当
     * 顶点坐标</b>读——几何整体落进 [0,1]³，而数据/绑定/矩阵回读全部自洽，只剩画面上
     * 「瞄准方块上的一小块色斑」。</p>
     */
    private int attributePosition = -1;
    private int attributeAux = -1;
    private int attributeDirection = -1;

    public ChainPreviewShaderBackend() {
        this(new ChainPreviewShaderProgram(), LWJGL_ALLOCATOR, ChainPreviewGlFences.LWJGL);
    }

    ChainPreviewShaderBackend(ChainPreviewShaderProgram program) {
        this(program, LWJGL_ALLOCATOR);
    }

    ChainPreviewShaderBackend(ChainPreviewShaderProgram program, BufferAllocator allocator) {
        this(program, allocator, ChainPreviewGlFences.LWJGL);
    }

    private ChainPreviewShaderBackend(
            ChainPreviewShaderProgram program, BufferAllocator allocator, ChainPreviewGlFences.Access glAccess) {
        this.program = program;
        this.allocator = allocator;
        this.glAccess = glAccess == null ? ChainPreviewGlFences.LWJGL : glAccess;
    }

    /**
     * renderer 的反射 seam（render-core 已裁定）。
     *
     * @return 全新后端实例；未初始化，失败也要等 ensureReady 才知道
     */
    public static ChainPreviewRenderBackend create() {
        return new ChainPreviewShaderBackend();
    }

    /** 页释放沿覆盖层的统一绑定访问点，program 仍由一个后端独占。 */
    public static ChainPreviewRenderBackend create(ChainPreviewGlFences.Access glAccess) {
        return new ChainPreviewShaderBackend(new ChainPreviewShaderProgram(), LWJGL_ALLOCATOR, glAccess);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean usesCpuColors() {
        return false;
    }

    /**
     * 惰性初始化；<b>任一步失败（含 draw 期矩阵自检失败）之后恒返回 false</b>，不每帧重试。
     *
     * <p>两个分支的顺序不可交换：{@code unavailable} 必须先判。矩阵自检发生在 draw 内（只有那里
     * 拿得到「已 glTranslated 的 modelview」），它只能把后端置为一次性不可用；renderer 下一帧经
     * {@code ensureReadyBackend()} 读到 false 后走既有的一次性永久回退 legacy 路径。</p>
     */
    @Override
    public boolean ensureReady() {
        if (unavailable || program.isUnavailable()) {
            return false;
        }
        if (initialized) {
            return true;
        }
        try {
            if (!program.ensureReady()) {
                unavailable = true;
                failureReason = program.getLastFailureMessage().isEmpty()
                        ? "着色器程序不可用" : program.getLastFailureMessage();
                return false;
            }
            // 写 VAO 前解析驱动实际分配的属性槽位。
            resolveAttributeBindings();
            initialized = true;
            failureReason = "";
            reportProgramReady();
            return true;
        } catch (Throwable failure) {
            unavailable = true;
            failureReason = failure.getClass().getSimpleName() + ": " + String.valueOf(failure.getMessage());
            program.dispose();
            return false;
        }
    }

    @Override
    public PageResource preparePage(ChainPreviewMesh mesh, PageResource previous, boolean topologyChanged) {
        if (mesh == null || mesh.isEmpty() || !ensureReady()) {
            return null;
        }
        ShaderPage old = previous instanceof ShaderPage ? (ShaderPage) previous : null;
        if (!topologyChanged && old != null && pages.contains(old)) {
            // shader 颜色由 uniform 计算，视觉刷新无需改写任何几何缓冲。
            return old;
        }
        ShaderPage page = new ShaderPage();
        pages.add(page);
        int previousArrayBuffer = 0;
        boolean arrayBufferCaptured = false;
        try {
            previousArrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
            arrayBufferCaptured = true;
            page.vao = GL30.glGenVertexArrays();
            page.vbo = GL15.glGenBuffers();
            page.abo = GL15.glGenBuffers();
            page.dbo = GL15.glGenBuffers();
            page.ebo = GL15.glGenBuffers();
            GL30.glBindVertexArray(page.vao);

            int vertexFloatCount = mesh.getVertexFloatCount();
            page.vertexCount = vertexFloatCount / 3;
            page.indexCount = expandQuadsToTriangles(mesh.indexArray(), mesh.getIndexCount());
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, page.vbo);
            // 保留 Angelica 已验证的页内 orphan + offset 0 全量写入，不追加到整场景大缓冲。
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, calculateNewCapacity(vertexFloatCount * 4),
                GL15.GL_DYNAMIC_DRAW);
            vertexStaging = prepareFloatBuffer(vertexStaging, mesh.vertexArray(), vertexFloatCount);
            GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, 0, vertexStaging);
            uploadAux(page, mesh.isAuxAvailable() ? mesh.auxArray() : null, page.vertexCount);
            uploadDirections(page, mesh.isDirectionAvailable() ? mesh.directionArray() : null, page.vertexCount);

            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, page.ebo);
            GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, calculateNewCapacity(page.indexCount * 4),
                GL15.GL_DYNAMIC_DRAW);
            indexStaging = prepareIntBuffer(indexStaging, triangleIndexScratch, page.indexCount);
            GL15.glBufferSubData(GL15.GL_ELEMENT_ARRAY_BUFFER, 0, indexStaging);
            bindVertexLayout(page);
            return page;
        } catch (Throwable failure) {
            unavailable = true;
            failureReason = failure.getClass().getSimpleName() + ": " + String.valueOf(failure.getMessage());
            releasePage(page);
            return null;
        } finally {
            try {
                GL30.glBindVertexArray(0);
                // ARRAY_BUFFER 不属于 VAO，显式恢复以保持 Angelica GLSM 缓存与真实绑定一致。
                if (arrayBufferCaptured) {
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previousArrayBuffer);
                }
            } catch (Throwable ignored) {
                // 上下文失效时交由帧围栏静默收口，不覆盖已锁存的上传失败。
            }
        }
    }

    /** 保留单页兼容入口；生产 renderer 只使用 preparePage/drawPage。 */
    @Override
    public void uploadTopology(ChainPreviewMesh mesh) {
        if (mesh == null || mesh.isEmpty()) {
            if (compatibilityPage != null) {
                compatibilityPage.indexCount = 0;
            }
            compatibilityAppearSpan = -1.0F;
            return;
        }
        ShaderPage next = (ShaderPage) preparePage(mesh, null, true);
        if (next == null) {
            return;
        }
        releasePage(compatibilityPage);
        compatibilityPage = next;
        compatibilityAppearSpan = maxAppearOrder(mesh.isAuxAvailable() ? mesh.auxArray() : null, mesh.getVertexCount());
    }

    /** shader 路径不消费 CPU 颜色流，视觉由共享 uniform 更新。 */
    @Override
    public boolean uploadColors(ChainPreviewMesh mesh) {
        return false;
    }

    @Override
    public void draw(ChainPreviewDrawPlan plan) {
        if (plan == null || compatibilityPage == null || compatibilityPage.indexCount <= 0
                || plan.getVisibleIndexCount() <= 0) {
            return;
        }
        beginFrame();
        drawPage(compatibilityPage, plan);
    }

    @Override
    public void beginFrame() {
        if (!initialized || unavailable || program.isUnavailable()) {
            // 未就绪或已降级的后端没有相机工作，不能触发游戏全局渲染状态初始化。
            return;
        }
        beginFrame(RenderManager.renderPosX, RenderManager.renderPosY, RenderManager.renderPosZ);
        frameCameraWarp = vanillaCameraWarpActive();
        frameDirectionSlack = translationDirectionSlack();
    }

    @Override
    public void beginFrame(double cameraX, double cameraY, double cameraZ) {
        frameCameraX = cameraX;
        frameCameraY = cameraY;
        frameCameraZ = cameraZ;
        frameCameraWarp = false;
        frameDirectionSlack = ChainPreviewShaderMatrixMath.TRANSLATION_DIRECTION_SLACK;
        commonUniformVisuals = null;
        if (initialized && !unavailable) {
            // 所有页和 pass 共用一个视口采样，不把 GL_VIEWPORT 查询放大到页数。
            framePixelScale = program.readPixelScale();
        }
    }

    @Override
    public void drawPage(PageResource resource, ChainPreviewDrawPlan plan) {
        ShaderPage page = resource instanceof ShaderPage ? (ShaderPage) resource : null;
        if (!initialized || unavailable || page == null || !pages.contains(page)
                || page.indexCount <= 0 || plan == null) {
            return;
        }
        int visibleIndexCount = plan.getVisibleIndexCount();
        if (visibleIndexCount <= 0) {
            return;
        }
        int indexOffset = Math.max(0, plan.getIndexOffset());
        // plan 仍以 quad 索引描述可见范围；shader EBO 已逐 quad 展开为 6 个三角形索引。
        indexOffset = indexOffset / 4 * 6;
        visibleIndexCount = visibleIndexCount / 4 * 6;
        if (indexOffset + visibleIndexCount > page.indexCount) {
            visibleIndexCount = page.indexCount - indexOffset;
            if (visibleIndexCount <= 0) {
                return;
            }
        }

        int previousProgram = 0;
        int previousArrayBuffer = 0;
        boolean arrayBufferCaptured = false;
        try {
            // GL_CURRENT_PROGRAM 由此处显式保存和恢复。
            previousProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
            program.use();
            if (program.isUnavailable()) {
                unavailable = true;
                failureReason = program.getLastFailureMessage();
                return;
            }
            if (!applyUniforms(plan)) {
                // 相机矩阵来源不可信：本帧不画（绝不留错误空间的一帧）。后端已被置为一次性不可用，
                // 下一帧由 renderer 既有的 ensureReadyBackend() 永久回退 legacy。
                return;
            }

            GL30.glBindVertexArray(page.vao);
            // core profile + GLSM 下每页每帧重设属性布局，不能依赖外部路径后的 VAO 缓存。
            previousArrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
            arrayBufferCaptured = true;
            bindVertexLayout(page);
            GL20.glEnableVertexAttribArray(attributePosition);
            GL20.glEnableVertexAttribArray(attributeAux);
            GL20.glEnableVertexAttribArray(attributeDirection);
            int primitive = GL11.GL_TRIANGLES;
            GL11.glDrawElements(
                primitive,
                visibleIndexCount,
                GL11.GL_UNSIGNED_INT,
                (long) indexOffset * 4L);
            // attrib 的 enable 状态属于 VAO：必须在自绑 VAO 还绑定时成对关闭，
            // 否则关掉的是外部默认 VAO 的 attrib 数组（D1）。
            GL20.glDisableVertexAttribArray(attributeDirection);
            GL20.glDisableVertexAttribArray(attributeAux);
            GL20.glDisableVertexAttribArray(attributePosition);
            GL30.glBindVertexArray(0);
        } catch (Throwable failure) {
            // 渲染帧不得因着色器路径抛异常：计数并让本帧静默结束，下一帧仍可绘制。
            drawFailures++;
            if (failureReason.isEmpty()) {
                failureReason = failure.getClass().getSimpleName() + ": " + String.valueOf(failure.getMessage());
            }
        } finally {
            // 异常路径也必须还回进入前的 program 绑定，否则残留本程序影响后续原版渲染。
            try {
                GL30.glBindVertexArray(0);
                if (arrayBufferCaptured) {
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previousArrayBuffer);
                }
            } catch (Throwable ignored) {
                // 绑定恢复失败不影响下面独立恢复 program。
            }
            try {
                GL20.glUseProgram(previousProgram);
            } catch (Throwable ignored) {
                // GL 不可用时无需恢复。
            }
        }
    }


    @Override
    public void dispose() {
        while (!pages.isEmpty()) {
            releasePage(pages.iterator().next());
        }
        compatibilityPage = null;
        compatibilityAppearSpan = -1.0F;
        commonUniformVisuals = null;
        framePixelScale = 0.0F;
        program.dispose();
        vertexStaging = null;
        indexStaging = null;
        auxStaging = null;
        directionStaging = null;
        undefinedAuxStaging = null;
        triangleIndexScratch = null;
        initialized = false;
        unavailable = false;
        programReadyReported = false;
        failureReason = "";
        drawFailures = 0L;
        attributePosition = -1;
        attributeAux = -1;
        attributeDirection = -1;
        matrixSourceFailure = "";
        matrixTranslationMagnitude = Float.NaN;
        matrixExpectedMagnitude = Double.NaN;
    }

    @Override
    public String describe() {
        return ID + "{program=" + program.getProgramId()
            + ", pages=" + pages.size()
            + ", initialized=" + initialized
            + ", unavailable=" + unavailable
            + ", drawFailures=" + drawFailures
            + ", matrix=" + describeMatrixSource()
            + ", " + program.describePixelScaleCache()
            + ", " + program.getCapabilityReport()
            + ", failure=" + failureReason + "}";
    }

    /**
     * T49：程序首次就绪时打一条 INFO，把「必备全齐 + 能力型缺失清单」落到真机日志。
     *
     * <p>为什么必须打：能力型 uniform 缺失是「该能力关闭」的正常表现，但若没有对账日志，
     * 它与「shader 根本没生效」在观感上完全一样。一次性输出，常态零开销。</p>
     */
    private void reportProgramReady() {
        if (programReadyReported) {
            return;
        }
        programReadyReported = true;
        try {
            MyMod.LOG.info("[ChainPreview] shader program ready: requiredUniforms="
                + ChainPreviewShaderProgram.requiredUniforms().length
                + ", " + program.getCapabilityReport());
        } catch (Throwable ignored) {
            // 诊断日志不得影响渲染帧。
        }
    }

    /**
     * 相机矩阵来源诊断：正常时给出「读到的平移列模长 / 期望模长」，自检失败时给出原因。
     *
     * <p>真机若再出现「画进错误空间」，这一行可直接读出矩阵栈是否被更新（T48c-A 的可观测性目标）。</p>
     *
     * @return describe 片段
     */
    private String describeMatrixSource() {
        if (!matrixSourceFailure.isEmpty()) {
            return "untrusted(" + matrixSourceFailure + ")";
        }
        if (Float.isNaN(matrixTranslationMagnitude)) {
            return "unchecked";
        }
        return "translation=" + matrixTranslationMagnitude + "/expected=" + matrixExpectedMagnitude;
    }

    // ---------------------------------------------------------------- plan → uniform 数值（纯函数）

    /*
     * 为什么把「接线」下沉成纯函数：uniform 组接线的判据本应是「给定 plan 是否产出正确的值」，
     * 而不是「源码里有没有写 plan.getXxx()」——后者重命名即误报、改系数却照样绿。以下函数就是
     * applyUniforms 实际调用的那几段计算，不含 GL，可在 headless 下逐值断言（见
     * ChainPreviewShaderOutlineTest / GrowthWidthTest / SemanticColorTest / FadeAlphaTest）。
     * 参数里的复用缓冲是每帧零分配的实现细节：调用方持有，函数只写不建。
     */

    /**
     * 描边宽度 uniform（{@code uOutlineWidthPx}）的取值：只有 OUTLINE 的描边壳段非 0。
     *
     * <p>xray（默认）/ occlude / OUTLINE 主体段一律精确 0 ⇒ 顶点位移矩阵恒等、逐值等于启用描边前；
     * 壳段宽度还要经 host 侧收敛（{@link ChainPreviewShaderMath#outlineWidthPx(float)}：上限 8px、
     * NaN / 负值 → 0），不把非法值送进 uniform。</p>
     *
     * @param plan 当前 draw plan（draw 入口已拒绝 null）
     * @return {@code [0, MAX_OUTLINE_WIDTH_PX]} 的物理像素宽度
     */
    static float outlineWidthFor(ChainPreviewDrawPlan plan) {
        if (!plan.isOutlineShell()) {
            return 0.0F;
        }
        return ChainPreviewShaderMath.outlineWidthPx(plan.getOutlineWidthPx());
    }

    /**
     * 写入生长完成度与真实目标总数。appearSpan 为最大序号，缺少 aux 时为负数。
     * 动画完成后仍保留总数，供静止态连锁序亮度归一化使用；非法进度取全部可见。
     *
     * @param plan 当前绘制计划
     * @param appearSpan 同代最大出现序号，负值表示缺少 aux
     * @param out 至少两项，依次接收 uAnimProgress 与 uAppearSpan
     */
    static void growthUniforms(ChainPreviewDrawPlan plan, float appearSpan, float[] out) {
        float orderCount = appearSpan >= 0.0F ? appearSpan + 1.0F : 0.0F;
        float animationU = plan.getAnimationU();
        // 总数同时服务生长与静止态序号亮度，零表示缺少序号信息。
        out[1] = orderCount;
        out[0] = (orderCount <= 0.0F || animationU >= ChainPreviewDrawPlan.ANIMATION_COMPLETE)
            ? 1.0F
            : clamp01(animationU);
    }

    /**
     * builtin 返回静态只读精确调色板，CHAIN 保留 legacy 的 float 基色精度。
     * config 按 int RGB 写入调用方复用缓冲。
     *
     * @return 六槽 RGB 表；builtin 返回值由调用方只读使用
     */
    static float[][] paletteUniforms(ChainPreviewDrawPlan plan, float[][] configScratch) {
        if (!ChainPreviewShaderMath.COLOR_SOURCE_CONFIG.equals(plan.getColorSourceId())) {
            return ChainPreviewShaderMath.builtinColorTable();
        }
        fillSemanticColor(configScratch[ChainPreviewShaderMath.PALETTE_CHAIN], plan.getColorChain());
        fillSemanticColor(configScratch[ChainPreviewShaderMath.PALETTE_AREA], plan.getColorArea());
        fillSemanticColor(configScratch[ChainPreviewShaderMath.PALETTE_INTERACT], plan.getColorInteract());
        fillSemanticColor(configScratch[ChainPreviewShaderMath.PALETTE_SECONDARY], plan.getColorSecondary());
        fillSemanticColor(configScratch[ChainPreviewShaderMath.PALETTE_REMOTE], plan.getColorRemote());
        fillSemanticColor(configScratch[ChainPreviewShaderMath.PALETTE_TRUNCATED], plan.getColorTruncated());
        return configScratch;
    }

    /** int RGB → 0..1 三通道（按 8bit 量化），写入长度 3 的复用槽位。 */
    private static void fillSemanticColor(float[] slot, int rgb) {
        slot[0] = ChainPreviewShaderMath.colorChannel(rgb, 16);
        slot[1] = ChainPreviewShaderMath.colorChannel(rgb, 8);
        slot[2] = ChainPreviewShaderMath.colorChannel(rgb, 0);
    }

    /** @return 按程序写入边界规则收窄的全局包络，NaN 取不透明 */
    static float fadeAlphaFor(ChainPreviewDrawPlan plan) {
        return ChainPreviewShaderProgram.sanitizeFadeAlpha(plan.getFadeAlpha());
    }

    /** @return 按共享数学规则收窄的连锁序 rgb 权重下限，恒等值关闭该乘色能力 */
    static float orderMinBrightnessFor(ChainPreviewDrawPlan plan) {
        return ChainPreviewShaderMath.orderMinBrightness(plan.getOrderMinBrightness());
    }

    /** @return 主体内部格线 rgb 系数，非法值取恒等；贯通管面、描边与 alpha 各沿自身路径 */
    static float interiorDimFor(ChainPreviewDrawPlan plan) {
        return ChainPreviewShaderMath.interiorDim(plan.getInteriorDim());
    }

    /**
     * 取本帧 plan origin，与 renderer 换基及 legacy 使用同源原点。
     * 在 double 域减相机世界坐标后再收窄为 float，保留大坐标下的局部精度。
     *
     * @param out 至少三项，依次接收相机相对 X/Y/Z
     */
    static void originRelativeTo(
            ChainPreviewDrawPlan plan, double renderPosX, double renderPosY, double renderPosZ, double[] out) {
        out[0] = (double) plan.getOriginX() - renderPosX;
        out[1] = (double) plan.getOriginY() - renderPosY;
        out[2] = (double) plan.getOriginZ() - renderPosZ;
    }

    /**
     * 原版相机扭曲是否生效（纯判定）：{@code timeInPortal} 与 {@code prevTimeInPortal} 任一 &gt; 0。
     *
     * <p>必须看 prev：渲染用的是两者的插值，只看当前值会漏掉首末过渡帧
     * （{@code EntityPlayerSP:136} 每 tick 同步 prev）⇒ 过渡帧被误判为「矩阵失同步」⇒ 永久回退
     * legacy（比原缺陷更重）。读取客户端状态的那一层见 {@link #vanillaCameraWarpActive()}。</p>
     *
     * @param timeInPortal     当前 tick 的传送门扭曲强度
     * @param prevTimeInPortal 上一 tick 的传送门扭曲强度
     * @return 是否处于原版相机扭曲状态
     */
    static boolean cameraWarpActive(float timeInPortal, float prevTimeInPortal) {
        return timeInPortal > 0.0F || prevTimeInPortal > 0.0F;
    }

    // ---------------------------------------------------------------- 内部

    /**
     * 逐帧 uniform：相机矩阵、距离淡出曲线（与 CPU 端 alphaFor 同形）、最小宽度、生长与调色板。
     *
     * <p>相机相对原点取 <b>plan 的 origin</b>（renderer 的 {@code glTranslated} 与 legacy 后端都用它），
     * 在 CPU 侧用 double 相减，避免大坐标在 GPU 端相减丢精度。</p>
     *
     * @return 相机矩阵来源是否可信；false 表示本帧不得绘制（后端已置一次性不可用）
     */
    private boolean applyUniforms(ChainPreviewDrawPlan plan) {
        originRelativeTo(plan, frameCameraX, frameCameraY, frameCameraZ,
            originRelative);
        double originRelativeX = originRelative[0];
        double originRelativeY = originRelative[1];
        double originRelativeZ = originRelative[2];
        program.setOriginRel((float) originRelativeX, (float) originRelativeY, (float) originRelativeZ);

        if (!uploadCameraMatrices(plan, originRelativeX, originRelativeY, originRelativeZ)) {
            return false;
        }
        float globalSpan = plan.getAppearSpan();
        float span = globalSpan >= 0.0F ? globalSpan : compatibilityAppearSpan;
        if (commonUniformVisuals != null && commonUniformVisuals.equals(plan.getVisuals())
                && commonUniformSpan == span && commonUniformDistanceFade == plan.isDistanceFadeEnabled()) {
            return true;
        }
        applyCommonUniforms(plan, span);
        if (program.isUnavailable()) {
            unavailable = true;
            failureReason = program.getLastFailureMessage();
            return false;
        }
        commonUniformVisuals = plan.getVisuals();
        commonUniformSpan = span;
        commonUniformDistanceFade = plan.isDistanceFadeEnabled();
        return true;
    }

    /** 同一 pass 的公共视觉只写一次，后续页仅更新换基原点与矩阵。 */
    private void applyCommonUniforms(ChainPreviewDrawPlan plan, float span) {
        program.setFadeCurve(
            plan.getFadeStartRadius(),
            plan.getFadeEndRadius(),
            plan.getAlphaEnd(),
            plan.getAlphaStart());
        program.setMinScreenWidthPx(plan.getMinScreenWidthPx());
        program.setBarThickness(plan.getBarThickness());
        program.setPixelScale(framePixelScale);

        // 序号总数语义（T13-D1）与 u >= 1 的整段可见出口都折进 growthUniforms（纯函数，可 headless 断言）。
        growthUniforms(plan, span, animationUniform);
        program.setAnimation(animationUniform[0], animationUniform[1]);

        // 淡入淡出包络（B3.2 / L5）：与距离淡出、逐波生长相乘得到最终 alpha。
        // 默认档 getFadeAlpha() == 1 ⇒ 逐值等于启用动画前（乘 1 不改变结果）。
        program.setFadeAlpha(fadeAlphaFor(plan));

        // B3.x 真描边：只有 OUTLINE 的**描边壳段**传非 0 宽度。
        // xray（默认）/ occlude / OUTLINE 主体段一律 0 ⇒ 顶点位移矩阵恒等，逐值等于现状。
        program.setOutlineWidthPx(outlineWidthFor(plan));

        // 面朝向明暗：默认关闭传 0，GLSL 侧整段乘色分支不执行 ⇒ 逐字节等于现状。
        program.setFaceShading(plan.isFaceShadingEnabled() ? 1.0F : 0.0F);

        // 连锁序渐弱（appearOrder 亮度权重）：默认档 0.55，只乘颜色亮度（alpha 不受影响）；
        // 传 1.0 时 GLSL 完全不进入该分支。
        program.setOrderMinBrightness(orderMinBrightnessFor(plan));

        // 内部结构压暗（"外轮廓强 / 内部格线弱"）：默认档 0.65，只乘内部格线的颜色 rgb
        // （alpha 不受影响）；传 1.0 时 GLSL 完全不进入该分支。描边 pass 侧另有互斥门控。
        program.setInteriorDim(interiorDimFor(plan));

        // 调色板：builtin 档传内置六色表，CHAIN 槽是精确基线常量 (0.25, 0.9, 1.0)，
        // 逐位等于 legacy 颜色流（不经 int 往返，避免 0.9 → 230/255 的 8bit 量化色差）；
        // 其余五槽是本轮新增的按大模式区分色（显式 0xRRGGBB，/255 换算）。
        applyColorPalette(plan);
    }

    /**
     * 读取固定管线矩阵（只在 renderer 的 {@code glTranslated} 之后调用）→ CPU 4×4 相乘 → 上传
     * {@code uModelView} / {@code uModelViewProjection}，并对 modelview 平移列做自检。
     *
     * <p>被弃用的内建 {@code gl_ModelViewProjectionMatrix} 在真机（Angelica GLSM 用生成着色器
     * 模拟固定管线 + {@code use_no_error_g_l_context=true}）下与真实相机矩阵失同步，这是 T48c-A
     * 的根因位点：显式矩阵让「实际用到的矩阵」可读、可断言、可自检。</p>
     *
     * @param plan            当前 draw plan（用于读取 origin）
     * @param originRelativeX 相机相对 origin X（已在 double 域算出，期望模长复用同一组值）
     * @param originRelativeY 相机相对 origin Y
     * @param originRelativeZ 相机相对 origin Z
     * @return 矩阵来源是否可信
     */
    private boolean uploadCameraMatrices(
            ChainPreviewDrawPlan plan,
            double originRelativeX, double originRelativeY, double originRelativeZ) {
        if (!program.readCameraMatrices(projectionMatrix, modelViewMatrix)) {
            markMatrixSourceUntrusted("矩阵读取失败");
            return false;
        }
        ChainPreviewShaderMatrixMath.multiply4x4(
            modelViewProjectionMatrix, projectionMatrix, modelViewMatrix);

        // 自检（纯数值，不额外查询 GL）：T48c-C 加固后为四项 —— 投影可信（有限 / [0][0]、[1][1] > 0 /
        // 行列式非退化）→ 线性部分刚性（三列单位长度且两两正交，挡塌缩与 2× 缩放）→ 平移列模长
        // （挡单位阵/陈旧平移）→ 平移-线性一致性（挡「平移被搬到别的轴」）。原版相机扭曲期间
        // （传送门 / 反胃）modelview 合法地非刚性，见 vanillaCameraWarpActive()。
        boolean cameraWarpActive = frameCameraWarp;
        double expected = ChainPreviewShaderMatrixMath.magnitude(
            originRelativeX, originRelativeY, originRelativeZ);
        float actual = ChainPreviewShaderMatrixMath.translationMagnitude(modelViewMatrix);
        matrixTranslationMagnitude = actual;
        matrixExpectedMagnitude = expected;
        ChainPreviewShaderMatrixMath.MatrixVerdict verdict = ChainPreviewShaderMatrixMath.verifyCameraMatrices(
            projectionMatrix, modelViewMatrix,
            originRelativeX, originRelativeY, originRelativeZ,
            cameraWarpActive, frameDirectionSlack);
        if (verdict != ChainPreviewShaderMatrixMath.MatrixVerdict.TRUSTWORTHY) {
            markMatrixSourceUntrusted(describeVerdict(verdict, actual, expected));
            return false;
        }

        // 硬矩阵：uModelViewProjection 决定 gl_Position，缺它必然全错（顶点塌到原点，而后端自检读的是
        // 驱动矩阵，查不出来）⇒ 上传失败即放弃本帧并回退（T48c-C）。
        if (!program.setModelViewProjection(modelViewProjectionMatrix)) {
            markMatrixSourceUntrusted("uModelViewProjection 未上传（location < 0 或 GL 失败）");
            return false;
        }
        // uModelView 决定方向外扩的像素/世界尺度，作为必备矩阵验证上传结果。
        if (!program.setModelView(modelViewMatrix)) {
            markMatrixSourceUntrusted("uModelView 未上传（location < 0 或 GL 失败）");
            return false;
        }

        return true;
    }

    /**
     * 自检结论 → 诊断文本。
     *
     * @param verdict  结论（非 TRUSTWORTHY）
     * @param actual   实测平移列模长
     * @param expected 期望平移列模长
     * @return 人类可读原因
     */
    private static String describeVerdict(
            ChainPreviewShaderMatrixMath.MatrixVerdict verdict, float actual, double expected) {
        switch (verdict) {
            case PROJECTION_UNTRUSTED:
                return "投影矩阵不可信（非有限 / [0][0] 或 [1][1] <= 0 / 行列式退化）";
            case LINEAR_PART_NOT_RIGID:
                return "modelview 线性部分非刚性（长度或正交性超容差）";
            case TRANSLATION_MISMATCH:
                return "FFP 矩阵栈平移列模长 " + actual + " 与期望 " + expected + " 不符";
            case TRANSLATION_DIRECTION_MISMATCH:
                return "平移列与线性部分 × 相机相对原点不一致（平移方向异常）";
            default:
                return "矩阵来源不可信";
        }
    }

    /**
     * 原版相机扭曲（下界传送门 / 反胃药水）是否生效。
     *
     * <p>{@code EntityPlayerSP.timeInPortal > 0} 时 {@code EntityRenderer.setupCameraTransform:710-712}
     * 会对 modelview 施加 {@code glRotatef → glScalef(1/f3, 1, 1) → glRotatef}</p>，即<b>非均匀缩放</b>
     * ⇒ 线性部分合法地非刚性、平移-线性一致性也不再成立（被缩放）。此时跳过刚性/方向两项判据，
     * 否则会把正常相机状态判成不可用并<b>永久回退</b> legacy（误判代价比原缺陷更重）。
     *
     * <p>判定本体是 {@link #cameraWarpActive(float, float)}：{@code timeInPortal} 与
     * {@code prevTimeInPortal} 任一 &gt; 0 即生效（渲染用的是两者的插值，只看当前值会漏掉首末
     * 过渡帧——{@code EntityPlayerSP:136} 每 tick 同步 prev）。</p>
     *
     * @return 是否处于原版相机扭曲状态；取不到客户端状态时按 false（保持既有严格度）
     */
    private static boolean vanillaCameraWarpActive() {
        try {
            Minecraft minecraft = Minecraft.getMinecraft();
            EntityPlayerSP player = minecraft == null ? null : minecraft.thePlayer;
            if (player == null) {
                return false;
            }
            return cameraWarpActive(player.timeInPortal, player.prevTimeInPortal);
        } catch (Throwable failure) {
            // 客户端状态不可读（生命周期早期 / 非客户端线程）不得影响渲染帧。
            return false;
        }
    }

    /** vanilla 第三人称相机拉回上限（{@code EntityRenderer.thirdPersonDistance} 默认 4.0F，且为 private）。 */
    private static final float VANILLA_THIRD_PERSON_DISTANCE_MAX = 4.0F;

    /**
     * 平移方向一致性容差：第一人称 {@link ChainPreviewShaderMatrixMath#TRANSLATION_DIRECTION_SLACK}
     * （6.0 格），第三人称再加 vanilla 拉回上限 4.0 格。
     *
     * <p>为什么第三人称要放宽：{@code orientCamera} 会把相机沿视线拉回
     * {@code thirdPersonDistance}（默认 4.0，{@code EntityRenderer:575/629}），这段相机空间平移
     * 会原样进入 modelview 的平移列 ⇒ 残差 ≈ 拉回距离 + bob + 眼位偏移。若统一用 6.0，
     * 拉回距离被宿主/模组推大时会把正常相机判成不一致并<b>永久回退</b> legacy（比原缺陷更轻但仍
     * 属误判）；第一人称则保持 6.0 的判别力。</p>
     *
     * <p>{@code thirdPersonDistance} 是 private 字段无法读取，且渲染用的是它的插值
     * {@code thirdPersonDistanceTemp}；这里用默认上限 4.0 作为预算。读不到客户端状态时按第三人称
     * （更宽松）处理——误判代价不对称。</p>
     *
     * @return 方向一致性容差（格）
     */
    private static double translationDirectionSlack() {
        double pullback;
        try {
            Minecraft minecraft = Minecraft.getMinecraft();
            boolean thirdPerson = minecraft != null && minecraft.gameSettings != null
                    && minecraft.gameSettings.thirdPersonView > 0;
            pullback = thirdPerson ? VANILLA_THIRD_PERSON_DISTANCE_MAX : 0.0D;
        } catch (Throwable failure) {
            pullback = VANILLA_THIRD_PERSON_DISTANCE_MAX;
        }
        return ChainPreviewShaderMatrixMath.TRANSLATION_DIRECTION_SLACK + pullback;
    }

    /** 锁存矩阵失败原因并停止本帧；renderer 后续按 ensureReady 结果选择回退路径。 */
    private void markMatrixSourceUntrusted(String reason) {
        unavailable = true;
        matrixSourceFailure = reason;
        if (failureReason.isEmpty()) {
            failureReason = reason;
        }
    }

    /** 按 paletteUniforms 的精度规则上传六槽顶点着色器调色板。 */
    private void applyColorPalette(ChainPreviewDrawPlan plan) {
        float[][] palette = paletteUniforms(plan, colorPaletteScratch);
        for (int slot = ChainPreviewShaderMath.PALETTE_CHAIN;
                slot <= ChainPreviewShaderMath.PALETTE_TRUNCATED; slot++) {
            float[] rgb = palette[slot];
            program.setSemanticColor(slot, rgb[0], rgb[1], rgb[2]);
        }
    }

    private void uploadAux(ShaderPage page, byte[] aux, int vertexCount) {
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, page.abo);
        int required = Math.max(vertexCount * ChainPreviewMesh.AUX_BYTES_PER_VERTEX, 1);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, calculateNewCapacity(required), GL15.GL_DYNAMIC_DRAW);
        if (aux == null || aux.length < required) {
            undefinedAuxStaging = prepareUndefinedBuffer(undefinedAuxStaging, required, allocator);
            GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, 0, requireDirect(undefinedAuxStaging));
        } else {
            auxStaging = prepareByteBuffer(auxStaging, aux);
            GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, 0, requireDirect(auxStaging));
        }
    }

    /** 每页方向流同样 orphan 后从 offset 0 写入，缺失时填零。 */
    private void uploadDirections(ShaderPage page, byte[] directions, int vertexCount) {
        int bytes = vertexCount * ChainPreviewMesh.DIRECTION_BYTES_PER_VERTEX;
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, page.dbo);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, calculateNewCapacity(bytes), GL15.GL_DYNAMIC_DRAW);
        if (directions != null && directions.length >= bytes) {
            directionStaging = prepareDirectionBuffer(directionStaging, directions, bytes);
        } else {
            directionStaging = prepareZeroDirectionBuffer(directionStaging, bytes);
        }
        GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, 0, requireDirect(directionStaging));
    }

    /** 方向 staging：整段复用，避免每代分配。 */
    private ByteBuffer prepareDirectionBuffer(ByteBuffer buffer, byte[] source, int count) {
        int required = Math.max(count, 1);
        if (buffer == null || buffer.capacity() < required) {
            buffer = allocator.byteBuffer(calculateElementCapacity(required));
        }
        buffer.clear();
        buffer.put(source, 0, count);
        buffer.flip();
        return buffer;
    }

    /** 全零 staging（方向流缺失时的降级）；零方向顶点在着色器里恒等退化。 */
    private ByteBuffer prepareZeroDirectionBuffer(ByteBuffer buffer, int count) {
        int required = Math.max(count, 1);
        if (buffer == null || buffer.capacity() < required) {
            buffer = allocator.byteBuffer(calculateElementCapacity(required));
        }
        buffer.clear();
        for (int index = 0; index < count; index++) {
            buffer.put((byte) 0);
        }
        buffer.flip();
        return buffer;
    }

    /**
     * 构造长度为 required 的「未定义」aAux 缓冲（全 0xFF）。
     *
     * <p>缺流时只写本页有效范围；容量可复用，但不能上传上个大页残留的尾部。</p>
     */
    static ByteBuffer prepareUndefinedBuffer(ByteBuffer buffer, int required, BufferAllocator allocator) {
        int target = Math.max(required, 1);
        if (buffer == null || buffer.capacity() < target) {
            // 必须走 direct 分配器：heap ByteBuffer 传给 glBufferSubData，驱动会取到非法地址。
            // 真机表型：nvoglv64.dll 内部 + GL15C.glBufferSubData 的 EXCEPTION_ACCESS_VIOLATION。
            buffer = allocator.byteBuffer(calculateElementCapacity(target));
        }
        buffer.clear();
        // 先恢复容量上界，再绝对写入；上次小页留下的 limit 不能阻止本次较大页填充。
        for (int i = 0; i < target; i++) {
            buffer.put(i, (byte) 0xFF);
        }
        buffer.position(0);
        buffer.limit(target);
        return buffer;
    }

    /**
     * 单页兼容入口扫描 aAux 求最大出现序号。
     *
     * <p>生产场景直接消费 metadata 的全代跨度，不扫描各页。0xFFFF 视为未定义不参与。</p>
     */
    static float maxAppearOrder(byte[] aux, int vertexCount) {
        if (aux == null || aux.length < ChainPreviewMesh.AUX_BYTES_PER_VERTEX) {
            // 无 aAux 或长度不足一个顶点：视为「无序号信息」（-1）。
            // 不能返回 0——那会被当成「单目标」，让退化 mesh 误入生长路径。
            return -1.0F;
        }
        int limit = Math.min(vertexCount, aux.length / ChainPreviewMesh.AUX_BYTES_PER_VERTEX);
        int max = 0;
        for (int vertex = 0; vertex < limit; vertex++) {
            int offset = vertex * ChainPreviewMesh.AUX_BYTES_PER_VERTEX;
            int order = (aux[offset + 2] & 0xFF) | ((aux[offset + 3] & 0xFF) << 8);
            if (order != ChainPreviewMesh.APPEAR_ORDER_UNDEFINED && order > max) {
                max = order;
            }
        }
        return (float) max;
    }

    /**
     * 把 quad 索引序列 {@code [a,b,c,d]} 展开为三角形序列 {@code [a,b,c, a,c,d]}（每 4 个产出 6 个）。
     *
     * <p>上传 shader EBO 时使用；写进 {@link #triangleIndexScratch} 并返回有效长度。</p>
     *
     * @param indices        源索引数组（至少 {@code quadIndexCount} 个元素）
     * @param quadIndexCount 源索引数（恒为 4 的倍数）
     * @return 展开后的三角形索引数（= {@code quadIndexCount / 4 * 6}）
     */
    private int expandQuadsToTriangles(int[] indices, int quadIndexCount) {
        int triangles = quadIndexCount / 4 * 6;
        if (triangleIndexScratch == null || triangleIndexScratch.length < triangles) {
            triangleIndexScratch = new int[Math.max(triangles, 1)];
        }
        int source = 0;
        int target = 0;
        while (source + 3 < quadIndexCount) {
            int a = indices[source];
            int b = indices[source + 1];
            int c = indices[source + 2];
            int d = indices[source + 3];
            triangleIndexScratch[target++] = a;
            triangleIndexScratch[target++] = b;
            triangleIndexScratch[target++] = c;
            triangleIndexScratch[target++] = a;
            triangleIndexScratch[target++] = c;
            triangleIndexScratch[target++] = d;
            source += 4;
        }
        return target;
    }

    /**
     * 在当前绑定的 VAO 上重新声明三个顶点属性的 buffer / 格式 / stride / 偏移。
     *
     * <p><b>为什么必须每帧重设</b>：真机环境实测为 GL 4.6 <b>core profile</b>
     * （{@code profileMask=1}）＋ Angelica GLSM ＋ lwjgl3ify。同一上下文里
     * {@code glPushClientAttrib/glPopClientAttrib} 已被移除（返回 GL_INVALID_OPERATION，日志可见
     * "GL fence popClientAttrib reported error 1282"），也就是说「客户端顶点数组状态由固定管线栈
     * 保存/恢复」这个前提在该环境<b>不成立</b>。只依赖初始化时写入一次 VAO 的 attrib 记录，
     * 会在外部渲染路径改动后读到非几何数据——真机表型正是「整链塌缩到瞄准方块的一个面上」。
     * 本方法幂等，代价是每帧 3 次 {@code glVertexAttribPointer}；GL_ARRAY_BUFFER 绑定由调用方还原。</p>
     */
    private void bindVertexLayout(ShaderPage page) {
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, page.vbo);
        GL20.glVertexAttribPointer(attributePosition, 3, GL11.GL_FLOAT, false, POSITION_STRIDE_BYTES, 0L);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, page.abo);
        GL20.glVertexAttribPointer(attributeAux, 4, GL11.GL_UNSIGNED_BYTE, true, AUX_STRIDE_BYTES, 0L);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, page.dbo);
        GL20.glVertexAttribPointer(attributeDirection, 4, GL11.GL_BYTE, true, DIRECTION_STRIDE_BYTES, 0L);
    }

    /** 链接后取得真实属性槽位，必备属性缺失时锁存不可用状态。 */
    private void resolveAttributeBindings() {
        attributePosition = program.getPositionAttributeLocation();
        attributeAux = program.getAuxAttributeLocation();
        attributeDirection = program.getDirectionAttributeLocation();
        if (attributePosition < 0 || attributeAux < 0 || attributeDirection < 0
                || attributePosition == attributeAux || attributePosition == attributeDirection
                || attributeAux == attributeDirection) {
            throw new IllegalStateException("属性槽位非法：aPos=" + attributePosition
                + ", aAux=" + attributeAux + ", aDirection=" + attributeDirection);
        }
    }

    @Override
    public void releasePage(PageResource resource) {
        if (!(resource instanceof ShaderPage)) {
            return;
        }
        ShaderPage page = (ShaderPage) resource;
        if (!pages.remove(page)) {
            return;
        }
        if (compatibilityPage == page) {
            compatibilityPage = null;
        }
        ChainPreviewGlBindings.Access bindingAccess = ChainPreviewGlFences.bindingsQuietly(glAccess);
        ChainPreviewGlBindings previous = ChainPreviewGlFences.captureBindingsQuietly(bindingAccess);
        try {
            GL30.glBindVertexArray(0);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0);
            GL30.glDeleteVertexArrays(page.vao);
            GL15.glDeleteBuffers(page.vbo);
            GL15.glDeleteBuffers(page.abo);
            GL15.glDeleteBuffers(page.dbo);
            GL15.glDeleteBuffers(page.ebo);
        } catch (Throwable ignored) {
            // 上下文失效时句柄已从所有权集合移除，生命周期不再重复删除。
        } finally {
            ChainPreviewGlFences.restoreBindingsQuietly(
                previous == null ? null
                    : previous.withoutDeletedBuffers(page.vao, page.vbo, 0, page.abo, page.dbo, page.ebo),
                bindingAccess);
        }
    }

    private static int calculateNewCapacity(int requiredSize) {
        int newCapacity = Math.max(INITIAL_CAPACITY, 16);
        while (newCapacity < requiredSize) {
            if (newCapacity > Integer.MAX_VALUE / 2) {
                return requiredSize;
            }
            newCapacity *= 2;
        }
        return newCapacity;
    }

    private FloatBuffer prepareFloatBuffer(FloatBuffer buffer, float[] values, int count) {
        int required = Math.max(count, 1);
        if (buffer == null || buffer.capacity() < required) {
            buffer = allocator.floatBuffer(calculateElementCapacity(required));
        }
        buffer.clear();
        if (count > 0) {
            buffer.put(values, 0, count);
        }
        buffer.flip();
        return buffer;
    }

    private IntBuffer prepareIntBuffer(IntBuffer buffer, int[] values, int count) {
        int required = Math.max(count, 1);
        if (buffer == null || buffer.capacity() < required) {
            buffer = allocator.intBuffer(calculateElementCapacity(required));
        }
        buffer.clear();
        if (count > 0) {
            buffer.put(values, 0, count);
        }
        buffer.flip();
        return buffer;
    }

    private ByteBuffer prepareByteBuffer(ByteBuffer buffer, byte[] values) {
        int required = Math.max(values.length, 1);
        if (buffer == null || buffer.capacity() < required) {
            buffer = allocator.byteBuffer(calculateElementCapacity(required));
        }
        buffer.clear();
        buffer.put(values, 0, values.length);
        buffer.flip();
        return buffer;
    }

    /**
     * GL 上传前的硬守卫：{@code glBufferSubData} 只接受 direct buffer。
     *
     * <p>heap {@code ByteBuffer}（{@code ByteBuffer.allocate}）会走 {@code hasArray()} 分支，
     * 驱动拿到的地址非法——真机表型是 {@code nvoglv64.dll} 内部 + {@code glBufferSubData} 的
     * {@code EXCEPTION_ACCESS_VIOLATION}，整进程崩溃且无 Java 栈可用。这里把它变成 Java 异常。</p>
     */
    private ByteBuffer requireDirect(ByteBuffer buffer) {
        // 只约束真机路径：默认分配器（BufferUtils）产出的必须是 direct。测试注入的纯 JVM
        // 分配器只是 GL 替身、不加载 native，不应被此约束拦住。
        if (buffer == null || buffer.isDirect() || allocator != LWJGL_ALLOCATOR) {
            return buffer;
        }
        throw new IllegalStateException("GL 上传缓冲必须由 allocator 分配（direct buffer），实际为 heap buffer: "
            + buffer.getClass().getName());
    }

    private static int calculateElementCapacity(int required) {
        int capacity = 4096;
        while (capacity < required) {
            if (capacity > Integer.MAX_VALUE / 2) {
                return required;
            }
            capacity *= 2;
        }
        return capacity;
    }

    private static float clamp01(float value) {
        if (Float.isNaN(value)) {
            return 1.0F;
        }
        return value < 0.0F ? 0.0F : (value > 1.0F ? 1.0F : value);
    }

    /** 无语义流时的填充缓冲（惰性、可复用）。 */
    private ByteBuffer undefinedAuxStaging;
}
