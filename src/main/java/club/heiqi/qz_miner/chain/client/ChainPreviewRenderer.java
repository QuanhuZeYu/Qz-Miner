package club.heiqi.qz_miner.chain.client;

import club.heiqi.qz_miner.ClientProxy;
import club.heiqi.qz_miner.Config;
import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewAnimationClock;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewBackendReadiness;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewBackendSelector;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewDepthPass;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewDrawPlan;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewFadeController;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewGlFences;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewLegacyBackend;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewOverlayPath;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewScene;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewRenderBackend;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewScaleCounters;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewShaderBackend;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewVanillaHighlight;
import club.heiqi.qz_miner.chain.client.render.WorldOverlayBackend;
import club.heiqi.qz_miner.chain.planner.ChainTarget;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.client.event.TextureStitchEvent;
import net.minecraftforge.common.MinecraftForge;

import org.lwjgl.opengl.GL11;

/**
 * 渲染线程按预算准备场景 back 页，在任何绘制 pass 前统一提交页表与 metadata。
 * WorldOverlayBackend 统一提供能力与 GL 围栏，所有页共享一个后端和 program。
 * 未准备齐继续绘制旧 front，提交后确认 cache 推进下一前缀；flow/wave 保留场景短淡出。
 * GPU 创建和释放留在客户端渲染线程，配置及资源变化请求保留事实重播。
 */
@SideOnly(Side.CLIENT)
public class ChainPreviewRenderer {

    private static final String DEPTH_MODE_OCCLUDE = "occlude";
    private static final String DEPTH_MODE_OUTLINE = "outline";
    private static final String DEPTH_MODE_OPAQUE = "depthOpaque";

    private final ChainPreviewRenderCache renderCache;
    private final ChainPreviewScaleCounters scaleCounters = new ChainPreviewScaleCounters();
    private final WorldOverlayBackend overlay;

    private ChainPreviewRenderBackend backend;
    private String lastConfiguredBackendId;
    private boolean shaderAttemptFailed;
    private boolean shaderFallbackReported;
    /** 后端首次就绪时记录一次实际使用路径。 */
    private boolean backendInUseReported;
    private String backendCreationFailure = "";
    /**
     * 后端诊断快照（渲染线程写、客户端 tick 线程只读）。
     *
     * <p>用 volatile String 引用发布：写入只在状态真正变化时发生（后端首次就绪 / 回退 / 路径不可用），
     * 读取方每 tick 直接取引用，稳态零分配、零锁。HUD 通过这组标量读取后端诊断，
     * 后端对象由渲染线程持有。</p>
     */
    private volatile String activeBackendIdSnapshot = "";
    private volatile String backendFallbackReasonSnapshot = "";
    private String lastUnavailableReason = "";
    private ChainPreviewVisualSettings lastVisualSettings;
    private ChainPreviewDrawPlan.Visuals visuals = ChainPreviewDrawPlan.Visuals.BASELINE;
    private final ChainPreviewAnimationClock animationClock = new ChainPreviewAnimationClock();
    private final ChainPreviewFadeController fadeController = new ChainPreviewFadeController();
    private String animationModeId = "";
    private int animationDurationMs;
    /**
     * OUTLINE 档描边壳外扩宽度（物理像素；0 = 关闭描边）。
     *
     * <p>与 {@link #visuals} 同源于 读取面单通道（真源：ChainPreviewVisualSettings）快照（{@code getVisualSettings()} 引用未变时不重复取值），
     * 只在 {@link #drawPreview} 派生壳段计划时消费；XRAY / OCCLUDE 档不读本字段。</p>
     */
    private float outlineWidthPx;

    private final ChainPreviewScene scene = new ChainPreviewScene();
    private boolean previewRenderDisabled;
    private boolean lifecycleSuspended;

    public ChainPreviewRenderer(ChainPreviewState previewState) {
        this(ChainPreviewRenderCache.createProduction(previewState));
    }

    ChainPreviewRenderer(ChainPreviewRenderCache renderCache) {
        if (renderCache == null) {
            throw new IllegalArgumentException("renderCache");
        }
        this.renderCache = renderCache;
        this.overlay = new WorldOverlayBackend(scaleCounters);
    }

    /**
     * 注册客户端世界渲染事件。
     */
    public void register() {
        renderCache.observeState();
        MinecraftForge.EVENT_BUS.register(this);
    }

    /**
     * 在客户端生命周期结束时释放预览后端与 CPU 缓存。
     */
    public void disposeForLifecycle() {
        renderCache.resetForLifecycle();
        disposeBackend();
        overlay.resetForLifecycle();
        lastConfiguredBackendId = null;
        shaderAttemptFailed = false;
        shaderFallbackReported = false;
        backendInUseReported = false;
        backendCreationFailure = "";
        lastUnavailableReason = "";
        activeBackendIdSnapshot = "";
        backendFallbackReasonSnapshot = "";
        lastVisualSettings = null;
        visuals = ChainPreviewDrawPlan.Visuals.BASELINE;
        animationModeId = "";
        animationDurationMs = 0;
        outlineWidthPx = 0.0F;
        animationClock.reset();
        fadeController.reset();
        scaleCounters.reset();
        scene.resetAfterBackendDispose();
    }

    /**
     * 开关开启、预览激活且瞄准位置等于预览代 origin 时抑制原版选择框。
     * 比较使用 controller 的播种坐标，draw plan 的代内稳定几何锚点另作渲染换基。
     */
    public boolean shouldSuppressVanillaHighlight(int aimedX, int aimedY, int aimedZ) {
        ChainPreviewVisualSettings settings = renderCache.getVisualSettings();
        boolean suppress = settings != null && settings.isSuppressVanillaHighlight();
        boolean active = suppress && renderCache.isPreviewActive();
        boolean match = false;
        if (active) {
            ChainPreviewController controller = ClientProxy.chainPreviewController;
            ChainTarget origin = controller == null ? null : controller.getPreviewState().getOrigin();
            if (origin != null) {
                match = ChainPreviewVanillaHighlight.matchesOrigin(
                    true, origin.getX(), origin.getY(), origin.getZ(), aimedX, aimedY, aimedZ);
            }
        }
        return ChainPreviewVanillaHighlight.shouldSuppress(suppress, active, match);
    }

    /** 世界末阶段先提交一致场景，再按 pass 遍历所有 front 页。 */
    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft == null || minecraft.theWorld == null || minecraft.thePlayer == null
                || ClientProxy.chainPreviewController == null || MyMod.chainStateService == null) {
            if (!lifecycleSuspended) {
                disposeForLifecycle();
                lifecycleSuspended = true;
            }
            return;
        }
        lifecycleSuspended = false;
        if (!Config.clientEnablePreviewRender) {
            if (!previewRenderDisabled) {
                disposeBackend();
                animationClock.reset();
                fadeController.reset();
                previewRenderDisabled = true;
            }
            return;
        }
        if (previewRenderDisabled) {
            previewRenderDisabled = false;
            renderCache.requestSceneReplay();
        }

        handleOverlayResourceReload();
        long nowNanos = System.nanoTime();
        renderCache.refreshForCamera(
            RenderManager.renderPosX, RenderManager.renderPosY, RenderManager.renderPosZ, nowNanos);
        refreshVisualSettings();
        boolean previewActive = renderCache.isPreviewActive();
        if (previewActive && fadeController.isRetiring()) {
            clearScene();
            renderCache.requestSceneReplay();
        }
        if (previewActive) {
            renderPreviewFrame(nowNanos);
        } else {
            renderRetiringFrame(nowNanos);
        }
    }

    /** 帧内先准备/提交 back 页，再绘制；只在提交点向 cache 发确认。 */
    private void renderPreviewFrame(long nowNanos) {
        ChainPreviewRenderBackend active = selectBackend();
        if (active == null) {
            return;
        }
        try (ChainPreviewGlFences.Frame frame = overlay.beginFrame()) {
            active = ensureReadyBackend(active);
            if (active == null) {
                return;
            }
            long epoch = renderCache.getLifecycleEpoch();
            int generation = renderCache.getGeneration();
            ChainPreviewSceneUpdate front = scene.getMetadata();
            if (front != null && front.getLifecycleEpoch() != epoch) {
                clearScene();
            }
            if (scene.hasPending() && (scene.getPendingEpoch() != epoch
                    || scene.getPendingGeneration() != generation)) {
                scene.cancelPending();
            }
            if (scene.canAcceptUpdate()) {
                ChainPreviewSceneUpdate update = renderCache.pollSceneUpdate();
                if (update != null) {
                    if (update.getLifecycleEpoch() != epoch || update.getGeneration() != generation
                            || !scene.accept(update)) {
                        // 拒绝的交付仍占用 CPU 背压，必须显式取消并重播。
                        clearScene();
                        renderCache.requestSceneReplay();
                    }
                }
            }
            ChainPreviewSceneUpdate committed = scene.advance(active, scaleCounters,
                () -> renderCache.getLifecycleEpoch() == epoch && renderCache.getGeneration() == generation
                    && renderCache.isPreviewActive());
            if (renderCache.getLifecycleEpoch() != epoch) {
                clearScene();
                return;
            }
            if (committed != null) {
                renderCache.publishCapacityInto(scaleCounters);
                scaleCounters.recordCulled(committed.getCulledTargetCount());
                renderCache.acknowledgeScene(committed.getLifecycleEpoch(), committed.getGeneration(),
                    committed.getSceneRevision());
            }
            if (!scene.isEmpty()) {
                float fadeAlpha = fadeController.advance(
                    true, sceneGeneration(), fadeEnabled(), animationDurationMs, nowNanos);
                drawPreview(active, fadeAlpha, nowNanos);
            }
        }
    }

    /** 结束时取消未提交事务，只保留最后一个完整 front 播放淡出。 */
    private void renderRetiringFrame(long nowNanos) {
        scene.cancelPending();
        if (backend == null) {
            scene.resetAfterBackendDispose();
            return;
        }
        if (scene.isEmpty() || !fadeEnabled()) {
            clearScene();
        }
        float fadeAlpha = fadeController.advance(
            false, sceneGeneration(), fadeEnabled(), animationDurationMs, nowNanos);
        if (fadeController.isIdle()) {
            clearScene();
        }
        try (ChainPreviewGlFences.Frame frame = overlay.beginFrame()) {
            // 没有可见页也继续有预算地回收，空闲时不保留整代 GPU 资源。
            scene.advance(backend, scaleCounters);
            if (!scene.isEmpty()) {
                drawPreview(backend, fadeAlpha, nowNanos);
            }
        }
    }

    private int sceneGeneration() {
        ChainPreviewSceneUpdate metadata = scene.getMetadata();
        return metadata == null ? -1 : metadata.getGeneration();
    }

    /**
     * 后端选择（纯函数决策 + 惰性创建；能力探测每 lifecycle 一次，缓存与线程契约见
     * {@link WorldOverlayBackend}）。无 VAO / 无 GL20 / 探测失败时 legacy 不再被假定可用：
     * 决策直接给出不可用，本帧已释放后端并返回 null（调用方清空绘制）。
     */
    private ChainPreviewRenderBackend selectBackend() {
        String configured = configuredBackendId();
        if (lastConfiguredBackendId != null && !lastConfiguredBackendId.equals(configured)) {
            shaderAttemptFailed = false;
            shaderFallbackReported = false;
            backendCreationFailure = "";
            disposeBackend();
            animationClock.reset();
            fadeController.reset();
            renderCache.requestSceneReplay();
        }
        lastConfiguredBackendId = configured;

        ChainPreviewOverlayPath.Decision decision = overlay.planPath(configured, shaderAttemptFailed);
        if (!decision.isUsable()) {
            reportPathUnavailable(decision);
            disposeBackend();
            animationClock.reset();
            fadeController.reset();
            return null;
        }
        lastUnavailableReason = "";

        String selected = decision.getBackendId();
        if (backend != null && selected.equals(backend.id())) {
            return backend;
        }
        if (backend != null) {
            disposeBackend();
            animationClock.reset();
            fadeController.reset();
            renderCache.requestSceneReplay();
        }
        ChainPreviewRenderBackend created = createBackend(selected);
        if (created == null) {
            reportShaderFallback(selected, configured, "create-failed");
            shaderAttemptFailed = true;
            ChainPreviewOverlayPath.Decision legacy =
                overlay.planPath(ChainPreviewBackendSelector.LEGACY, shaderAttemptFailed);
            if (!legacy.isUsable()) {
                // shader 创建失败且 legacy 能力不足：显式降级，不创建必然失败的后端
                reportPathUnavailable(legacy);
                return null;
            }
            created = createBackend(legacy.getBackendId());
        }
        backend = created;
        return backend;
    }

    /**
     * 后端工厂：legacy 直连创建；shader 走同包静态入口
     * {@link ChainPreviewShaderBackend#create()}，任何加载 / 构造 / 静态初始化异常都在此
     * 收敛为 null，由调用方当帧回退 legacy 并做一次性诊断（不每帧重试）。
     */
    private ChainPreviewRenderBackend createBackend(String id) {
        if (ChainPreviewBackendSelector.LEGACY.equals(id)) {
            // legacy 纹理乘子与 dispose 围栏共用统一 GL 访问端口。
            return new ChainPreviewLegacyBackend(overlay.glAccess());
        }
        try {
            return ChainPreviewShaderBackend.create(overlay.glAccess());
        } catch (Throwable failure) {
            backendCreationFailure = failure.getClass().getSimpleName()
                + ": " + String.valueOf(failure.getMessage());
            return null;
        }
    }

    /**
     * 帧内惰性初始化；shader 初始化失败当帧起回退 legacy，不每帧重试。
     *
     * <p>T48c-B：回退动作由纯函数 {@link ChainPreviewBackendReadiness#onNotReady} 决定；
     * legacy 未就绪保持既有行为，shader 未就绪且 legacy 可用 ⇒ 一次性永久回退，
     * 两者都不可用 ⇒ 显式降级不绘制。</p>
     */
    private ChainPreviewRenderBackend ensureReadyBackend(ChainPreviewRenderBackend active) {
        if (active.ensureReady()) {
            renderCache.setCpuColorsRequired(active.usesCpuColors());
            reportBackendInUse(active);
            return active;
        }
        ChainPreviewOverlayPath.Decision legacy =
            overlay.planPath(ChainPreviewBackendSelector.LEGACY, true);
        ChainPreviewBackendReadiness.Action action =
            ChainPreviewBackendReadiness.onNotReady(active.id(), legacy.isUsable());
        if (action == ChainPreviewBackendReadiness.Action.KEEP_ACTIVE) {
            return null;
        }
        if (action == ChainPreviewBackendReadiness.Action.NO_USABLE_PATH) {
            reportPathUnavailable(legacy);
            shaderAttemptFailed = true;
            disposeBackend();
            renderCache.requestSceneReplay();
            return null;
        }
        reportShaderFallback(active.id(), lastConfiguredBackendId, "ensureReady-failed");
        shaderAttemptFailed = true;
        disposeBackend();
        animationClock.reset();
        fadeController.reset();
        renderCache.requestSceneReplay();
        ChainPreviewRenderBackend fallback = createBackend(legacy.getBackendId());
        backend = fallback;
        if (fallback != null && fallback.ensureReady()) {
            renderCache.setCpuColorsRequired(fallback.usesCpuColors());
            reportBackendInUse(fallback);
            return fallback;
        }
        return null;
    }

    /** 后端首次就绪使用的一次性 INFO 日志（真机可一眼判断实际后端）。 */
    private void reportBackendInUse(ChainPreviewRenderBackend active) {
        if (backendInUseReported) {
            return;
        }
        backendInUseReported = true;
        activeBackendIdSnapshot = active.id() == null ? "" : active.id();
        try {
            MyMod.LOG.info("[ChainPreview] backend in use: id={}, configured={}, caps=[{}]",
                active.id(), lastConfiguredBackendId, overlay.describeCapabilities());
        } catch (Throwable ignored) {
            // 诊断日志失败按独立子项结束，渲染继续。
        }
    }

    /** @return 当前生效后端 id（空串 = 尚未判定）；跨线程只读快照，供 HUD 诊断行采样 */
    public String describeActiveBackendId() {
        return activeBackendIdSnapshot;
    }

    /** @return 一次性回退原因（空串 = 未发生回退）；跨线程只读快照，供 HUD 诊断行采样 */
    public String describeBackendFallbackReason() {
        return backendFallbackReasonSnapshot;
    }

    /** 页原点固定，视觉完成度和出现跨度由整代共享，不按页另起动画。 */
    private ChainPreviewDrawPlan buildDrawPlan(
            ChainPreviewScene.Page page, ChainPreviewDrawPlan.Visuals frameVisuals) {
        ChainPreviewMesh mesh = page.getMesh();
        ChainPreviewSceneUpdate metadata = scene.getMetadata();
        return ChainPreviewDrawPlan.derive(
            mesh, 0, mesh.getIndexCount(), null, frameVisuals, ChainPreviewDrawPlan.SEMANTIC_MASK_ALL,
            mesh.getOriginX(), mesh.getOriginY(), mesh.getOriginZ(),
            scaleCounters.getRebuilds(), scaleCounters.getUploads())
            .withAppearSpan(metadata == null ? -1.0F : metadata.getMaxAppearOrder());
    }

    /** 视觉参数 / 动画档位快照刷新：settings 引用未变时零分配复用。 */
    private void refreshVisualSettings() {
        ChainPreviewVisualSettings settings = renderCache.getVisualSettings();
        if (settings == lastVisualSettings) {
            return;
        }
        lastVisualSettings = settings;
        if (settings == null) {
            visuals = ChainPreviewDrawPlan.Visuals.BASELINE;
            animationModeId = "";
            animationDurationMs = 0;
            outlineWidthPx = 0.0F;
            return;
        }
        visuals = visualsFromSettings(settings);
        animationModeId = settings.getAnimationId();
        animationDurationMs = settings.getAnimationDurationMs();
        outlineWidthPx = settings.getOutlineWidthPx();
    }

    /** @return 是否启用淡入 / 淡出（animation ∈ {flow, wave} 且 duration &gt; 0） */
    private boolean fadeEnabled() {
        return ChainPreviewFadeController.isFadeEnabled(animationModeId, animationDurationMs);
    }

    /**
     * 视觉参数 + 动画完成度 + 全局淡入淡出乘子；三者未变化时对应 with* 方法返回自身（零分配）。
     */
    private ChainPreviewDrawPlan.Visuals currentVisuals(float fadeAlpha, long nowNanos) {
        float animationU = animationClock.advance(
            sceneGeneration(),
            animationModeId,
            animationDurationMs,
            nowNanos);
        return visuals.withAnimationU(animationU).withFadeAlpha(fadeAlpha);
    }

    private static ChainPreviewDrawPlan.Visuals visualsFromSettings(ChainPreviewVisualSettings settings) {
        return new ChainPreviewDrawPlan.Visuals(
            settings.getBarThickness(),
            settings.getMinScreenWidthPx(),
            ChainPreviewDrawPlan.ANIMATION_COMPLETE,
            settings.getAlphaFadeStartRadius(),
            settings.getAlphaFadeEndRadius(),
            settings.getAlphaStartValue(),
            settings.getAlphaEndValue(),
            mapDepthChannel(settings.getDepthModeId()),
            1.0F,
            ChainPreviewDrawPlan.Visuals.Colors.fromConfig(
                settings.getColorSourceId(),
                settings.getColorChain(),
                settings.getColorArea(),
                settings.getColorInteract(),
                settings.getColorSecondary(),
                settings.getColorRemote(),
                settings.getColorTruncated()),
            ChainPreviewDrawPlan.Visuals.Lod.fromConfig(
                settings.getLodId(),
                settings.getLodMinAlpha()),
            false,
            0.0F,
            settings.isFaceShadingEnabled(),
            settings.getOrderMinBrightness(),
            settings.getInteriorDim());
    }

    private static ChainPreviewDrawPlan.DepthChannel mapDepthChannel(String depthModeId) {
        if (DEPTH_MODE_OCCLUDE.equals(depthModeId)) {
            return ChainPreviewDrawPlan.DepthChannel.OCCLUDE;
        }
        if (DEPTH_MODE_OUTLINE.equals(depthModeId)) {
            return ChainPreviewDrawPlan.DepthChannel.OUTLINE;
        }
        if (DEPTH_MODE_OPAQUE.equals(depthModeId)) {
            return ChainPreviewDrawPlan.DepthChannel.DEPTH_OPAQUE;
        }
        return ChainPreviewDrawPlan.DepthChannel.XRAY;
    }

    /** 从已发布的 ChainPreviewVisualSettings 读取本帧后端档位。 */
    private String configuredBackendId() {
        ChainPreviewVisualSettings settings = renderCache.getVisualSettings();
        return settings == null ? ChainPreviewBackendSelector.AUTO : settings.getRenderBackendId();
    }

    /** pass 在外、页在内；整个 pass 集合只消费提交后的同一个 front。 */
    private void drawPreview(ChainPreviewRenderBackend active, float fadeAlpha, long nowNanos) {
        ChainPreviewDrawPlan.Visuals frameVisuals = currentVisuals(fadeAlpha, nowNanos);
        active.beginFrame();
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glFrontFace(GL11.GL_CCW);
        GL11.glCullFace(GL11.GL_BACK);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glShadeModel(GL11.GL_SMOOTH);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        ChainPreviewDepthPass.Pass pass = ChainPreviewDepthPass.resolvePass(
            frameVisuals.getDepthChannel(), outlineWidthPx);
        int stageCount = ChainPreviewDepthPass.stageCount(pass);
        for (int stageIndex = 0; stageIndex < stageCount; stageIndex++) {
            ChainPreviewDepthPass.Stage stage = ChainPreviewDepthPass.stage(pass, stageIndex);
            applyDepthStage(stage);
            boolean shell = ChainPreviewDepthPass.isOutlineShellStage(pass, stageIndex);
            for (ChainPreviewScene.Page page : scene.pages()) {
                ChainPreviewDrawPlan plan = buildDrawPlan(page, frameVisuals)
                    .withOutlinePass(shell, shell ? outlineWidthPx : 0.0F)
                    .withDistanceFade(stage.isDistanceFadeEnabled());
                GL11.glPushMatrix();
                try {
                    GL11.glTranslated(
                        (double) plan.getOriginX() - RenderManager.renderPosX,
                        (double) plan.getOriginY() - RenderManager.renderPosY,
                        (double) plan.getOriginZ() - RenderManager.renderPosZ);
                    active.drawPage(page.getResource(), plan);
                } finally {
                    GL11.glPopMatrix();
                }
            }
        }
    }

    /** 按 pass 配方施加深度状态，复用同一拓扑；XRAY 关闭深测并保持深度写入关闭。 */
    private static void applyDepthStage(ChainPreviewDepthPass.Stage stage) {
        if (stage.isDepthTestEnabled()) {
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthFunc(stage.getDepthFunc());
        } else {
            GL11.glDisable(GL11.GL_DEPTH_TEST);
        }
        GL11.glDepthMask(stage.isDepthMaskEnabled());
    }

    /** 清 front 与未提交事务，页资源在后续帧按预算回收。 */
    private void clearScene() {
        animationClock.reset();
        fadeController.reset();
        scene.clear();
    }

    private void disposeBackend() {
        if (backend != null) {
            overlay.dispose(backend);
            backend = null;
        }
        scene.resetAfterBackendDispose();
        backendInUseReported = false;
    }

    /** 帧内消费重载信号并作废后端、上传状态与失败记忆，下一次后端选择时惰性重建。 */
    private void handleOverlayResourceReload() {
        if (!overlay.consumeResourceReload()) {
            return;
        }
        disposeBackend();
        animationClock.reset();
        fadeController.reset();
        renderCache.requestSceneReplay();
        lastConfiguredBackendId = null;
        shaderAttemptFailed = false;
        shaderFallbackReported = false;
        backendInUseReported = false;
        backendCreationFailure = "";
        lastUnavailableReason = "";
        MyMod.LOG.debug("[ChainPreview] overlay cache invalidated ({}), rebuild deferred to next frame",
            overlay.getLastResourceReason());
    }

    /**
     * 纹理图集重载时置位资源失效信号，由后续渲染帧重建 GL 资源。
     *
     * @param event 纹理缝合事件
     */
    @SubscribeEvent
    public void onTextureStitch(TextureStitchEvent.Post event) {
        overlay.markResourcesDirty("textureStitch");
    }

    /** 显式降级诊断：原因变化时一次性告警（无 VAO / 无 GL20 / 能力探测失败 / 无可用路径）。 */
    private void reportPathUnavailable(ChainPreviewOverlayPath.Decision decision) {
        String reason = decision == null ? "unknown" : decision.getReason();
        if (reason.equals(lastUnavailableReason)) {
            return;
        }
        lastUnavailableReason = reason;
        backendFallbackReasonSnapshot = reason;
        MyMod.LOG.warn("[ChainPreview] preview overlay unavailable: " + reason + "; " + overlay.describe());
    }

    /**
     * 按原因去重记录后端回退 WARN，供实机日志定位。
     *
     * @param selectedId 尝试使用但不可用的后端 id
     * @param configured 当前配置档位
     * @param reason     回退原因（create-failed / ensureReady-failed）
     */
    private void reportShaderFallback(String selectedId, String configured, String reason) {
        if (shaderFallbackReported) {
            return;
        }
        shaderFallbackReported = true;
        // 回退后允许下一帧再报一次「backend in use: legacy」
        backendInUseReported = false;
        // 诊断快照：回退目标恒为 legacy；原因取本次回退分类（HUD 诊断行读它）。
        activeBackendIdSnapshot = ChainPreviewBackendSelector.LEGACY;
        backendFallbackReasonSnapshot = reason == null ? "" : reason;
        MyMod.LOG.warn("[ChainPreview] shader backend unavailable, fallback to legacy"
            + " (configured=" + configured
            + ", selected=" + selectedId
            + ", reason=" + reason
            + (backendCreationFailure.isEmpty() ? "" : ", creationFailure=" + backendCreationFailure)
            + ", caps=" + overlay.describeCapabilities() + ")");
    }
}
