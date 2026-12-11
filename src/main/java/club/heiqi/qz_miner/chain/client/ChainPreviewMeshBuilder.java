package club.heiqi.qz_miner.chain.client;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import java.util.concurrent.atomic.AtomicLong;

import club.heiqi.qz_miner.Config;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewScaleCounters;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewDrawPlan.Visuals.Colors;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewShaderMath;
import club.heiqi.qz_miner.chain.planner.ChainTarget;

/**
 * 将去重预览目标装配为 quad 边框网格，在目标、可见边和 quad 安全点观察 WorkGate。
 *
 * <p>目标容量有界于 MAX_RENDER_TARGETS，超限同时发布网格截断和会话 overflow 状态。
 * aAux 的布局由 ChainPreviewMesh 声明：appearOrder 与 semanticClass 归属最小 incident 目标，
 * tubeEdge 使用首写者；junction 先发射使当前槽位落在 0/1 与 AUX_UNDEFINED。非法类别保留几何并记降级计数。
 * LOD 以目标中心 alpha 和双阈值滞回决定包含集，剔除目标释放配额；滞回记忆满时清空。
 * 参考构建保留历史顺序；生产流式代按唯一首次序号维护稳定的 appearOrder。</p>
 *
 * <p>生产代持有单一增量拓扑，只编译受依赖传播影响的稳定空间页。
 * 峰值计数在构建线程采样，经 ChainPreviewScaleCounters 发布。
 * 所有缓存归构建线程，主线程通过请求位触发清理。</p>
 */
public class ChainPreviewMeshBuilder {

    public static final int MAX_RENDER_TARGETS = 4096;
    /** 代级重锚距离默认值（格，Chebyshev）：新增目标距锚点超过该值时整代重锚。 */
    public static final int DEFAULT_REANCHOR_DISTANCE = 256;
    /** debug 计数器：加载语义类别载体时按 255 兜底的目标准数（跨 session 累加）。 */
    private static final AtomicLong SEMANTIC_CLASS_FALLBACKS = new AtomicLong();
    /**
     * LOD 双阈值记忆保存被剔除位置，enter/exit 间沿用前次判定。
     * **只归构建线程所有**（无锁），有界于 {@link #MAX_RENDER_TARGETS}；
     * 生命周期/换代经 {@link #resetLodHysteresis()} 置位请求，由构建线程消费后清理。
     */
    private final Set<BlockPos> lodCulledPositions = new HashSet<BlockPos>();
    /** 主线程写入清理请求，构建线程消费并释放其自有集合。 */
    private final LodResetSignal lodHysteresisResetSignal = new LodResetSignal();
    static final float BASE_RED = 0.25F;
    static final float BASE_GREEN = 0.9F;
    static final float BASE_BLUE = 1.0F;
    private static final float DEFAULT_BAR_THICKNESS = 0.045F;
    private static final float[] UNIT_CUBE_VERTICES = {
        0, 0, 1, 1, 0, 1, 1, 1, 1, 0, 1, 1,
        0, 0, 0, 1, 0, 0, 1, 1, 0, 0, 1, 0
    };
    static final int[] CUBOID_QUAD_INDICES = {
        0, 1, 2, 3,
        5, 4, 7, 6,
        4, 5, 1, 0,
        3, 2, 6, 7,
        4, 0, 3, 7,
        1, 5, 6, 2
    };
    static final int AXIS_X = 0;
    static final int AXIS_Y = 1;
    static final int AXIS_Z = 2;
    private static final int DIRECTION_X_NEGATIVE = 1;
    private static final int DIRECTION_X_POSITIVE = 1 << 1;
    private static final int DIRECTION_Y_NEGATIVE = 1 << 2;
    private static final int DIRECTION_Y_POSITIVE = 1 << 3;
    private static final int DIRECTION_Z_NEGATIVE = 1 << 4;
    private static final int DIRECTION_Z_POSITIVE = 1 << 5;
    static final int[] FACE_DIRECTIONS = {
        DIRECTION_Z_POSITIVE,
        DIRECTION_Z_NEGATIVE,
        DIRECTION_Y_NEGATIVE,
        DIRECTION_Y_POSITIVE,
        DIRECTION_X_NEGATIVE,
        DIRECTION_X_POSITIVE
    };
    static final float[][] FACE_NORMALS = {
        {0.0F, 0.0F, 1.0F}, {0.0F, 0.0F, -1.0F},
        {0.0F, -1.0F, 0.0F}, {0.0F, 1.0F, 0.0F},
        {-1.0F, 0.0F, 0.0F}, {1.0F, 0.0F, 0.0F}
    };
    /** @return 面法线分量的归一化 byte 编码（±1 -> ±{@link ChainPreviewMesh#DIRECTION_UNIT}，0 -> 0）。 */
    static byte directionByte(float component) {
        if (component > 0.0F) {
            return ChainPreviewMesh.DIRECTION_UNIT;
        }
        return component < 0.0F ? (byte) -ChainPreviewMesh.DIRECTION_UNIT : (byte) 0;
    }

    /** @return 方向字节 → 浮点法线分量（{@link #directionByte(float)} 的逆）。 */
    public static float directionComponent(byte directionByte) {
        if (directionByte > 0) {
            return 1.0F;
        }
        return directionByte < 0 ? -1.0F : 0.0F;
    }

    // ---------------------------------------------------------------- 面朝向明暗（亮度表）

    /** 面朝向亮度：+Y 顶面（最亮）。与 preview.vert 的 faceShading() 同值。 */
    private static final float FACE_SHADING_TOP = 1.00F;
    /** 面朝向亮度：−Y 底面（最暗）。 */
    private static final float FACE_SHADING_BOTTOM = 0.72F;
    /** 面朝向亮度：+Z 侧面。 */
    private static final float FACE_SHADING_Z_POSITIVE = 0.90F;
    /** 面朝向亮度：−Z 侧面。 */
    private static final float FACE_SHADING_Z_NEGATIVE = 0.84F;
    /** 面朝向亮度：±X 侧面（两侧同值，避免相机绕圈时出现固定「亮侧」偏置）。 */
    private static final float FACE_SHADING_X = 0.78F;

    /**
     * 按面法线返回压缩动态范围的亮度系数，维持顶、侧、底的体积关系。
     * Java 与 GLSL 使用同一字面系数和判定顺序，保持单次 float 乘色的舍入一致性。
     * 零方向及未定义方向使用恒等亮度。
     */
    public static float faceShading(float normalX, float normalY, float normalZ) {
        if (normalY > 0.5F) {
            return FACE_SHADING_TOP;
        }
        if (normalY < -0.5F) {
            return FACE_SHADING_BOTTOM;
        }
        if (normalZ > 0.5F) {
            return FACE_SHADING_Z_POSITIVE;
        }
        if (normalZ < -0.5F) {
            return FACE_SHADING_Z_NEGATIVE;
        }
        if (normalX > 0.5F || normalX < -0.5F) {
            return FACE_SHADING_X;
        }
        return 1.0F;
    }

    static final int[][] TUBE_FACES_BY_AXIS = {
        {0, 1, 2, 3},
        {0, 1, 4, 5},
        {2, 3, 4, 5}
    };
    /** 空可见段（lod=auto 下被剔除槽位的占位；与 null「未计算」区分）。 */
    static final LineSegment[] NO_SEGMENTS = new LineSegment[0];
    private static final LineSegment[] COMPLETE_SEGMENTS = {
        new LineSegment(0, 1), new LineSegment(1, 2), new LineSegment(2, 3), new LineSegment(0, 3),
        new LineSegment(4, 5), new LineSegment(5, 6), new LineSegment(6, 7), new LineSegment(4, 7),
        new LineSegment(2, 6), new LineSegment(3, 7), new LineSegment(0, 4), new LineSegment(1, 5)
    };
    private static final Map<String, LineSegment[]> SEGMENTS_BY_DIRECTION = createSegmentsByDirection();
    private static final DirectionConfig[] DIRECTION_CONFIGS = createDirectionConfigs();
    private static final WorkGate NEVER_YIELD = new WorkGate() {
        @Override
        public boolean shouldYield() {
            return false;
        }
    };

    /**
     * 请求清理 LOD 双阈值记忆（生命周期 / 换代时调用）。
     *
     * <p>线程契约：本方法可能由主线程调用，因此**只置位 volatile 请求位后立即返回**，
     * 不触碰 {@link #lodCulledPositions}；集合只归构建线程所有，由构建线程在分片开始与
     * 构建结束时消费该位并实际清理：置位后的下一次构建分片生效，未置位不清，重复置位幂等。
     * 每秒相机刷新重建 session 不会触发本方法，滞回记忆按设计保留。</p>
     */
    public void resetLodHysteresis() {
        lodHysteresisResetSignal.request();
    }

    /**
     * @return 当前 LOD 双阈值记忆中的位置数（诊断/测试用；**仅构建线程读取**，
     *         只在没有并发构建分片时调用）。每次成功构建结束时会把记忆裁剪为
     *         「本轮实际剔除的位置」，因此不会跨代残留未再出现的旧目标
     */
    public int getLodHysteresisMemorySize() {
        return lodCulledPositions.size();
    }

    /**
     * 构建线程：消费滞回记忆清理请求（主线程 volatile 置位）；返回是否实际清理。
     *
     * <p>{@link BuildSession} 与 {@link GenerationSession} 的 lod=auto 增量路径共用同一份语义，
     * 避免出现两套滞回实现。</p>
     */
    private static boolean consumeLodReset(LodResetSignal signal, Set<BlockPos> memory) {
        if (!signal.consume()) {
            return false;
        }
        memory.clear();
        return true;
    }

    /**
     * 构建线程按目标中心 alpha 与 LOD 双阈值判定包含集：
     * fresh 目标 alpha &lt;= enter 剔除；已在记忆中的目标必须 alpha &gt;= exit 才恢复；
     * 记忆满 {@link #MAX_RENDER_TARGETS} 时整体清空（登记：丢一次滞回）。判定顺序由调用方的
     * 目标顺序决定，增量路径必须按时间序逐个槽位判定，才能与全量扫描得到同一滞回状态。
     *
     * @param memory             滞回记忆（跨修订共享）
     * @param visuals            当前视觉参数（alpha 曲线 + enter/exit 阈值）
     * @param position           目标位置
     * @param culledThisRevision 本轮实际仍被剔除的位置（供收尾裁剪记忆）
     * @return true = 本轮剔除该目标
     */
    static boolean decideLodCull(
            Set<BlockPos> memory, VisualParameters visuals, BlockPos position,
            Set<BlockPos> culledThisRevision) {
        boolean alreadyCulled = memory.contains(position);
        float alpha = visuals.alphaFor(position.x + 0.5D, position.y + 0.5D, position.z + 0.5D);
        if (alreadyCulled) {
            if (alpha >= visuals.getLodExitAlpha()) {
                memory.remove(position);
                return false;
            }
            if (culledThisRevision != null) {
                culledThisRevision.add(position);
            }
            return true;
        }
        if (alpha > visuals.getLodMinAlpha()) {
            return false;
        }
        if (memory.size() >= MAX_RENDER_TARGETS) {
            // 记忆满时整体清空并开始新周期，该边界会丢弃一次滞回状态。
            memory.clear();
        }
        memory.add(position);
        if (culledThisRevision != null) {
            culledThisRevision.add(position);
        }
        return true;
    }

    /**
     * 参考构建入口：输入按生产快照的最新到最早顺序接收，翻转后按时间序装配。
     * 最早目标作为锚点，顶点与 aux 顺序与 GenerationSession 一致；生产使用代级分片修订入口。
     */
    public BuildSession begin(Iterable<ChainTarget> previewTargets, VisualParameters visualParameters) {
        List<ChainTarget> targets = productionOrder(previewTargets);
        VisualParameters visuals = visualParameters == null
            ? VisualParameters.fromCurrentConfig(0.0D, 0.0D, 0.0D)
            : visualParameters;
        return new BuildSession(
            targets, visuals, null, lodCulledPositions, lodHysteresisResetSignal, null);
    }

    /**
     * 显式注入 barThickness 的构建入口。
     *
     * <p>配置值由会话侧读取 settings 后以标量传入，Builder 不直连 Config；
     * 其余视觉参数仍由 visuals 承载。输入方向同 {@link #begin(Iterable, VisualParameters)}。</p>
     */
    public BuildSession begin(
            Iterable<ChainTarget> previewTargets, VisualParameters visualParameters, float barThickness) {
        return begin(previewTargets, visualParameters, barThickness, null);
    }

    /**
     * 目标与类别按输入索引一一对应，并共同翻转为时间序装配。
     * null 类别载体表示全部 UNDEFINED，载体不足或元素非法时相应目标降级并计数。
     * 类别 id 见 ChainPreviewSemanticClass。
     */
    public BuildSession begin(
            Iterable<ChainTarget> previewTargets, VisualParameters visualParameters,
            float barThickness, int[] semanticClasses) {
        List<ChainTarget> targets = productionOrder(previewTargets);
        VisualParameters visuals = visualParameters == null
            ? VisualParameters.fromCurrentConfig(0.0D, 0.0D, 0.0D)
            : visualParameters;
        return new BuildSession(
            targets, visuals.withBarThickness(barThickness), productionOrder(semanticClasses),
            lodCulledPositions, lodHysteresisResetSignal, null);
    }

    /** @return 按生产快照序（最新→最早）喂入的目标，翻转为时间序（最早→最新）列表 */
    private static List<ChainTarget> productionOrder(Iterable<ChainTarget> previewTargets) {
        if (previewTargets == null) {
            return Collections.<ChainTarget>emptyList();
        }
        List<ChainTarget> ordered = new ArrayList<ChainTarget>();
        for (ChainTarget target : previewTargets) {
            ordered.add(target);
        }
        Collections.reverse(ordered);
        return ordered;
    }

    /** @return 与目标一起翻转的类别载体（索引仍对应翻转后的目标）；null 原样返回 */
    private static int[] productionOrder(int[] semanticClasses) {
        if (semanticClasses == null) {
            return null;
        }
        int[] reversed = new int[semanticClasses.length];
        for (int index = 0; index < semanticClasses.length; index++) {
            reversed[index] = semanticClasses[semanticClasses.length - 1 - index];
        }
        return reversed;
    }

    /** 生产入口：目标流、增量拓扑和稳定空间页共属同一代。 */
    public StreamingGeneration beginStreamingGeneration() {
        return new StreamingGeneration(new ChainPreviewTopology(
            new HashSet<BlockPos>(), new LodResetSignal()));
    }

    /** 参考兼容入口；生产缓存使用 {@link #beginStreamingGeneration()}。 */
    public GenerationSession beginGeneration() {
        return new GenerationSession(this, DEFAULT_REANCHOR_DISTANCE);
    }

    /** @param reanchorDistance 重锚距离（格，Chebyshev），钳制到 >=1 */
    public GenerationSession beginGeneration(int reanchorDistance) {
        return new GenerationSession(this, reanchorDistance);
    }

    /**
     * 内部显式锚点与已排序时间序目标的构建入口；
     * 代级会话与差分基线共用同一套装配代码。调用方保证列表已是时间序。
     */
    BuildSession beginWithOrigin(
            Iterable<ChainTarget> previewTargets, VisualParameters visualParameters,
            int[] semanticClasses, int originX, int originY, int originZ) {
        Iterable<ChainTarget> targets = previewTargets == null
            ? Collections.<ChainTarget>emptyList()
            : previewTargets;
        VisualParameters visuals = visualParameters == null
            ? VisualParameters.fromCurrentConfig(0.0D, 0.0D, 0.0D)
            : visualParameters;
        return new BuildSession(
            targets, visuals, semanticClasses, lodCulledPositions, lodHysteresisResetSignal,
            new BlockPos(originX, originY, originZ));
    }

    /**
     * 差分基线入口：把 {@code orderedTargets} 按给定顺序（时间序）一次性全量装配，
     * 并使用显式锚点，供差分测试与 {@link GenerationSession} 对照。
     */
    ChainPreviewMesh buildWithOrigin(
            List<ChainTarget> orderedTargets, VisualParameters visualParameters,
            float barThickness, int[] semanticClasses, int originX, int originY, int originZ) {
        VisualParameters visuals = (visualParameters == null
            ? VisualParameters.fromCurrentConfig(0.0D, 0.0D, 0.0D)
            : visualParameters).withBarThickness(barThickness);
        BuildSession session = beginWithOrigin(
            orderedTargets, visuals, semanticClasses, originX, originY, originZ);
        session.advance(NEVER_YIELD);
        return session.getMesh();
    }

    /** 相同 topology 的相机效果刷新只重建 color stream。 */
    public ColorBuildSession beginRecolor(ChainPreviewMesh mesh, VisualParameters visualParameters) {
        if (mesh == null || !mesh.isRecolorable()) {
            throw new IllegalArgumentException("mesh is not recolorable");
        }
        VisualParameters visuals = visualParameters == null
            ? VisualParameters.fromCurrentConfig(0.0D, 0.0D, 0.0D)
            : visualParameters;
        return new ColorBuildSession(mesh, visuals);
    }

    /** 同步便利入口，主要供纯 JVM 几何测试使用。 */
    public ChainPreviewMesh build(List<ChainTarget> previewTargets, VisualParameters visualParameters) {
        BuildSession session = begin(previewTargets, visualParameters);
        session.advance(NEVER_YIELD);
        return session.getMesh();
    }

    /** 显式 barThickness 的同步便利入口，主要供纯 JVM 几何测试使用。 */
    public ChainPreviewMesh build(
            List<ChainTarget> previewTargets, VisualParameters visualParameters, float barThickness) {
        return build(previewTargets, visualParameters, barThickness, null);
    }

    /** 携带语义类别的同步便利入口，主要供纯 JVM 几何测试使用。 */
    public ChainPreviewMesh build(
            List<ChainTarget> previewTargets, VisualParameters visualParameters,
            float barThickness, int[] semanticClasses) {
        BuildSession session = begin(previewTargets, visualParameters, barThickness, semanticClasses);
        session.advance(NEVER_YIELD);
        return session.getMesh();
    }

    /** 保留相机参数入口；生产 cache 会显式冻结完整视觉参数。 */
    public ChainPreviewMesh build(
            List<ChainTarget> previewTargets, double cameraX, double cameraY, double cameraZ) {
        return build(previewTargets, VisualParameters.fromCurrentConfig(cameraX, cameraY, cameraZ));
    }

    /** 单个安全边界的让出查询。 */
    public interface WorkGate {
        boolean shouldYield();
    }

    /** 构建线程拥有的生产代；append 只登记，所有派生工作由 update 的预算驱动。 */
    public static final class StreamingGeneration {

        private final ChainPreviewTopology topology;

        private StreamingGeneration(ChainPreviewTopology topology) {
            this.topology = topology;
        }

        public boolean append(ChainTarget target, int semanticClass, long sequence) {
            return topology.append(target, semanticClass, sequence);
        }

        public StreamingUpdate beginUpdate(VisualParameters visuals, float barThickness) {
            return beginUpdate(visuals, barThickness, true);
        }

        /** shader 只消费 uniform 颜色时，不因相机色差重编已有页；LOD 决策仍照常推进。 */
        public StreamingUpdate beginUpdate(
                VisualParameters visuals, float barThickness, boolean cpuColorsRequired) {
            if (visuals == null) {
                throw new IllegalArgumentException("visuals");
            }
            return new StreamingUpdate(topology.beginUpdate(
                visuals.withBarThickness(barThickness), cpuColorsRequired));
        }

        public void dispose() {
            topology.dispose();
        }

        /** 仅由拥有此代的 worker 在安全点确认取消并断根。 */
        void disposeAtSafePoint() {
            topology.disposeAtSafePoint();
        }

        public boolean isDisposed() {
            return topology.isDisposed();
        }

        public int getGenerationTargetCount() {
            return topology.getTargetCount();
        }
    }

    /** 一次可恢复的局部拓扑事务；完成前不公开半编译页。 */
    public static final class StreamingUpdate {

        private final ChainPreviewTopology.Update update;

        private StreamingUpdate(ChainPreviewTopology.Update update) {
            this.update = update;
        }

        public boolean advance(WorkGate gate) {
            return update.advance(gate == null ? NEVER_YIELD : gate);
        }

        public List<ChainPreviewSceneUpdate.Page> getChangedPages() {
            return update.getChangedPages();
        }

        /** 最后已消费的首次序号（含）；空代为 -1，与 State 的不含末端游标相差 1。 */
        public long getTargetSequence() {
            return update.getTargetSequence();
        }

        public int getVisibleTargetCount() {
            return update.getVisibleTargetCount();
        }

        public int getCulledTargetCount() {
            return update.getCulledTargetCount();
        }

        public int getCacheEntryCount() {
            return update.getCacheEntryCount();
        }

        public int getPageCount() {
            return update.getPageCount();
        }

        public int getVertexCount() {
            return update.getVertexCount();
        }

        public int getIndexCount() {
            return update.getIndexCount();
        }

        public int getAuxByteCount() {
            return update.getAuxByteCount();
        }

        public boolean isTruncated() {
            return update.isTruncated();
        }

        public int getProcessedTargetCount() {
            return update.getProcessedTargetCount();
        }

        public int getRecomputedTargetCount() {
            return update.getRecomputedTargetCount();
        }

        public int getChangedPrimitiveCount() {
            return update.getChangedPrimitiveCount();
        }

        public int getCompiledPageCount() {
            return update.getCompiledPageCount();
        }
    }

    public interface MeshBuildSession {
        boolean advance(WorkGate gate);

        ChainPreviewMesh getMesh();
    }

    /** 相机相关效果的不可变输入，与条柱拓扑分离。 */
    public static final class VisualParameters {

        /** LOD 双阈值退出侧余量：alpha >= lodMinAlpha + 余量 才恢复已剔除目标。 */
        public static final float LOD_EXIT_ALPHA_MARGIN = 0.05F;

        private final double cameraX;
        private final double cameraY;
        private final double cameraZ;
        private final double fadeStart;
        private final double fadeEnd;
        private final float maxAlpha;
        private final float minAlpha;
        private final float barThickness;
        private final boolean lodEnabled;
        private final float lodMinAlpha;
        private final boolean faceShadingEnabled;
        private final Colors colors;

        public VisualParameters(
                double cameraX,
                double cameraY,
                double cameraZ,
                double fadeStart,
                double fadeEnd,
                float maxAlpha,
                float minAlpha,
                float barThickness) {
            this(cameraX, cameraY, cameraZ, fadeStart, fadeEnd, maxAlpha, minAlpha, barThickness,
                false, 0.0F);
        }

        /**
         * 携带 LOD 策略的构造（面朝向明暗默认关闭）。
         *
         * @param lodEnabled 是否按 clientPreviewLod=auto 启用构建期 LOD 剔除
         * @param lodMinAlpha 剔除进入阈值（clientPreviewLodMinAlpha）
         */
        public VisualParameters(
                double cameraX,
                double cameraY,
                double cameraZ,
                double fadeStart,
                double fadeEnd,
                float maxAlpha,
                float minAlpha,
                float barThickness,
                boolean lodEnabled,
                float lodMinAlpha) {
            this(cameraX, cameraY, cameraZ, fadeStart, fadeEnd, maxAlpha, minAlpha, barThickness,
                lodEnabled, lodMinAlpha, false);
        }

        /** 冻结距离淡出、LOD 与面明暗参数；面明暗关闭时颜色保留输入值。 */
        public VisualParameters(
                double cameraX,
                double cameraY,
                double cameraZ,
                double fadeStart,
                double fadeEnd,
                float maxAlpha,
                float minAlpha,
                float barThickness,
                boolean lodEnabled,
                float lodMinAlpha,
                boolean faceShadingEnabled) {
            this(cameraX, cameraY, cameraZ, fadeStart, fadeEnd, maxAlpha, minAlpha, barThickness,
                lodEnabled, lodMinAlpha, faceShadingEnabled, Colors.BUILTIN);
        }

        private VisualParameters(
                double cameraX, double cameraY, double cameraZ, double fadeStart, double fadeEnd,
                float maxAlpha, float minAlpha, float barThickness, boolean lodEnabled,
                float lodMinAlpha, boolean faceShadingEnabled, Colors colors) {
            this.colors = java.util.Objects.requireNonNull(colors, "colors");
            this.faceShadingEnabled = faceShadingEnabled;
            this.cameraX = cameraX;
            this.cameraY = cameraY;
            this.cameraZ = cameraZ;
            this.fadeStart = Math.max(0.0D, fadeStart);
            this.fadeEnd = Math.max(this.fadeStart + 0.001D, fadeEnd);
            this.maxAlpha = clampAlpha(maxAlpha);
            this.minAlpha = clampAlpha(minAlpha);
            this.barThickness = Math.max(0.001F, Math.min(0.99F, barThickness));
            this.lodEnabled = lodEnabled;
            this.lodMinAlpha = clampAlpha(lodMinAlpha);
        }

        public static VisualParameters fromCurrentConfig(double cameraX, double cameraY, double cameraZ) {
            return new VisualParameters(
                cameraX,
                cameraY,
                cameraZ,
                Config.clientPreviewAlphaFadeStartRadius,
                Config.clientPreviewAlphaFadeEndRadius,
                (float) Config.clientPreviewAlphaStartValue,
                (float) Config.clientPreviewAlphaEndValue,
                DEFAULT_BAR_THICKNESS);
        }

        /** @return 只替换 barThickness 的不可变副本；配置注入用 */
        public VisualParameters withBarThickness(float nextBarThickness) {
            return new VisualParameters(
                cameraX, cameraY, cameraZ, fadeStart, fadeEnd, maxAlpha, minAlpha, nextBarThickness,
                lodEnabled, lodMinAlpha, faceShadingEnabled, colors);
        }

        /** @return 只替换 LOD 策略的不可变副本；会话侧从 settings 快照注入 */
        public VisualParameters withLod(boolean nextLodEnabled, float nextLodMinAlpha) {
            return new VisualParameters(
                cameraX, cameraY, cameraZ, fadeStart, fadeEnd, maxAlpha, minAlpha, barThickness,
                nextLodEnabled, nextLodMinAlpha, faceShadingEnabled, colors);
        }

        /** @return 只替换面朝向明暗开关的不可变副本；会话侧从 settings 快照注入 */
        public VisualParameters withFaceShading(boolean nextFaceShadingEnabled) {
            if (nextFaceShadingEnabled == faceShadingEnabled) {
                return this;
            }
            return new VisualParameters(
                cameraX, cameraY, cameraZ, fadeStart, fadeEnd, maxAlpha, minAlpha, barThickness,
                lodEnabled, lodMinAlpha, nextFaceShadingEnabled, colors);
        }

        public VisualParameters withColors(Colors nextColors) {
            if (colors.equals(nextColors)) {
                return this;
            }
            return new VisualParameters(cameraX, cameraY, cameraZ, fadeStart, fadeEnd, maxAlpha,
                minAlpha, barThickness, lodEnabled, lodMinAlpha, faceShadingEnabled, nextColors);
        }

        float colorChannel(int semanticClass, int shift) {
            return ChainPreviewShaderMath.semanticColorChannel(colors, semanticClass, shift);
        }

        public float getBarThickness() {
            return barThickness;
        }

        public boolean isLodEnabled() {
            return lodEnabled;
        }

        public float getLodMinAlpha() {
            return lodMinAlpha;
        }

        /** @return 是否按面朝向烘焙颜色亮度 */
        public boolean isFaceShadingEnabled() {
            return faceShadingEnabled;
        }

        /** @return 恢复已剔除目标的退出阈值（进入阈值 + {@link #LOD_EXIT_ALPHA_MARGIN}，钳制到 1） */
        public float getLodExitAlpha() {
            return Math.min(1.0F, lodMinAlpha + LOD_EXIT_ALPHA_MARGIN);
        }

        boolean sameColors(VisualParameters other) {
            return other != null
                && cameraX == other.cameraX && cameraY == other.cameraY && cameraZ == other.cameraZ
                && fadeStart == other.fadeStart && fadeEnd == other.fadeEnd
                && maxAlpha == other.maxAlpha && minAlpha == other.minAlpha
                && faceShadingEnabled == other.faceShadingEnabled && colors.equals(other.colors);
        }

        boolean sameLod(VisualParameters other) {
            if (other == null || lodEnabled != other.lodEnabled) {
                return false;
            }
            return !lodEnabled || (lodMinAlpha == other.lodMinAlpha
                && cameraX == other.cameraX && cameraY == other.cameraY && cameraZ == other.cameraZ
                && fadeStart == other.fadeStart && fadeEnd == other.fadeEnd
                && maxAlpha == other.maxAlpha && minAlpha == other.minAlpha);
        }

        float alphaFor(double centerX, double centerY, double centerZ) {
            double dx = centerX - cameraX;
            double dy = centerY - cameraY;
            double dz = centerZ - cameraZ;
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (distance <= fadeStart) {
                return maxAlpha;
            }
            if (distance >= fadeEnd) {
                return minAlpha;
            }
            float normalized = (float) ((distance - fadeStart) / (fadeEnd - fadeStart));
            float squared = normalized * normalized;
            return maxAlpha - (maxAlpha - minAlpha) * squared;
        }

    private static float clampAlpha(float alpha) {
            return Math.max(0.0F, Math.min(1.0F, alpha));
        }
    }

    /**
     * 代级会话按首次出现顺序累积目标，首个目标作为稳定几何锚点。
     *
     * <p>完整快照反向追加新增目标，只重算新增位置及其 26 邻域的可见段；
     * LOD 状态变化同样标脏邻域，装配发射仍遍历完整网格。容量溢出时走全量路径，
     * 快照收缩时释放整代缓存重建，新增目标超过重锚距离时迁移锚点。
     * appearOrder 以最早目标为零，语义类别与目标顺序一起保存。</p>
     *
     * <p>保留给既有参考验证，生产 RenderCache 使用 StreamingGeneration。
     * 会话数据归构建线程；跨线程 dispose 只写请求位，构建线程在后续入口消费并释放。</p>
     */
    public static final class GenerationSession {

        private final ChainPreviewMeshBuilder builder;
        private final int reanchorDistance;
        private final List<ChainTarget> chronology = new ArrayList<ChainTarget>();
        private final IntArrayBuilder chronologyClasses = new IntArrayBuilder();
        /** 已保留目标的去重集合（与 {@link #positionIndex} 键集合同步，有界于 {@link #MAX_RENDER_TARGETS}）。 */
        private final Set<BlockPos> knownPositions = new HashSet<BlockPos>();
        /** 与 chronology 同序的代级位置、索引、可见段与占用缓存。 */
        private final List<BlockPos> positions = new ArrayList<BlockPos>(MAX_RENDER_TARGETS);
        private final Map<BlockPos, Integer> positionIndex = new HashMap<BlockPos, Integer>();
        private final List<LineSegment[]> cachedSegments =
            new ArrayList<LineSegment[]>(MAX_RENDER_TARGETS);
        private final Set<BlockPos> occupancy = new HashSet<BlockPos>(MAX_RENDER_TARGETS * 4 / 3 + 1);

        /** 构建线程复用的有界槽位覆盖位图，用于检测快照收缩。 */
        private final boolean[] coveredSlots = new boolean[MAX_RENDER_TARGETS];

        private int visibleBlockCount;
        private boolean overflowed;
        /** cachedSegments 是否已按当前占用模式完成首次构建。 */
        private boolean segmentsBuilt;
        /** cachedSegments 的占用模式：false 使用全目标，true 使用 LOD 包含集。 */
        private boolean segmentsBuiltForLod;
        /** LOD 模式下逐槽位包含状态（与 positions 同序；有界 {@link #MAX_RENDER_TARGETS}，构建线程所有）。 */
        private final boolean[] lodIncluded = new boolean[MAX_RENDER_TARGETS];
        /** 本轮实际仍被剔除的位置（与全量路径 {@code lodCulledThisBuild} 同口径，用于收尾裁剪滞回记忆）。 */
        private final Set<BlockPos> lodCulledThisRevision = new HashSet<BlockPos>();
        /** 本轮需要重算可见段的槽位（构建线程所有，有界于 {@link #MAX_RENDER_TARGETS}）。 */
        private final LinkedHashSet<Integer> lodDirty = new LinkedHashSet<Integer>();
        /** LOD 视图的包含集占用（决策期使用；由 {@link PreparedTopology} 构造时拷贝，不跨修订持有）。 */
        private final Set<BlockPos> lodOccupancy = new HashSet<BlockPos>(MAX_RENDER_TARGETS * 4 / 3 + 1);
        /** 构建线程累积容量峰值，任意线程可读；resetCapacityPeaks 或 dispose 时归零。 */
        private volatile int peakRetainedTargets;
        private volatile int peakCacheEntries;
        private volatile int peakVisibleSegments;
        private volatile int peakVertexCount;
        private volatile int peakIndexCount;
        private volatile int peakAuxBytes;
        /** 当前在飞的装配会话（构建线程内）；再次 beginRevision 或 dispose 后即被取代/丢弃。 */
        private BuildSession activeRevision;

        private volatile boolean disposeRequested;
        private boolean disposed;
        private BlockPos anchor;
        private ChainPreviewMesh mesh;
        private int reanchorCount;
        private int semanticClassFallbackCount;

        private GenerationSession(ChainPreviewMeshBuilder builder, int reanchorDistance) {
            this.builder = builder;
            this.reanchorDistance = Math.max(1, reanchorDistance);
        }

        /**
         * 并入完整快照并返回可分片装配会话，新增或 LOD 状态变化的目标刷新邻域缓存。
         * 半装配保留在会话内，advance 完成后公开 mesh；再次 beginRevision 取代旧修订。
         *
         * @param snapshotNewestFirst 完整快照，按最新到最早排列
         * @param semanticClasses 与快照同序的类别载体；null 使用未定义类别
         * @param visuals 本次修订的视觉快照
         * @param barThickness 条柱厚度
         */
        public MeshBuildSession beginRevision(
                List<ChainTarget> snapshotNewestFirst, int[] semanticClasses,
                VisualParameters visuals, float barThickness) {
            if (consumeDisposeRequest()) {
                throw new IllegalStateException("GenerationSession disposed");
            }
            if (visuals == null) {
                throw new IllegalArgumentException("visuals");
            }
            mergeSnapshot(snapshotNewestFirst, semanticClasses);

            BuildSession session;
            if (positions.isEmpty()) {
                session = builder.begin(
                    Collections.<ChainTarget>emptyList(), visuals, barThickness, null);
            } else if (visuals.isLodEnabled() && !overflowed) {
                // B3.x：lod=auto 走代级缓存——逐槽位重判定剔除边界，仅脏槽位重算可见段。
                session = beginLodRevision(visuals, barThickness);
            } else if (visuals.isLodEnabled()) {
                // 缓存未覆盖全部 unique 目标（超容量）：保持既有全量回退（登记子场景）。
                session = builder.beginWithOrigin(
                    chronology, visuals.withBarThickness(barThickness), chronologyClasses.exactArray(),
                    anchor.x, anchor.y, anchor.z);
            } else {
                if (segmentsBuilt && segmentsBuiltForLod) {
                    // lod=auto -> lod=off：旧段基于剔除后占用集，整代失效后按全目标重算。
                    invalidateSegments();
                }
                refreshVisibleSegments();
                segmentsBuilt = true;
                segmentsBuiltForLod = false;
                PreparedTopology topology = new PreparedTopology(
                    positions, occupancy, chronologyClasses.exactArray(), cachedSegments,
                    visibleBlockCount, overflowed, 0);
                session = builder.beginPrepared(
                    topology, visuals.withBarThickness(barThickness), anchor);
            }
            recordCapacityPeaks(null);
            activeRevision = session;
            // 包装 getMesh，在装配产物读取时采样本代容量。
            return new CapacityTrackedRevision(session);
        }

        /**
         * 一次性入口（测试/参考用）：等价于 {@code beginRevision(...).advance(NEVER_YIELD)} + getMesh()。
         * 生产路径请用 {@link #beginRevision} 的分片形态。
         */
        public ChainPreviewMesh extend(
                List<ChainTarget> snapshotNewestFirst, int[] semanticClasses,
                VisualParameters visuals, float barThickness) {
            MeshBuildSession revision = beginRevision(
                snapshotNewestFirst, semanticClasses, visuals, barThickness);
            revision.advance(NEVER_YIELD);
            mesh = revision.getMesh();
            return mesh;
        }

        /**
         * 按时间序追加新增唯一目标。快照收缩时释放缓存与 mesh，再以当前快照重建锚点及有界缓存。
         * 重建仅执行一次，保留当前快照对应的完整包含集。
         */
        private void mergeSnapshot(List<ChainTarget> snapshotNewestFirst, int[] semanticClasses) {
            List<ChainTarget> snapshot = snapshotNewestFirst == null
                ? Collections.<ChainTarget>emptyList()
                : snapshotNewestFirst;
            if (accumulateSnapshot(snapshot, semanticClasses)) {
                releaseGenerationCaches();
                accumulateSnapshot(snapshot, semanticClasses);
            }
        }

        /**
         * 单趟并入：追加新增 unique 目标，并探测收缩（本次快照是否覆盖到每个既有缓存槽位）。
         *
         * @return true 表示探测到收缩（存在缓存位置不在本快照中），调用方须先释放再重建
         */
        private boolean accumulateSnapshot(List<ChainTarget> snapshot, int[] semanticClasses) {
            int cachedCount = positions.size();
            Arrays.fill(coveredSlots, 0, cachedCount, false);
            int coveredCount = 0;
            for (int index = snapshot.size() - 1; index >= 0; index--) {
                ChainTarget target = snapshot.get(index);
                if (target == null) {
                    continue;
                }
                BlockPos position = new BlockPos(target.getX(), target.getY(), target.getZ());
                Integer cachedSlot = positionIndex.get(position);
                if (cachedSlot != null) {
                    // 已在缓存中的目标不重复累积；只登记收缩探测覆盖位。
                    if (cachedSlot.intValue() < coveredSlots.length
                            && !coveredSlots[cachedSlot.intValue()]) {
                        coveredSlots[cachedSlot.intValue()] = true;
                        coveredCount++;
                    }
                    continue;
                }
                if (positions.size() >= MAX_RENDER_TARGETS) {
                    // 超配额：装配阶段按 truncated 语义只保留前 MAX 个；停止累积保持内存有界。
                    // 超量目标保持未登记，去重集合沿容量上限保留。
                    overflowed = true;
                    break;
                }
                if (!knownPositions.add(position)) {
                    continue;
                }
                chronology.add(target);
                chronologyClasses.add(semanticClassAt(semanticClasses, index));
                positionIndex.put(position, Integer.valueOf(positions.size()));
                positions.add(position);
                cachedSegments.add(null);
                occupancy.add(position);
                if (anchor == null) {
                    anchor = position;
                } else if (chebyshevDistance(anchor, position) > reanchorDistance) {
                    anchor = position;
                    reanchorCount++;
                }
            }
            return cachedCount > 0 && coveredCount < cachedCount;
        }

        /**
         * 释放代级缓存与 mesh 引用（构建线程调用）：与 {@link #dispose()} 的消费侧同口径，
         * 但不改变会话可用性——收缩重建随后立即以新快照重建缓存与锚点。
         */
        private void releaseGenerationCaches() {
            chronology.clear();
            chronologyClasses.reset();
            knownPositions.clear();
            positions.clear();
            positionIndex.clear();
            cachedSegments.clear();
            occupancy.clear();
            Arrays.fill(coveredSlots, false);
            Arrays.fill(lodIncluded, false);
            lodDirty.clear();
            lodCulledThisRevision.clear();
            lodOccupancy.clear();
            segmentsBuilt = false;
            segmentsBuiltForLod = false;
            visibleBlockCount = 0;
            overflowed = false;
            anchor = null;
            activeRevision = null;
            mesh = null;
        }

        /** 使整代可见段失效（占用模式切换 / 回收）：下一次构建整代重算，并清空包含状态位。 */
        private void invalidateSegments() {
            for (int slot = 0; slot < cachedSegments.size(); slot++) {
                cachedSegments.set(slot, null);
            }
            visibleBlockCount = 0;
            segmentsBuilt = false;
            segmentsBuiltForLod = false;
            Arrays.fill(lodIncluded, false);
        }

        /**
         * lod=auto 的代级增量修订（B3.x）：逐槽位按**时间序**重判定剔除（与全量扫描共用同一滞回状态机），
         * 只有「包含状态变化 + 其 26 邻域 + 新增槽位」重算可见段，其余槽位原样复用；被剔除目标不生成几何。
         *
         * <p>正确性依据：包含集合与全量路径相同（同一判定顺序 + 同一滞回记忆）；某槽位的可见段是
         * 「自身 + 26 邻域包含状态」的函数，未变邻域复用结果可证明不变（18 个面/棱方向 ⊆ 26 邻域）。
         * 剔除只改变占用集与包含位，不改缓存条目与容量上限。</p>
         */
        private BuildSession beginLodRevision(VisualParameters visuals, float barThickness) {
            if (segmentsBuilt && !segmentsBuiltForLod) {
                invalidateSegments();
            }
            // 与全量路径 advance 入口同语义：先消费主线程的滞回清理请求，再做本轮判定。
            consumeLodReset(builder.lodHysteresisResetSignal, builder.lodCulledPositions);

            lodDirty.clear();
            lodCulledThisRevision.clear();
            int culledCount = 0;
            int includedCount = 0;
            for (int slot = 0; slot < positions.size(); slot++) {
                boolean culled = decideLodCull(
                    builder.lodCulledPositions, visuals, positions.get(slot), lodCulledThisRevision);
                boolean included = !culled;
                if (included) {
                    includedCount++;
                } else {
                    culledCount++;
                }
                if (included != lodIncluded[slot]) {
                    lodIncluded[slot] = included;
                    lodDirty.add(Integer.valueOf(slot));
                }
                if (cachedSegments.get(slot) == null) {
                    lodDirty.add(Integer.valueOf(slot));
                }
            }

            // 邻域扩展：可见段只依赖 18 个面/棱方向，26 邻域是安全超集（与 lod=off 脏集合口径一致）。
            List<Integer> dirtySeeds = new ArrayList<Integer>(lodDirty);
            for (Integer seed : dirtySeeds) {
                BlockPos position = positions.get(seed.intValue());
                for (int[] offset : NEIGHBOR_OFFSETS) {
                    BlockPos neighbor = position.offset(offset[0], offset[1], offset[2]);
                    if (neighbor == null) {
                        continue;
                    }
                    Integer neighborSlot = positionIndex.get(neighbor);
                    if (neighborSlot != null) {
                        lodDirty.add(neighborSlot);
                    }
                }
            }

            if (!lodDirty.isEmpty()) {
                // 无脏槽位 = 包含集与上一轮完全相同：占用集可直接复用，不做 O(n) 重建。
                lodOccupancy.clear();
                for (int slot = 0; slot < positions.size(); slot++) {
                    if (lodIncluded[slot]) {
                        lodOccupancy.add(positions.get(slot));
                    }
                }
                for (Integer seed : lodDirty) {
                    int slot = seed.intValue();
                    if (!lodIncluded[slot]) {
                        // 空段标记已计算且被剔除的槽位，null 表示待计算。
                        cachedSegments.set(slot, NO_SEGMENTS);
                        continue;
                    }
                    cachedSegments.set(slot, buildVisibleSegments(positions.get(slot), lodOccupancy));
                }
            }

            // 与全量路径收尾同口径：滞回记忆裁剪为「本轮实际仍被剔除的位置」。
            builder.lodCulledPositions.retainAll(lodCulledThisRevision);

            int[] classes = chronologyClasses.exactArray();
            List<BlockPos> lodPositions = new ArrayList<BlockPos>(includedCount);
            List<LineSegment[]> lodSegments = new ArrayList<LineSegment[]>(includedCount);
            int[] lodClasses = new int[includedCount];
            visibleBlockCount = 0;
            for (int slot = 0; slot < positions.size(); slot++) {
                if (!lodIncluded[slot]) {
                    continue;
                }
                LineSegment[] segments = cachedSegments.get(slot);
                if (segments == null) {
                    segments = buildVisibleSegments(positions.get(slot), lodOccupancy);
                    cachedSegments.set(slot, segments);
                }
                if (segments.length > 0) {
                    visibleBlockCount++;
                }
                lodClasses[lodPositions.size()] = classes[slot];
                lodPositions.add(positions.get(slot));
                lodSegments.add(segments);
            }
            segmentsBuilt = true;
            segmentsBuiltForLod = true;
            PreparedTopology topology = new PreparedTopology(
                lodPositions, lodOccupancy, lodClasses, lodSegments,
                visibleBlockCount, false, culledCount);
            return builder.beginPrepared(
                topology, visuals.withBarThickness(barThickness), anchor);
        }

        /**
         * 刷新代级可见段缓存：只重算新增目标（缓存为 null 的位置）与其 26 邻域中已存在的位置，
         * 其余位置的结果原样复用；同时增量维护 {@code visibleBlockCount}。
         */
        private void refreshVisibleSegments() {
            LinkedHashSet<Integer> dirty = new LinkedHashSet<Integer>();
            for (int index = 0; index < cachedSegments.size(); index++) {
                if (cachedSegments.get(index) == null) {
                    dirty.add(Integer.valueOf(index));
                }
            }
            List<Integer> newlyAdded = new ArrayList<Integer>(dirty);
            for (Integer index : newlyAdded) {
                BlockPos position = positions.get(index.intValue());
                for (int[] offset : NEIGHBOR_OFFSETS) {
                    BlockPos neighbor = position.offset(offset[0], offset[1], offset[2]);
                    if (neighbor == null) {
                        continue;
                    }
                    Integer neighborIndex = positionIndex.get(neighbor);
                    if (neighborIndex != null) {
                        dirty.add(neighborIndex);
                    }
                }
            }
            for (Integer index : dirty) {
                int slot = index.intValue();
                LineSegment[] previous = cachedSegments.get(slot);
                if (previous != null && previous.length > 0) {
                    visibleBlockCount--;
                }
                LineSegment[] segments = buildVisibleSegments(positions.get(slot), occupancy);
                cachedSegments.set(slot, segments);
                if (segments.length > 0) {
                    visibleBlockCount++;
                }
            }
        }

        /** 允许任意线程调用：只置位请求位；实际释放由构建线程在下次 {@link #extend} 入口完成。 */
        public void dispose() {
            disposeRequested = true;
        }

        /** @return 是否已请求或完成释放（构建线程读取为权威值） */
        public boolean isDisposed() {
            return disposed || disposeRequested;
        }

        /** @return 代内累积的唯一目标数（仅构建线程读取） */
        public int getGenerationTargetCount() {
            return chronology.size();
        }

        public int getReanchorDistance() {
            return reanchorDistance;
        }

        /** @return 本代已发生的重锚次数（仅构建线程读取） */
        public int getReanchorCount() {
            return reanchorCount;
        }

        /** @return 累积期类别载体缺失/非法而按 255 兜底的目标准数 */
        public int getSemanticClassFallbackCount() {
            return semanticClassFallbackCount;
        }

        public int getAnchorX() {
            return anchor == null ? 0 : anchor.x;
        }

        public int getAnchorY() {
            return anchor == null ? 0 : anchor.y;
        }

        public int getAnchorZ() {
            return anchor == null ? 0 : anchor.z;
        }

        /** @return 最近一次 {@link #extend} 产出的网格；尚未构建时为 null */
        public ChainPreviewMesh getMesh() {
            return mesh;
        }

        /**
         * @return 代级容量的唯一上限；复用 {@link ChainPreviewMeshBuilder#MAX_RENDER_TARGETS}
         *         （= clientPreviewMaxTargetsHardCap 的默认/夹具上限），不是第二套上限语义
         */
        public int getCapacityLimit() {
            return MAX_RENDER_TARGETS;
        }

        /** @return 代级缓存当前保留的唯一目标数（= chronology / positions / occupancy 的条目数） */
        public int getCacheEntryCount() {
            return positions.size();
        }

        /**
         * @return 代级缓存条目总数（B4.2 有界性口径）：六个容器
         *         （chronology / knownPositions / positions / positionIndex / cachedSegments / occupancy）的条目和。
         *         每个容器都 ≤ {@link #getCapacityLimit()}，因此总量 ≤ 6 × 上限；峰值即记此口径。
         */
        public int getCacheEntryTotal() {
            return chronology.size() + knownPositions.size() + positions.size()
                + positionIndex.size() + cachedSegments.size() + occupancy.size();
        }

        /** @return 代级缓存当前保留的可见段总数（可见边口径；派生上界 12 × 唯一目标数） */
        public int getVisibleSegmentCount() {
            int total = 0;
            for (int index = 0; index < cachedSegments.size(); index++) {
                LineSegment[] segments = cachedSegments.get(index);
                if (segments != null) {
                    total += segments.length;
                }
            }
            return total;
        }

        /** @return 本代是否发生过容量超限（与产物 {@code isTruncated()} 同源，另可独立观察） */
        public boolean isOverflowed() {
            return overflowed;
        }

        /** @return 峰值：代内保留的唯一目标数（B4.2，构建线程写、任意线程读） */
        public int getPeakRetainedTargetCount() {
            return peakRetainedTargets;
        }

        /** @return 峰值：代级缓存条目总数（口径同 {@link #getCacheEntryTotal()}，B4.2） */
        public int getPeakCacheEntryCount() {
            return peakCacheEntries;
        }

        /** @return 峰值：代级可见段总数（B4.2） */
        public int getPeakVisibleSegmentCount() {
            return peakVisibleSegments;
        }

        /** @return 峰值：产物顶点数（B4.2） */
        public int getPeakVertexCount() {
            return peakVertexCount;
        }

        /** @return 峰值：产物索引数（B4.2） */
        public int getPeakIndexCount() {
            return peakIndexCount;
        }

        /** @return 峰值：产物 aux 字节数（B4.2） */
        public int getPeakAuxBytes() {
            return peakAuxBytes;
        }

        /** 容量峰值归零（只影响诊断读数，不影响缓存/网格）；{@link #dispose()} 消费时同样归零。 */
        public void resetCapacityPeaks() {
            peakRetainedTargets = 0;
            peakCacheEntries = 0;
            peakVisibleSegments = 0;
            peakVertexCount = 0;
            peakIndexCount = 0;
            peakAuxBytes = 0;
        }

        /**
         * 把本代容量峰值交接进既有规模计数器通道（B4.2）：逐项取最大值合并，不改动既有计数。
         *
         * <p>由消费方在自己的线程调用（renderer 读取构建产物处 / RenderCache 发布处）；
         * null 为无操作。峰值在会话内以 volatile 读交接，不改变构建线程所有权。</p>
         */
        public void publishCapacityInto(ChainPreviewScaleCounters counters) {
            if (counters == null) {
                return;
            }
            counters.recordCapacity(peakVertexCount, peakIndexCount, peakAuxBytes, peakCacheEntries);
        }

        private int semanticClassAt(int[] semanticClasses, int index) {
            if (semanticClasses == null) {
                // 冻结口径：null = 未提供类别，不计降级（与 BuildSession.semanticClassAt 同口径）。
                return ChainPreviewSemanticClass.UNDEFINED;
            }
            if (index >= semanticClasses.length) {
                semanticClassFallbackCount++;
                return ChainPreviewSemanticClass.UNDEFINED;
            }
            int value = semanticClasses[index];
            int normalized = ChainPreviewSemanticClass.normalize(value);
            if (normalized != value) {
                semanticClassFallbackCount++;
            }
            return normalized;
        }

        private boolean consumeDisposeRequest() {
            if (!disposeRequested) {
                return false;
            }
            disposeRequested = false;
            releaseGenerationCaches();
            resetCapacityPeaks();
            reanchorCount = 0;
            semanticClassFallbackCount = 0;
            disposed = true;
            return true;
        }

        /** 采样容量峰值（构建线程）：缓存条目 / 唯一目标 / 可见段 + 可选产物网格的三项。 */
        private void recordCapacityPeaks(ChainPreviewMesh produced) {
            peakRetainedTargets = Math.max(peakRetainedTargets, chronology.size());
            peakCacheEntries = Math.max(peakCacheEntries, getCacheEntryTotal());
            peakVisibleSegments = Math.max(peakVisibleSegments, getVisibleSegmentCount());
            if (produced != null) {
                peakVertexCount = Math.max(peakVertexCount, produced.getVertexCount());
                peakIndexCount = Math.max(peakIndexCount, produced.getIndexCount());
                peakAuxBytes = Math.max(peakAuxBytes, produced.getAuxByteCount());
            }
        }

        /**
         * 装配会话包装：只转发 {@link MeshBuildSession#advance} 并在 {@link MeshBuildSession#getMesh()}
         * 采样容量峰值——不改变安全点、装配顺序或返回对象身份。
         */
        private final class CapacityTrackedRevision implements MeshBuildSession {

            private final MeshBuildSession delegate;

            private CapacityTrackedRevision(MeshBuildSession delegate) {
                this.delegate = delegate;
            }

            @Override
            public boolean advance(WorkGate gate) {
                return delegate.advance(gate);
            }

            @Override
            public ChainPreviewMesh getMesh() {
                ChainPreviewMesh produced = delegate.getMesh();
                if (produced != null) {
                    recordCapacityPeaks(produced);
                }
                return produced;
            }
        }

        private static int chebyshevDistance(BlockPos first, BlockPos second) {
            long dx = Math.abs((long) first.x - (long) second.x);
            long dy = Math.abs((long) first.y - (long) second.y);
            long dz = Math.abs((long) first.z - (long) second.z);
            return (int) Math.max(dx, Math.max(dy, dz));
        }
    }

    /** Option A：代级缓存的只读拓扑快照（构建线程内传递，不跨线程/不跨代）。 */
    private static final class PreparedTopology {

        private final List<BlockPos> positions;
        private final Set<BlockPos> occupancy;
        private final int[] semanticClasses;
        private final List<LineSegment[]> visibleSegments;
        private final int visibleBlockCount;
        private final boolean truncated;
        /** 本轮 LOD 剔除的目标准数（lod=auto 增量视图；lod=off/全量回退为 0）。 */
        private final int culledTargetCount;

        private PreparedTopology(
                List<BlockPos> positions,
                Set<BlockPos> occupancy,
                int[] semanticClasses,
                List<LineSegment[]> visibleSegments,
                int visibleBlockCount,
                boolean truncated,
                int culledTargetCount) {
            this.positions = positions;
            this.occupancy = occupancy;
            this.semanticClasses = semanticClasses;
            this.visibleSegments = visibleSegments;
            this.visibleBlockCount = visibleBlockCount;
            this.truncated = truncated;
            this.culledTargetCount = Math.max(0, culledTargetCount);
        }
    }

    /** 内部：用代级缓存拓扑装配（Option A）；与全量路径共用同一套 junction/tube 装配代码。 */
    private BuildSession beginPrepared(
            PreparedTopology topology, VisualParameters visuals, BlockPos fixedOrigin) {
        return new BuildSession(
            topology, visuals, fixedOrigin, lodCulledPositions, lodHysteresisResetSignal);
    }

    /** 26 邻域只界定目标可见段的依赖，最终几何继续沿边、端点和位置属性传播。 */
    static final int[][] NEIGHBOR_OFFSETS = createNeighborOffsets();

    private static int[][] createNeighborOffsets() {
        int[][] offsets = new int[26][];
        int cursor = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) {
                        continue;
                    }
                    offsets[cursor++] = new int[] {dx, dy, dz};
                }
            }
        }
        return offsets;
    }

    /** 可恢复构建：有界保留 target、去重世界边，再生成无内部端面的接头与管段。 */
    public static final class BuildSession implements MeshBuildSession {

        private final Iterator<ChainTarget> targetIterator;
        private final VisualParameters visuals;
        private final int[] semanticClasses;
        private final Set<BlockPos> lodCulledPositions;
        private final LodResetSignal lodHysteresisResetSignal;
        private final Set<BlockPos> lodCulledThisBuild;
        /** 显式锚点（代级会话/差分基线）；null = 既有一次性入口（首读目标）。 */
        private final BlockPos fixedOrigin;
        /** Option A：代级缓存拓扑；非 null 时跳过目标采集与逐位置邻域扫描（仅 lod=off 使用）。 */
        private final PreparedTopology preparedTopology;
        private final List<LineSegment[]> preparedSegments;
        private final int[] positionSemanticClasses = new int[MAX_RENDER_TARGETS];
        private final List<BlockPos> positions = new ArrayList<BlockPos>(MAX_RENDER_TARGETS);
        private final Set<BlockPos> occupancy = new HashSet<BlockPos>(MAX_RENDER_TARGETS * 4 / 3 + 1);
        private final Set<GridEdge> edges = new LinkedHashSet<GridEdge>();
        private final Map<GridPoint, Integer> incidence = new LinkedHashMap<GridPoint, Integer>();
        private final Map<GridPoint, Integer> junctionAppearOrders = new LinkedHashMap<GridPoint, Integer>();
        private final Map<MeshVertexKey, Integer> vertexIndices = new LinkedHashMap<MeshVertexKey, Integer>();
        /**
         * 位置 → 该位置分裂出的全部顶点索引（首次创建顶点时登记）。
         *
         * <p>用途单一：构建收尾把 appearOrder / semanticClass 仍按<b>位置</b>取最小值
         * （见 {@link #normalizeAppearOrderByPosition()}）。几何点是最小 incident 目标这个语义
         * 必须跨面成立，否则逐波生长时同一物理位置的不同面会在不同时刻出现，条柱表面露缝。</p>
         */
        private final Map<MeshVertexKey, IntArrayBuilder> positionVertices =
            new LinkedHashMap<MeshVertexKey, IntArrayBuilder>();
        private final FloatArrayBuilder vertices = new FloatArrayBuilder();
        private final FloatArrayBuilder colors = new FloatArrayBuilder();
        private final IntArrayBuilder indices = new IntArrayBuilder();
        private final ByteArrayBuilder aux = new ByteArrayBuilder();
        private final ByteArrayBuilder directions = new ByteArrayBuilder();

        private int targetReadCount;
        private int semanticClassFallbackCount;
        private int culledTargetCount;
        private int pointCursor;
        private int segmentCursor;
        private int visibleBlockCount;
        private int geometryPhase;
        private int currentFaceCursor;
        private int currentFaceCount;
        private int currentAppearOrder = ChainPreviewMesh.APPEAR_ORDER_UNDEFINED;
        private boolean currentFacesAreTube;
        private boolean truncated;
        private BlockPos currentPoint;
        private BlockPos meshOrigin;
        private LineSegment[] currentSegments = new LineSegment[0];
        private Iterator<Map.Entry<GridPoint, Integer>> junctionIterator;
        private Iterator<GridEdge> edgeIterator;
        private MeshVertexKey[] currentCorners;
        private int[] currentFaces;
        private ChainPreviewMesh mesh;

        private BuildSession(
                Iterable<ChainTarget> targets,
                VisualParameters visuals,
                int[] semanticClasses,
                Set<BlockPos> lodCulledPositions,
                LodResetSignal lodHysteresisResetSignal,
                BlockPos fixedOrigin) {
            this.targetIterator = targets.iterator();
            this.visuals = visuals;
            this.semanticClasses = semanticClasses == null
                ? null
                : Arrays.copyOf(semanticClasses, semanticClasses.length);
            this.lodCulledPositions = lodCulledPositions;
            this.lodHysteresisResetSignal = lodHysteresisResetSignal;
            this.lodCulledThisBuild = visuals.isLodEnabled()
                ? new HashSet<BlockPos>()
                : null;
            this.fixedOrigin = fixedOrigin;
            this.meshOrigin = fixedOrigin;
            this.preparedTopology = null;
            this.preparedSegments = null;
        }

        /** Option A：用代级缓存拓扑直接进入装配阶段（跳过采集与邻域扫描）。 */
        private BuildSession(
                PreparedTopology topology,
                VisualParameters visuals,
                BlockPos fixedOrigin,
                Set<BlockPos> lodCulledPositions,
                LodResetSignal lodHysteresisResetSignal) {
            this.targetIterator = Collections.<ChainTarget>emptyList().iterator();
            this.visuals = visuals;
            this.semanticClasses = null;
            this.lodCulledPositions = lodCulledPositions;
            this.lodHysteresisResetSignal = lodHysteresisResetSignal;
            this.lodCulledThisBuild = null;
            this.fixedOrigin = fixedOrigin;
            this.meshOrigin = fixedOrigin;
            this.preparedTopology = topology;
            this.preparedSegments = topology.visibleSegments;
            this.truncated = topology.truncated;
            this.culledTargetCount = topology.culledTargetCount;
            this.visibleBlockCount = topology.visibleBlockCount;
            this.positions.addAll(topology.positions);
            this.occupancy.addAll(topology.occupancy);
            int classCount = Math.min(
                topology.semanticClasses.length, this.positionSemanticClasses.length);
            System.arraycopy(
                topology.semanticClasses, 0, this.positionSemanticClasses, 0, classCount);
        }

        /**
         * 推进到 gate 要求让出或网格完成。
         *
         * @return 完成时为 true
         */
        @Override
        public boolean advance(WorkGate gate) {
            WorkGate effectiveGate = gate == null ? NEVER_YIELD : gate;
            consumeLodHysteresisReset();
            if (mesh != null) {
                return true;
            }
            if (!collectTargets(effectiveGate) || !collectVisibleEdges(effectiveGate)) {
                return false;
            }
            if (!buildJunctions(effectiveGate) || !buildTubes(effectiveGate)) {
                return false;
            }
            finishMesh();
            return true;
        }

        /** 收集阶段只在读取目标前让出；类别索引、去重与 LOD 配额仍按原始目标流推进。 */
        private boolean collectTargets(WorkGate gate) {
            while (!truncated && targetIterator.hasNext()) {
                if (gate.shouldYield()) {
                    return false;
                }
                ChainTarget target = targetIterator.next();
                int semanticClass = semanticClassAt(targetReadCount++);
                if (target == null) {
                    continue;
                }
                BlockPos position = new BlockPos(target.getX(), target.getY(), target.getZ());
                if (visuals.isLodEnabled() && shouldCullForLod(position)) {
                    // LOD=auto：远处散点在构建期直接不生成几何，不占配额也不进入拓扑。
                    culledTargetCount++;
                    continue;
                }
                if (occupancy.contains(position)) {
                    // 重复 target 不占配额，也不进入拓扑；类别取首次出现（= 最小出现序号）。
                    continue;
                }
                if (occupancy.size() >= MAX_RENDER_TARGETS) {
                    truncated = true;
                    break;
                }
                occupancy.add(position);
                positionSemanticClasses[positions.size()] = semanticClass;
                positions.add(position);
                if (meshOrigin == null) {
                    meshOrigin = position;
                }
            }
            return true;
        }

        /** 可见边阶段保留当前目标与段游标，恢复时不重读目标、不重复登记边。 */
        private boolean collectVisibleEdges(WorkGate gate) {
            while (pointCursor < positions.size() || currentPoint != null) {
                if (currentPoint == null) {
                    if (gate.shouldYield()) {
                        return false;
                    }
                    int appearOrder = pointCursor++;
                    currentPoint = positions.get(appearOrder);
                    currentAppearOrder = appearOrder;
                    if (preparedSegments != null) {
                        // 装配复用已按 26 邻域更新的代级可见段缓存。
                        currentSegments = preparedSegments.get(appearOrder);
                    } else {
                        currentSegments = buildVisibleSegments(currentPoint, occupancy);
                        if (currentSegments.length > 0) {
                            visibleBlockCount++;
                        }
                    }
                    segmentCursor = 0;
                }

                while (segmentCursor < currentSegments.length) {
                    if (gate.shouldYield()) {
                        return false;
                    }
                    registerEdge(currentPoint, currentSegments[segmentCursor++], currentAppearOrder);
                }
                currentPoint = null;
                currentSegments = new LineSegment[0];
            }
            return true;
        }

        /** 接头必须先于管段装配，首写顶点与最小 incident 目标的顺序由此保持。 */
        private boolean buildJunctions(WorkGate gate) {
            if (geometryPhase == 0) {
                junctionIterator = incidence.entrySet().iterator();
                geometryPhase = 1;
            }
            if (geometryPhase != 1) {
                return true;
            }
            while (junctionIterator.hasNext() || currentCorners != null) {
                if (currentCorners == null) {
                    if (gate.shouldYield()) {
                        return false;
                    }
                    Map.Entry<GridPoint, Integer> entry = junctionIterator.next();
                    int mask = entry.getValue().intValue();
                    if (isStraight(mask)) {
                        continue;
                    }
                    Integer appearOrder = junctionAppearOrders.get(entry.getKey());
                    currentAppearOrder = appearOrder == null
                        ? ChainPreviewMesh.APPEAR_ORDER_UNDEFINED
                        : appearOrder.intValue();
                    currentFacesAreTube = false;
                    currentCorners = junctionCorners(entry.getKey());
                    currentFaces = junctionFaces(mask);
                    currentFaceCursor = 0;
                    currentFaceCount = currentFaces.length;
                }
                if (!appendCurrentFaces(gate)) {
                    return false;
                }
            }
            edgeIterator = edges.iterator();
            geometryPhase = 2;
            return true;
        }

        private boolean buildTubes(WorkGate gate) {
            if (geometryPhase != 2) {
                return true;
            }
            while (edgeIterator.hasNext() || currentCorners != null) {
                if (currentCorners == null) {
                    if (gate.shouldYield()) {
                        return false;
                    }
                    GridEdge edge = edgeIterator.next();
                    currentAppearOrder = edge.appearOrder;
                    currentFacesAreTube = true;
                    currentCorners = tubeCorners(edge);
                    currentFaces = TUBE_FACES_BY_AXIS[edge.axis];
                    currentFaceCursor = 0;
                    currentFaceCount = currentFaces.length;
                }
                if (!appendCurrentFaces(gate)) {
                    return false;
                }
            }
            geometryPhase = 3;
            return true;
        }

        /** 面发射完成后才清理当前几何；让出时保留 corners、类别、管段槽位及面游标。 */
        private boolean appendCurrentFaces(WorkGate gate) {
            while (currentFaceCursor < currentFaceCount) {
                if (gate.shouldYield()) {
                    return false;
                }
                appendCurrentFace();
            }
            clearCurrentGeometry();
            return true;
        }

        private void finishMesh() {
            // 顶点按面分裂，appearOrder 与 semanticClass 仍按位置合并最小 incident 值。
            // 必须早于 aux.exactArray()——后者可能返回副本，之后再改 builder 就落不到 mesh 上。
            normalizeAppearOrderByPosition();

            mesh = new ChainPreviewMesh(
                vertices.backingArray(),
                vertices.size(),
                colors.backingArray(),
                colors.size(),
                indices.backingArray(),
                indices.size(),
                meshOrigin == null ? 0 : meshOrigin.x,
                meshOrigin == null ? 0 : meshOrigin.y,
                meshOrigin == null ? 0 : meshOrigin.z,
                visibleBlockCount,
                truncated,
                culledTargetCount,
                aux.exactArray(),
                directions.exactArray());
            if (lodCulledThisBuild != null) {
                // 成功构建结束（lod=auto）：把滞回记忆裁剪为「本轮实际仍被剔除的位置」，
                // 换代/目标消失后不残留旧条目；lod=off 完全不触碰记忆。
                lodCulledPositions.retainAll(lodCulledThisBuild);
            }
            consumeLodHysteresisReset();
        }

        /** 构建线程消费主线程的清理请求；返回是否实际清理。 */
        private boolean consumeLodHysteresisReset() {
            return consumeLodReset(lodHysteresisResetSignal, lodCulledPositions);
        }

        public boolean isComplete() {
            return mesh != null;
        }

        @Override
        public ChainPreviewMesh getMesh() {
            if (mesh == null) {
                throw new IllegalStateException("Preview mesh build is not complete");
            }
            return mesh;
        }

        /**
         * @return 因载体缺失、越界或元素非法而按 255 兜底的目标准数；构建期即可观察，
         *         用于确认「长度不一致」没有被静默错位吞掉
         */
        public int getSemanticClassFallbackCount() {
            return semanticClassFallbackCount;
        }

        /**
         * @return 本轮因 alpha &lt;= lodMinAlpha 被剔除的目标（条柱）数；lod=off 恒 0。
         *         计数单位为「目标」，与 {@link ChainPreviewMesh#getCulledTargetCount()} 同源
         */
        public int getCulledTargetCount() {
            return culledTargetCount;
        }

        /**
         * LOD 双阈值判定：方块中心 alpha &lt;= enter 时剔除；已剔除目标必须 alpha &gt;=
         * exit（enter + {@link VisualParameters#LOD_EXIT_ALPHA_MARGIN}）才恢复，
         * 因此阈值附近来回不会闪烁。状态由 Builder 持有并跨 session 复用（仅构建线程）。
         */
        private boolean shouldCullForLod(BlockPos position) {
            return decideLodCull(lodCulledPositions, visuals, position, lodCulledThisBuild);
        }

        /** 载体按原始目标流索引取值；越界/非法值经 {@link ChainPreviewSemanticClass#normalize(int)} 兜底并计数。 */
        private int semanticClassAt(int targetIndex) {
            if (semanticClasses == null) {
                return ChainPreviewSemanticClass.UNDEFINED;
            }
            if (targetIndex >= semanticClasses.length) {
                recordSemanticClassFallback();
                return ChainPreviewSemanticClass.UNDEFINED;
            }
            int value = semanticClasses[targetIndex];
            int normalized = ChainPreviewSemanticClass.normalize(value);
            if (normalized != value) {
                recordSemanticClassFallback();
            }
            return normalized;
        }

        private void recordSemanticClassFallback() {
            semanticClassFallbackCount++;
            SEMANTIC_CLASS_FALLBACKS.incrementAndGet();
        }

        /** 顶点类别与 appearOrder 同源：取最小 incident 目标（即该出现序号）的类别。 */
        private int semanticClassForOrder(int appearOrder) {
            if (appearOrder == ChainPreviewMesh.APPEAR_ORDER_UNDEFINED
                    || appearOrder < 0
                    || appearOrder >= positions.size()) {
                return ChainPreviewSemanticClass.UNDEFINED;
            }
            return positionSemanticClasses[appearOrder];
        }

        private void registerEdge(BlockPos position, LineSegment segment, int appearOrder) {
            GridEdge edge = GridEdge.from(position, segment, appearOrder);
            if (!edges.add(edge)) {
                return;
            }
            addIncidence(edge.start, positiveDirection(edge.axis), appearOrder);
            addIncidence(edge.end, negativeDirection(edge.axis), appearOrder);
        }

        private void addIncidence(GridPoint point, int direction, int appearOrder) {
            Integer current = incidence.get(point);
            int mask = current == null ? 0 : current.intValue();
            incidence.put(point, Integer.valueOf(mask | direction));
            if (!junctionAppearOrders.containsKey(point)) {
                // positions 按出现顺序处理，首次登记即该接头的最小 appearOrder。
                junctionAppearOrders.put(point, Integer.valueOf(appearOrder));
            }
        }

        private MeshVertexKey[] junctionCorners(GridPoint point) {
            return ChainPreviewMeshBuilder.junctionCorners(point);
        }

        private int[] junctionFaces(int mask) {
            return ChainPreviewMeshBuilder.junctionFaces(mask);
        }

        private MeshVertexKey[] tubeCorners(GridEdge edge) {
            return ChainPreviewMeshBuilder.tubeCorners(edge, isJunction(edge.start), isJunction(edge.end));
        }

        private boolean isJunction(GridPoint point) {
            Integer mask = incidence.get(point);
            return mask != null && !isStraight(mask.intValue());
        }

        private void appendCurrentFace() {
            int slot = currentFaceCursor++;
            // slot = TUBE_FACES_BY_AXIS[axis] 下标（横截面象限槽位）；本轮实测仅 0/1 会被首写，
            // 2/3 数值域合法但不可达（见类 javadoc）。
            int tubeEdge = currentFacesAreTube ? slot : ChainPreviewMesh.AUX_UNDEFINED;
            appendFace(currentCorners, currentFaces[slot], tubeEdge, currentAppearOrder);
        }

        private void appendFace(MeshVertexKey[] corners, int face, int tubeEdge, int appearOrder) {
            int faceOffset = face * 4;
            float[] normal = FACE_NORMALS[face];
            for (int corner = 0; corner < 4; corner++) {
                // 顶点按位置与面共同标识，外扩方向取该面法线。
                indices.add(vertexIndex(
                    corners[CUBOID_QUAD_INDICES[faceOffset + corner]], face, tubeEdge, appearOrder, normal));
            }
        }

        private int vertexIndex(MeshVertexKey key, int face, int tubeEdge, int appearOrder, float[] normal) {
            MeshVertexKey vertexKey = key.tiedToFace(face);
            Integer existing = vertexIndices.get(vertexKey);
            if (existing != null) {
                int index = existing.intValue();
                // 面归属已纳入顶点身份，同一顶点保持单一法线。
                mergeAppearOrder(index, appearOrder);
                return index;
            }
            int index = vertices.size() / 3;
            float halfThickness = visuals.barThickness * 0.5F;
            float x = localCoordinate(key.x, key.offsetX, meshOrigin.x, halfThickness);
            float y = localCoordinate(key.y, key.offsetY, meshOrigin.y, halfThickness);
            float z = localCoordinate(key.z, key.offsetZ, meshOrigin.z, halfThickness);
            vertices.add(x);
            vertices.add(y);
            vertices.add(z);
            directions.add(directionByte(normal[0]));
            directions.add(directionByte(normal[1]));
            directions.add(directionByte(normal[2]));
            directions.add((byte) 0);
            float alpha = visuals.alphaFor(meshOrigin.x + (double) x, meshOrigin.y + (double) y,
                meshOrigin.z + (double) z);
            // 面朝向明暗（view-independent）：关闭时系数精确为 1.0（乘法幺元），
            // 三次乘法逐位等于现状；开启时与 shader 侧同表同式（字面常量 × palette 常量）。
            float shade = visuals.isFaceShadingEnabled()
                ? faceShading(normal[0], normal[1], normal[2]) : 1.0F;
            int semanticClass = semanticClassForOrder(appearOrder);
            colors.add(visuals.colorChannel(semanticClass, 16) * shade);
            colors.add(visuals.colorChannel(semanticClass, 8) * shade);
            colors.add(visuals.colorChannel(semanticClass, 0) * shade);
            colors.add(alpha);
            // 顶点属性契约（真源：preview.vert 头部属性段）/语义类别表（真源：ChainPreviewSemanticClass）：semanticClass 与 appearOrder 同源（最小 incident 目标）。
            aux.add((byte) semanticClassForOrder(appearOrder));
            aux.add((byte) tubeEdge);
            aux.add((byte) (appearOrder & 0xFF));
            aux.add((byte) ((appearOrder >>> 8) & 0xFF));
            vertexIndices.put(vertexKey, Integer.valueOf(index));
            MeshVertexKey positionKey = key.byPosition();
            IntArrayBuilder siblings = positionVertices.get(positionKey);
            if (siblings == null) {
                siblings = new IntArrayBuilder();
                positionVertices.put(positionKey, siblings);
            }
            siblings.add(index);
            return index;
        }

        /**
         * 构建收尾：把 appearOrder / semanticClass 仍按<b>位置</b>取最小值。
         *
         * <p>顶点按面分裂后，同一几何点会有多个顶点（每面一个），而「最小 incident 目标序号」
         * 是<b>位置</b>的语义不是面的语义。若不做这一步，逐波生长时同一物理位置的不同面
         * 会在不同时刻出现，条柱表面露缝；几何点归属目标的最小序号也会因面而异。</p>
         *
         * <p>两遍 O(n)：先按位置求最小序号，再写回该位置的全部顶点。临时映射在收尾后清空。</p>
         */
        private void normalizeAppearOrderByPosition() {
            if (positionVertices.isEmpty()) {
                return;
            }
            Map<MeshVertexKey, Integer> minimumOrder = new LinkedHashMap<MeshVertexKey, Integer>();
            for (Map.Entry<MeshVertexKey, IntArrayBuilder> entry : positionVertices.entrySet()) {
                IntArrayBuilder members = entry.getValue();
                int minimum = Integer.MAX_VALUE;
                boolean defined = false;
                for (int slot = 0; slot < members.size(); slot++) {
                    int order = readAppearOrder(members.get(slot));
                    if (order == ChainPreviewMesh.APPEAR_ORDER_UNDEFINED) {
                        continue;
                    }
                    defined = true;
                    if (order < minimum) {
                        minimum = order;
                    }
                }
                if (defined) {
                    minimumOrder.put(entry.getKey(), Integer.valueOf(minimum));
                }
            }
            for (Map.Entry<MeshVertexKey, IntArrayBuilder> entry : positionVertices.entrySet()) {
                Integer minimum = minimumOrder.get(entry.getKey());
                if (minimum == null) {
                    continue;
                }
                IntArrayBuilder members = entry.getValue();
                for (int slot = 0; slot < members.size(); slot++) {
                    writeAppearOrder(members.get(slot), minimum.intValue());
                }
            }
            positionVertices.clear();
        }

        /** @return 该顶点当前的 appearOrder（小端 u16） */
        private int readAppearOrder(int vertexIndex) {
            int offset = vertexIndex * ChainPreviewMesh.AUX_BYTES_PER_VERTEX;
            return (aux.get(offset + 2) & 0xFF) | ((aux.get(offset + 3) & 0xFF) << 8);
        }

        /** 写入 appearOrder（semanticClass 与序号同源，必须一起更新）。 */
        private void writeAppearOrder(int vertexIndex, int appearOrder) {
            int offset = vertexIndex * ChainPreviewMesh.AUX_BYTES_PER_VERTEX;
            int semanticClass = semanticClassForOrder(appearOrder);
            aux.set(offset, (byte) semanticClass);
            aux.set(offset + 2, (byte) (appearOrder & 0xFF));
            aux.set(offset + 3, (byte) ((appearOrder >>> 8) & 0xFF));
            int directionOffset = vertexIndex * ChainPreviewMesh.DIRECTION_BYTES_PER_VERTEX;
            float shade = visuals.isFaceShadingEnabled() ? faceShading(
                directionComponent(directions.get(directionOffset)),
                directionComponent(directions.get(directionOffset + 1)),
                directionComponent(directions.get(directionOffset + 2))) : 1.0F;
            int colorOffset = vertexIndex * 4;
            colors.values[colorOffset] = visuals.colorChannel(semanticClass, 16) * shade;
            colors.values[colorOffset + 1] = visuals.colorChannel(semanticClass, 8) * shade;
            colors.values[colorOffset + 2] = visuals.colorChannel(semanticClass, 0) * shade;
        }

        /**
         * 同一顶点的 appearOrder 与 semanticClass 取所有 incident 目标序号的最小值对应的目标
         * （后写命中同 key 时取 min 更新，类别随序号一起更新）。
         */
        private void mergeAppearOrder(int vertexIndex, int appearOrder) {
            if (appearOrder == ChainPreviewMesh.APPEAR_ORDER_UNDEFINED) {
                return;
            }
            int offset = vertexIndex * ChainPreviewMesh.AUX_BYTES_PER_VERTEX;
            int current = (aux.get(offset + 2) & 0xFF) | ((aux.get(offset + 3) & 0xFF) << 8);
            if (current == ChainPreviewMesh.APPEAR_ORDER_UNDEFINED || appearOrder < current) {
                writeAppearOrder(vertexIndex, appearOrder);
            }
        }

        private void clearCurrentGeometry() {
            currentCorners = null;
            currentFaces = null;
            currentFaceCursor = 0;
            currentFaceCount = 0;
        }
    }

    /** 距离效果的可恢复 color-only session。 */
    public static final class ColorBuildSession implements MeshBuildSession {

        private final ChainPreviewMesh source;
        private final VisualParameters visuals;
        private float[] colors;
        private int vertexCursor;
        private ChainPreviewMesh mesh;

        private ColorBuildSession(ChainPreviewMesh source, VisualParameters visuals) {
            this.source = source;
            this.visuals = visuals;
        }

        @Override
        public boolean advance(WorkGate gate) {
            WorkGate effectiveGate = gate == null ? NEVER_YIELD : gate;
            if (mesh != null) {
                return true;
            }
            if (colors == null) {
                if (effectiveGate.shouldYield()) {
                    return false;
                }
                colors = new float[source.getColorFloatCount()];
            }

            float[] vertices = source.vertexArray();
            int vertexCount = source.getVertexFloatCount() / 3;
            while (vertexCursor < vertexCount) {
                if (effectiveGate.shouldYield()) {
                    return false;
                }
                int vertexOffset = vertexCursor * 3;
                float alpha = visuals.alphaFor(
                    source.getOriginX() + (double) vertices[vertexOffset],
                    source.getOriginY() + (double) vertices[vertexOffset + 1],
                    source.getOriginZ() + (double) vertices[vertexOffset + 2]);
                int colorOffset = vertexCursor * 4;
                // 面朝向明暗：距离刷新（recolor）必须与全量装配用同一张亮度表，否则开明暗后
                // 「换相机 → 颜色流丢面朝向」；方向字节是 mesh 自带的唯一方向真相源。
                float shade = faceShadingFactor(source, vertexCursor, visuals);
                byte[] semantic = source.auxArray();
                int semanticClass = semantic == null ? ChainPreviewSemanticClass.UNDEFINED
                    : semantic[vertexCursor * ChainPreviewMesh.AUX_BYTES_PER_VERTEX] & 0xFF;
                colors[colorOffset] = visuals.colorChannel(semanticClass, 16) * shade;
                colors[colorOffset + 1] = visuals.colorChannel(semanticClass, 8) * shade;
                colors[colorOffset + 2] = visuals.colorChannel(semanticClass, 0) * shade;
                colors[colorOffset + 3] = alpha;
                vertexCursor++;
            }
            mesh = source.withColors(colors, colors.length);
            return true;
        }

        @Override
        public ChainPreviewMesh getMesh() {
            if (mesh == null) {
                throw new IllegalStateException("Preview mesh recolor is not complete");
            }
            return mesh;
        }

        /**
         * 亮度系数：从 mesh 的方向字节流还原面法线后查 {@link ChainPreviewMeshBuilder#faceShading}。
         *
         * <p>与 {@code BuildSession#vertexIndex} 用的是同一张表、同一个乘法；方向流缺失或越界时
         * 返回恒等 1.0（不压暗），保证 recolor 与全量装配逐位一致（BaselineColorStreamContractTest
         * 的 recolor 等价断言在明暗档下仍成立）。</p>
         */
        private static float faceShadingFactor(ChainPreviewMesh mesh, int vertex, VisualParameters visuals) {
            if (!visuals.isFaceShadingEnabled()) {
                return 1.0F;
            }
            byte[] directions = mesh.directionArray();
            int offset = vertex * ChainPreviewMesh.DIRECTION_BYTES_PER_VERTEX;
            if (directions == null || offset < 0
                    || offset + 2 >= directions.length) {
                return 1.0F;
            }
            return faceShading(
                directionComponent(directions[offset]),
                directionComponent(directions[offset + 1]),
                directionComponent(directions[offset + 2]));
        }
    }

    static LineSegment[] buildVisibleSegments(BlockPos position, Set<BlockPos> occupancy) {
        Set<String> connections = new HashSet<String>();
        for (DirectionConfig direction : DIRECTION_CONFIGS) {
            if (occupancy.contains(position.offset(direction.offsetX, direction.offsetY, direction.offsetZ))) {
                connections.add(direction.direction);
            }
        }

        Set<LineSegment> visibleSegments = new LinkedHashSet<LineSegment>();
        Collections.addAll(visibleSegments, COMPLETE_SEGMENTS);
        for (String direction : connections) {
            if (direction.length() == 2) {
                removeSegments(visibleSegments, direction, connections);
            }
        }
        return visibleSegments.toArray(new LineSegment[visibleSegments.size()]);
    }

    private static void removeSegments(
            Set<LineSegment> visibleSegments, String direction, Set<String> connections) {
        LineSegment[] faceSegments = SEGMENTS_BY_DIRECTION.get(direction);
        if (faceSegments != null) {
            for (LineSegment segment : faceSegments) {
                visibleSegments.remove(segment);
            }
        }

        for (Map.Entry<String, LineSegment[]> entry : SEGMENTS_BY_DIRECTION.entrySet()) {
            String diagonalDirection = entry.getKey();
            if (diagonalDirection.length() == 2) {
                continue;
            }
            String directionA = diagonalDirection.substring(0, 2);
            String directionB = diagonalDirection.substring(2, 4);
            if (!direction.equals(directionA) && !direction.equals(directionB)) {
                continue;
            }
            if (connections.contains(diagonalDirection)) {
                continue;
            }
            if (connections.contains(directionA) && connections.contains(directionB)) {
                Collections.addAll(visibleSegments, entry.getValue());
            }
        }
    }

    static int positiveDirection(int axis) {
        if (axis == AXIS_X) {
            return DIRECTION_X_POSITIVE;
        }
        if (axis == AXIS_Y) {
            return DIRECTION_Y_POSITIVE;
        }
        return DIRECTION_Z_POSITIVE;
    }

    static int negativeDirection(int axis) {
        if (axis == AXIS_X) {
            return DIRECTION_X_NEGATIVE;
        }
        if (axis == AXIS_Y) {
            return DIRECTION_Y_NEGATIVE;
        }
        return DIRECTION_Z_NEGATIVE;
    }

    static boolean isStraight(int mask) {
        return mask == (DIRECTION_X_NEGATIVE | DIRECTION_X_POSITIVE)
            || mask == (DIRECTION_Y_NEGATIVE | DIRECTION_Y_POSITIVE)
            || mask == (DIRECTION_Z_NEGATIVE | DIRECTION_Z_POSITIVE);
    }

    static MeshVertexKey[] cuboidCorners(
            long minX, int minOffsetX, long maxX, int maxOffsetX,
            long minY, int minOffsetY, long maxY, int maxOffsetY,
            long minZ, int minOffsetZ, long maxZ, int maxOffsetZ) {
        return new MeshVertexKey[] {
            new MeshVertexKey(minX, minOffsetX, minY, minOffsetY, maxZ, maxOffsetZ),
            new MeshVertexKey(maxX, maxOffsetX, minY, minOffsetY, maxZ, maxOffsetZ),
            new MeshVertexKey(maxX, maxOffsetX, maxY, maxOffsetY, maxZ, maxOffsetZ),
            new MeshVertexKey(minX, minOffsetX, maxY, maxOffsetY, maxZ, maxOffsetZ),
            new MeshVertexKey(minX, minOffsetX, minY, minOffsetY, minZ, minOffsetZ),
            new MeshVertexKey(maxX, maxOffsetX, minY, minOffsetY, minZ, minOffsetZ),
            new MeshVertexKey(maxX, maxOffsetX, maxY, maxOffsetY, minZ, minOffsetZ),
            new MeshVertexKey(minX, minOffsetX, maxY, maxOffsetY, minZ, minOffsetZ)
        };
    }

    static MeshVertexKey[] junctionCorners(GridPoint point) {
        return cuboidCorners(
            point.x, -1, point.x, 1,
            point.y, -1, point.y, 1,
            point.z, -1, point.z, 1);
    }

    static int[] junctionFaces(int mask) {
        int count = 0;
        for (int direction : FACE_DIRECTIONS) {
            if ((mask & direction) == 0) {
                count++;
            }
        }
        int[] faces = new int[count];
        int cursor = 0;
        for (int face = 0; face < FACE_DIRECTIONS.length; face++) {
            if ((mask & FACE_DIRECTIONS[face]) == 0) {
                faces[cursor++] = face;
            }
        }
        return faces;
    }

    static MeshVertexKey[] tubeCorners(GridEdge edge, boolean startJunction, boolean endJunction) {
        int startOffset = startJunction ? 1 : 0;
        int endOffset = endJunction ? -1 : 0;
        if (edge.axis == AXIS_X) {
            return cuboidCorners(
                edge.start.x, startOffset, edge.end.x, endOffset,
                edge.start.y, -1, edge.start.y, 1,
                edge.start.z, -1, edge.start.z, 1);
        }
        if (edge.axis == AXIS_Y) {
            return cuboidCorners(
                edge.start.x, -1, edge.start.x, 1,
                edge.start.y, startOffset, edge.end.y, endOffset,
                edge.start.z, -1, edge.start.z, 1);
        }
        return cuboidCorners(
            edge.start.x, -1, edge.start.x, 1,
            edge.start.y, -1, edge.start.y, 1,
            edge.start.z, startOffset, edge.end.z, endOffset);
    }

    static float localCoordinate(long coordinate, int thicknessOffset, int origin, float halfThickness) {
        return (float) ((double) coordinate - origin + thicknessOffset * (double) halfThickness);
    }

    private static Map<String, LineSegment[]> createSegmentsByDirection() {
        Map<String, LineSegment[]> map = new LinkedHashMap<String, LineSegment[]>();
        map.put("YP", new LineSegment[] {new LineSegment(2, 3), new LineSegment(6, 7), new LineSegment(2, 6), new LineSegment(3, 7)});
        map.put("YN", new LineSegment[] {new LineSegment(0, 1), new LineSegment(4, 5), new LineSegment(0, 4), new LineSegment(1, 5)});
        map.put("XP", new LineSegment[] {new LineSegment(1, 2), new LineSegment(5, 6), new LineSegment(1, 5), new LineSegment(2, 6)});
        map.put("XN", new LineSegment[] {new LineSegment(0, 3), new LineSegment(4, 7), new LineSegment(0, 4), new LineSegment(3, 7)});
        map.put("ZP", new LineSegment[] {new LineSegment(0, 1), new LineSegment(1, 2), new LineSegment(2, 3), new LineSegment(0, 3)});
        map.put("ZN", new LineSegment[] {new LineSegment(4, 5), new LineSegment(5, 6), new LineSegment(6, 7), new LineSegment(4, 7)});
        map.put("XPYP", new LineSegment[] {new LineSegment(2, 6)});
        map.put("XPYN", new LineSegment[] {new LineSegment(1, 5)});
        map.put("XPZP", new LineSegment[] {new LineSegment(1, 2)});
        map.put("XPZN", new LineSegment[] {new LineSegment(5, 6)});
        map.put("XNYP", new LineSegment[] {new LineSegment(3, 7)});
        map.put("XNYN", new LineSegment[] {new LineSegment(0, 4)});
        map.put("XNZP", new LineSegment[] {new LineSegment(0, 3)});
        map.put("XNZN", new LineSegment[] {new LineSegment(4, 7)});
        map.put("YPZP", new LineSegment[] {new LineSegment(2, 3)});
        map.put("YPZN", new LineSegment[] {new LineSegment(6, 7)});
        map.put("YNZP", new LineSegment[] {new LineSegment(0, 1)});
        map.put("YNZN", new LineSegment[] {new LineSegment(4, 5)});
        return map;
    }

    private static DirectionConfig[] createDirectionConfigs() {
        return new DirectionConfig[] {
            new DirectionConfig("YP", 0, 1, 0),
            new DirectionConfig("YN", 0, -1, 0),
            new DirectionConfig("XP", 1, 0, 0),
            new DirectionConfig("XN", -1, 0, 0),
            new DirectionConfig("ZP", 0, 0, 1),
            new DirectionConfig("ZN", 0, 0, -1),
            new DirectionConfig("XPYP", 1, 1, 0),
            new DirectionConfig("XPYN", 1, -1, 0),
            new DirectionConfig("XPZP", 1, 0, 1),
            new DirectionConfig("XPZN", 1, 0, -1),
            new DirectionConfig("XNYP", -1, 1, 0),
            new DirectionConfig("XNYN", -1, -1, 0),
            new DirectionConfig("XNZP", -1, 0, 1),
            new DirectionConfig("XNZN", -1, 0, -1),
            new DirectionConfig("YPZP", 0, 1, 1),
            new DirectionConfig("YPZN", 0, 1, -1),
            new DirectionConfig("YNZP", 0, -1, 1),
            new DirectionConfig("YNZN", 0, -1, -1)
        };
    }

    static final class GridPoint implements Comparable<GridPoint> {

        final long x;
        final long y;
        final long z;

        GridPoint(long x, long y, long z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public int compareTo(GridPoint other) {
            if (x != other.x) {
                return x < other.x ? -1 : 1;
            }
            if (y != other.y) {
                return y < other.y ? -1 : 1;
            }
            if (z != other.z) {
                return z < other.z ? -1 : 1;
            }
            return 0;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof GridPoint)) {
                return false;
            }
            GridPoint that = (GridPoint) other;
            return x == that.x && y == that.y && z == that.z;
        }

        @Override
        public int hashCode() {
            int result = longHash(x);
            result = 31 * result + longHash(y);
            result = 31 * result + longHash(z);
            return result;
        }
    }

    static final class GridEdge {

        final GridPoint start;
        final GridPoint end;
        final int axis;
        final int appearOrder;

        GridEdge(GridPoint first, GridPoint second, int appearOrder) {
            if (first.compareTo(second) <= 0) {
                start = first;
                end = second;
            } else {
                start = second;
                end = first;
            }
            if (start.x != end.x) {
                axis = AXIS_X;
            } else if (start.y != end.y) {
                axis = AXIS_Y;
            } else if (start.z != end.z) {
                axis = AXIS_Z;
            } else {
                throw new IllegalArgumentException("grid edge endpoints must differ");
            }
            this.appearOrder = appearOrder;
        }

        static GridEdge from(BlockPos position, LineSegment segment, int appearOrder) {
            int firstOffset = segment.start * 3;
            int secondOffset = segment.end * 3;
            GridPoint first = new GridPoint(
                (long) position.x + (long) UNIT_CUBE_VERTICES[firstOffset],
                (long) position.y + (long) UNIT_CUBE_VERTICES[firstOffset + 1],
                (long) position.z + (long) UNIT_CUBE_VERTICES[firstOffset + 2]);
            GridPoint second = new GridPoint(
                (long) position.x + (long) UNIT_CUBE_VERTICES[secondOffset],
                (long) position.y + (long) UNIT_CUBE_VERTICES[secondOffset + 1],
                (long) position.z + (long) UNIT_CUBE_VERTICES[secondOffset + 2]);
            return new GridEdge(first, second, appearOrder);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof GridEdge)) {
                return false;
            }
            GridEdge that = (GridEdge) other;
            return start.equals(that.start) && end.equals(that.end);
        }

        @Override
        public int hashCode() {
            return 31 * start.hashCode() + end.hashCode();
        }
    }

    static final class MeshVertexKey {

        /** 位置键约定：{@code face == POSITION_KEY_FACE} 表示「只按位置」的键（appearOrder 合并用）。 */
        private static final int POSITION_KEY_FACE = -1;

        final long x;
        final long y;
        final long z;
        final int offsetX;
        final int offsetY;
        final int offsetZ;
        /**
         * 所属面（0..5）或 {@link #POSITION_KEY_FACE}。
         *
         * <p><b>T51 方案 A：顶点按面分裂。</b>条柱几何的每个角点都被 2~3 个面共享，
         * 若按位置合并顶点，则「每顶点的外扩方向」无法表达——面法线互相冲突，只能归零，
         * 于是最小屏幕宽度与真描边的横向外扩恒等失效（实测 line(8) 的 176 个顶点方向全零）。
         * 分裂后每顶点只属一个面，方向即为该面法线。</p>
         */
        final int face;

        /** 位置键构造（角点模板用）：face 取 {@link #POSITION_KEY_FACE}，真正绑面在 appendFace。 */
        private MeshVertexKey(long x, int offsetX, long y, int offsetY, long z, int offsetZ) {
            this(x, offsetX, y, offsetY, z, offsetZ, POSITION_KEY_FACE);
        }

        private MeshVertexKey(long x, int offsetX, long y, int offsetY, long z, int offsetZ, int face) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.offsetX = offsetX;
            this.offsetY = offsetY;
            this.offsetZ = offsetZ;
            this.face = face;
        }

        /** @return 同一位置、指定面的键（顶点身份） */
        MeshVertexKey tiedToFace(int nextFace) {
            return new MeshVertexKey(x, offsetX, y, offsetY, z, offsetZ, nextFace);
        }

        /** @return 同一位置的「仅按位置」键（appearOrder / semanticClass 合并用） */
        MeshVertexKey byPosition() {
            return new MeshVertexKey(x, offsetX, y, offsetY, z, offsetZ, POSITION_KEY_FACE);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof MeshVertexKey)) {
                return false;
            }
            MeshVertexKey that = (MeshVertexKey) other;
            return x == that.x && y == that.y && z == that.z
                && offsetX == that.offsetX && offsetY == that.offsetY && offsetZ == that.offsetZ
                && face == that.face;
        }

        @Override
        public int hashCode() {
            int result = longHash(x);
            result = 31 * result + longHash(y);
            result = 31 * result + longHash(z);
            result = 31 * result + offsetX;
            result = 31 * result + offsetY;
            result = 31 * result + offsetZ;
            result = 31 * result + face;
            return result;
        }
    }
    private static int longHash(long value) {
        return (int) (value ^ (value >>> 32));
    }

    static final class BlockPos {

        final int x;
        final int y;
        final int z;

        BlockPos(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        BlockPos offset(int offsetX, int offsetY, int offsetZ) {
            long nextX = (long) x + offsetX;
            long nextY = (long) y + offsetY;
            long nextZ = (long) z + offsetZ;
            if (nextX < Integer.MIN_VALUE || nextX > Integer.MAX_VALUE
                    || nextY < Integer.MIN_VALUE || nextY > Integer.MAX_VALUE
                    || nextZ < Integer.MIN_VALUE || nextZ > Integer.MAX_VALUE) {
                return null;
            }
            return new BlockPos((int) nextX, (int) nextY, (int) nextZ);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof BlockPos)) {
                return false;
            }
            BlockPos that = (BlockPos) other;
            return x == that.x && y == that.y && z == that.z;
        }

        @Override
        public int hashCode() {
            int result = x;
            result = 31 * result + y;
            result = 31 * result + z;
            return result;
        }
    }

    private static final class DirectionConfig {

        private final String direction;
        private final int offsetX;
        private final int offsetY;
        private final int offsetZ;

        private DirectionConfig(String direction, int offsetX, int offsetY, int offsetZ) {
            this.direction = direction;
            this.offsetX = offsetX;
            this.offsetY = offsetY;
            this.offsetZ = offsetZ;
        }
    }

    static final class LineSegment {

        private final int start;
        private final int end;

        private LineSegment(int first, int second) {
            this.start = Math.min(first, second);
            this.end = Math.max(first, second);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof LineSegment)) {
                return false;
            }
            LineSegment that = (LineSegment) other;
            return start == that.start && end == that.end;
        }

        @Override
        public int hashCode() {
            return 31 * start + end;
        }
    }

    private static final class FloatArrayBuilder {

        private float[] values = new float[256];
        private int size;

        private void add(float value) {
            ensureCapacity(size + 1);
            values[size++] = value;
        }

        private float get(int index) {
            return values[index];
        }

        private void set(int index, float value) {
            values[index] = value;
        }

        private int size() {
            return size;
        }

        private float[] backingArray() {
            return values;
        }

        private float[] exactArray() {
            if (size == values.length) {
                return values;
            }
            float[] exact = new float[size];
            System.arraycopy(values, 0, exact, 0, size);
            return exact;
        }

        private void ensureCapacity(int required) {
            if (required <= values.length) {
                return;
            }
            int capacity = growCapacity(values.length, required);
            float[] grown = new float[capacity];
            System.arraycopy(values, 0, grown, 0, size);
            values = grown;
        }
    }

    private static final class IntArrayBuilder {

        private int[] values = new int[256];
        private int size;

        private void add(int value) {
            ensureCapacity(size + 1);
            values[size++] = value;
        }

        private int get(int index) {
            return values[index];
        }

        private int size() {
            return size;
        }

        private int[] backingArray() {
            return values;
        }

        /** @return 长度恰为 size 的数组（代级类序列按值传递用） */
        private int[] exactArray() {
            if (size == values.length) {
                return values;
            }
            int[] exact = new int[size];
            System.arraycopy(values, 0, exact, 0, size);
            return exact;
        }

        private void reset() {
            size = 0;
        }

        private void ensureCapacity(int required) {
            if (required <= values.length) {
                return;
            }
            int capacity = growCapacity(values.length, required);
            int[] grown = new int[capacity];
            System.arraycopy(values, 0, grown, 0, size);
            values = grown;
        }
    }

    /** 语义顶点流构建器；{@link #exactArray()} 保证长度 == size。 */
    private static final class ByteArrayBuilder {

        private byte[] values = new byte[256];
        private int size;

        private void add(byte value) {
            ensureCapacity(size + 1);
            values[size++] = value;
        }

        private byte get(int index) {
            return values[index];
        }

        private void set(int index, byte value) {
            values[index] = value;
        }

        private byte[] exactArray() {
            if (size == values.length) {
                return values;
            }
            byte[] exact = new byte[size];
            System.arraycopy(values, 0, exact, 0, size);
            return exact;
        }

        private void ensureCapacity(int required) {
            if (required <= values.length) {
                return;
            }
            int capacity = growCapacity(values.length, required);
            byte[] grown = new byte[capacity];
            System.arraycopy(values, 0, grown, 0, size);
            values = grown;
        }
    }

    /** @return 累计按 255 兜底的目标准数（debug 计数器；null 载体不计入） */
    public static long getSemanticClassFallbackTotal() {
        return SEMANTIC_CLASS_FALLBACKS.get();
    }

    static int normalizeStreamingSemanticClass(int semanticClass) {
        int normalized = ChainPreviewSemanticClass.normalize(semanticClass);
        if (normalized != semanticClass) {
            SEMANTIC_CLASS_FALLBACKS.incrementAndGet();
        }
        return normalized;
    }

    /** 主线程置位、构建线程消费的无锁请求位（volatile 布尔，不做同步块）。 */
    static final class LodResetSignal {

        private volatile boolean requested;

        private void request() {
            requested = true;
        }

        /** @return 本次是否消费到未处理的请求；消费即复位，重复置位幂等 */
        boolean consume() {
            if (!requested) {
                return false;
            }
            requested = false;
            return true;
        }
    }

    private static int growCapacity(int current, int required) {
        int capacity = Math.max(16, current);
        while (capacity < required) {
            if (capacity > Integer.MAX_VALUE / 2) {
                return required;
            }
            capacity *= 2;
        }
        return capacity;
    }
}
