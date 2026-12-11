package club.heiqi.qz_miner.chain.client;

import club.heiqi.qz_miner.Config;
import club.heiqi.qz_miner.config.QzMinerConfigSchema;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewDrawPlan;
import club.heiqi.uilib.ui.config.ConfigDocument;
import club.heiqi.qz_miner.config.PreviewAnimationMode;
import club.heiqi.qz_miner.config.PreviewAnimationPhase;
import club.heiqi.qz_miner.config.PreviewColorSource;
import club.heiqi.qz_miner.config.PreviewDepthMode;
import club.heiqi.qz_miner.config.PreviewFadeMode;
import club.heiqi.qz_miner.config.PreviewLodMode;
import club.heiqi.qz_miner.config.PreviewRenderBackend;

/**
 * 视觉配置的不可变聚合快照；fromConfig 统一读取配置，构建线程与 renderer 消费本对象。
 * 稳定文本 id 隔离配置枚举，数值在构造时收窄；值比较供预览失效判定使用。
 */
public final class ChainPreviewVisualSettings {

    /** 条柱粗细范围（配置键位与默认值（真源：QzMinerConfigDefaults））。 */
    private static final float BAR_THICKNESS_MIN = 0.005F;
    private static final float BAR_THICKNESS_MAX = 0.2F;
    /** 默认条柱粗细（= 历史硬编码 0.045）。 */
    private static final float BAR_THICKNESS_DEFAULT = 0.045F;
    /** 最小屏幕宽度兜底（基线档：关闭）。 */
    private static final float MIN_SCREEN_WIDTH_FALLBACK = 0.0F;
    /** 描边壳外扩宽度兜底（基线档：关闭）。 */
    private static final float OUTLINE_WIDTH_FALLBACK = 0.0F;
    /** 配置不可用时取恒等亮度，保留原颜色强度。 */
    private static final float ORDER_MIN_BRIGHTNESS_FALLBACK = 1.0F;
    /** 配置不可用时取恒等内部亮度，保留原颜色强度。 */
    private static final float INTERIOR_DIM_FALLBACK = 1.0F;

    private final float barThickness;
    private final float minScreenWidthPx;
    private final float outlineWidthPx;
    private final String depthModeId;
    private final String animationId;
    private final String animationPhaseId;
    private final String fadeModeId;
    private final String colorSourceId;
    private final String renderBackendId;
    private final int colorChain;
    private final int colorArea;
    private final int colorInteract;
    private final int colorSecondary;
    private final int colorRemote;
    private final int colorTruncated;
    private final int animationDurationMs;
    private final float fadeRefreshDistance;
    private final int fadeFallbackMs;
    private final float alphaFadeStartRadius;
    private final float alphaFadeEndRadius;
    private final float alphaStartValue;
    private final float alphaEndValue;
    private final String lodId;
    private final float lodMinAlpha;
    private final boolean truncationSignal;
    private final int maxTargetsHardCap;
    private final boolean suppressVanillaHighlight;
    private final boolean faceShading;
    private final float orderMinBrightness;
    private final float interiorDim;

    /** 最近一次发布的快照引用（零分配读取；volatile 读跨线程安全）。 */
    private static volatile ChainPreviewVisualSettings current;

    /**
     * @return 最近一次发布的设置快照（零分配 volatile 读）；未发布时用 {@link #fromConfig()} 初始化一次
     */
    public static ChainPreviewVisualSettings current() {
        ChainPreviewVisualSettings snapshot = current;
        if (snapshot == null) {
            snapshot = fromConfig();
            current = snapshot;
        }
        return snapshot;
    }

    /**
     * 发布新快照（配置提交或既有 1 Hz 采样点调用）。对象不可变，跨线程读取安全。
     *
     * @param settings 新快照，null 忽略
     */
    public static void publish(ChainPreviewVisualSettings settings) {
        if (settings != null) {
            current = settings;
        }
    }

    /**
     * 显式构造。
     *
     * @param barThickness 条柱半厚（格）
     * @param minScreenWidthPx 屏幕最小宽度（像素）
     * @param depthModeId 深度通道稳定 id
     * @param animationId 动画档位稳定 id
     * @param animationPhaseId 动画相位稳定 id
     * @param fadeModeId 淡出刷新档位稳定 id
     * @param colorSourceId 颜色来源稳定 id
     * @param renderBackendId 后端档位稳定 id（auto / shader / legacy）
     * @param colorChain CHAIN 大模式颜色 0xRRGGBB
     * @param colorArea AREA 大模式颜色 0xRRGGBB
     * @param colorInteract INTERACT 大模式颜色 0xRRGGBB
     * @param colorSecondary 扩展子模式颜色 0xRRGGBB
     * @param colorRemote 远端预测颜色 0xRRGGBB
     * @param colorTruncated 截断颜色 0xRRGGBB
     * @param animationDurationMs 动画时长（毫秒）
     * @param fadeRefreshDistance 淡出刷新位移阈值（格）
     * @param fadeFallbackMs 淡出兜底刷新（毫秒）
     * @param alphaFadeStartRadius 距离淡出起点（格）
     * @param alphaFadeEndRadius 距离淡出终点（格）
     * @param alphaStartValue 近处 alpha
     * @param alphaEndValue 远处 alpha
     * @param lodId LOD 档位稳定 id
     * @param lodMinAlpha LOD alpha 剔除阈值
     * @param truncationSignal 是否启用截断可见信号
     * @param maxTargetsHardCap 预览目标上限硬顶
     */
    public ChainPreviewVisualSettings(
            float barThickness,
            float minScreenWidthPx,
            String depthModeId,
            String animationId,
            String animationPhaseId,
            String fadeModeId,
            String colorSourceId,
            String renderBackendId,
            int colorChain,
            int colorArea,
            int colorInteract,
            int colorSecondary,
            int colorRemote,
            int colorTruncated,
            int animationDurationMs,
            float fadeRefreshDistance,
            int fadeFallbackMs,
            float alphaFadeStartRadius,
            float alphaFadeEndRadius,
            float alphaStartValue,
            float alphaEndValue,
            String lodId,
            float lodMinAlpha,
            boolean truncationSignal,
            int maxTargetsHardCap) {
        this(
            barThickness, minScreenWidthPx, depthModeId, animationId, animationPhaseId, fadeModeId,
            colorSourceId, renderBackendId, colorChain, colorArea, colorInteract, colorSecondary,
            colorRemote, colorTruncated,
            animationDurationMs, fadeRefreshDistance, fadeFallbackMs, alphaFadeStartRadius,
            alphaFadeEndRadius, alphaStartValue, alphaEndValue, lodId, lodMinAlpha, truncationSignal,
            maxTargetsHardCap, false);
    }

    /** 补充原版高亮开关，其余视觉能力使用兼容构造的关闭值。 */
    public ChainPreviewVisualSettings(
            float barThickness,
            float minScreenWidthPx,
            String depthModeId,
            String animationId,
            String animationPhaseId,
            String fadeModeId,
            String colorSourceId,
            String renderBackendId,
            int colorChain,
            int colorArea,
            int colorInteract,
            int colorSecondary,
            int colorRemote,
            int colorTruncated,
            int animationDurationMs,
            float fadeRefreshDistance,
            int fadeFallbackMs,
            float alphaFadeStartRadius,
            float alphaFadeEndRadius,
            float alphaStartValue,
            float alphaEndValue,
            String lodId,
            float lodMinAlpha,
            boolean truncationSignal,
            int maxTargetsHardCap,
            boolean suppressVanillaHighlight) {
        this(
            barThickness, minScreenWidthPx, depthModeId, animationId, animationPhaseId, fadeModeId,
            colorSourceId, renderBackendId, colorChain, colorArea, colorInteract, colorSecondary,
            colorRemote, colorTruncated,
            animationDurationMs, fadeRefreshDistance, fadeFallbackMs, alphaFadeStartRadius,
            alphaFadeEndRadius, alphaStartValue, alphaEndValue, lodId, lodMinAlpha, truncationSignal,
            maxTargetsHardCap, suppressVanillaHighlight, OUTLINE_WIDTH_FALLBACK);
    }

    /** 补充描边宽度，面明暗使用关闭值，其余字段沿兼容构造初始化。 */
    public ChainPreviewVisualSettings(
            float barThickness,
            float minScreenWidthPx,
            String depthModeId,
            String animationId,
            String animationPhaseId,
            String fadeModeId,
            String colorSourceId,
            String renderBackendId,
            int colorChain,
            int colorArea,
            int colorInteract,
            int colorSecondary,
            int colorRemote,
            int colorTruncated,
            int animationDurationMs,
            float fadeRefreshDistance,
            int fadeFallbackMs,
            float alphaFadeStartRadius,
            float alphaFadeEndRadius,
            float alphaStartValue,
            float alphaEndValue,
            String lodId,
            float lodMinAlpha,
            boolean truncationSignal,
            int maxTargetsHardCap,
            boolean suppressVanillaHighlight,
            float outlineWidthPx) {
        this(barThickness, minScreenWidthPx, depthModeId, animationId, animationPhaseId, fadeModeId,
            colorSourceId, renderBackendId, colorChain, colorArea, colorInteract, colorSecondary,
            colorRemote, colorTruncated,
            animationDurationMs, fadeRefreshDistance, fadeFallbackMs, alphaFadeStartRadius,
            alphaFadeEndRadius, alphaStartValue, alphaEndValue, lodId, lodMinAlpha, truncationSignal,
            maxTargetsHardCap, suppressVanillaHighlight, outlineWidthPx, false);
    }

    /** 补充面明暗开关，连锁序亮度使用恒等值。 */
    public ChainPreviewVisualSettings(
            float barThickness,
            float minScreenWidthPx,
            String depthModeId,
            String animationId,
            String animationPhaseId,
            String fadeModeId,
            String colorSourceId,
            String renderBackendId,
            int colorChain,
            int colorArea,
            int colorInteract,
            int colorSecondary,
            int colorRemote,
            int colorTruncated,
            int animationDurationMs,
            float fadeRefreshDistance,
            int fadeFallbackMs,
            float alphaFadeStartRadius,
            float alphaFadeEndRadius,
            float alphaStartValue,
            float alphaEndValue,
            String lodId,
            float lodMinAlpha,
            boolean truncationSignal,
            int maxTargetsHardCap,
            boolean suppressVanillaHighlight,
            float outlineWidthPx,
            boolean faceShadingEnabled) {
        this(barThickness, minScreenWidthPx, depthModeId, animationId, animationPhaseId, fadeModeId,
            colorSourceId, renderBackendId, colorChain, colorArea, colorInteract, colorSecondary,
            colorRemote, colorTruncated,
            animationDurationMs, fadeRefreshDistance, fadeFallbackMs, alphaFadeStartRadius,
            alphaFadeEndRadius, alphaStartValue, alphaEndValue, lodId, lodMinAlpha, truncationSignal,
            maxTargetsHardCap, suppressVanillaHighlight, outlineWidthPx, faceShadingEnabled,
            ORDER_MIN_BRIGHTNESS_FALLBACK, INTERIOR_DIM_FALLBACK);
    }

    /** 补充连锁序亮度，内部结构亮度使用恒等值。 */
    public ChainPreviewVisualSettings(
            float barThickness,
            float minScreenWidthPx,
            String depthModeId,
            String animationId,
            String animationPhaseId,
            String fadeModeId,
            String colorSourceId,
            String renderBackendId,
            int colorChain,
            int colorArea,
            int colorInteract,
            int colorSecondary,
            int colorRemote,
            int colorTruncated,
            int animationDurationMs,
            float fadeRefreshDistance,
            int fadeFallbackMs,
            float alphaFadeStartRadius,
            float alphaFadeEndRadius,
            float alphaStartValue,
            float alphaEndValue,
            String lodId,
            float lodMinAlpha,
            boolean truncationSignal,
            int maxTargetsHardCap,
            boolean suppressVanillaHighlight,
            float outlineWidthPx,
            boolean faceShadingEnabled,
            float orderMinBrightness) {
        this(barThickness, minScreenWidthPx, depthModeId, animationId, animationPhaseId, fadeModeId,
            colorSourceId, renderBackendId, colorChain, colorArea, colorInteract, colorSecondary,
            colorRemote, colorTruncated,
            animationDurationMs, fadeRefreshDistance, fadeFallbackMs, alphaFadeStartRadius,
            alphaFadeEndRadius, alphaStartValue, alphaEndValue, lodId, lodMinAlpha, truncationSignal,
            maxTargetsHardCap, suppressVanillaHighlight, outlineWidthPx, faceShadingEnabled,
            orderMinBrightness, INTERIOR_DIM_FALLBACK);
    }

    /** 完整视觉快照构造；各数值按合法域收窄，非法亮度回退恒等值，rgb 与 alpha 分别计算。 */
    public ChainPreviewVisualSettings(
            float barThickness,
            float minScreenWidthPx,
            String depthModeId,
            String animationId,
            String animationPhaseId,
            String fadeModeId,
            String colorSourceId,
            String renderBackendId,
            int colorChain,
            int colorArea,
            int colorInteract,
            int colorSecondary,
            int colorRemote,
            int colorTruncated,
            int animationDurationMs,
            float fadeRefreshDistance,
            int fadeFallbackMs,
            float alphaFadeStartRadius,
            float alphaFadeEndRadius,
            float alphaStartValue,
            float alphaEndValue,
            String lodId,
            float lodMinAlpha,
            boolean truncationSignal,
            int maxTargetsHardCap,
            boolean suppressVanillaHighlight,
            float outlineWidthPx,
            boolean faceShadingEnabled,
            float orderMinBrightness,
            float interiorDim) {
        this.barThickness = clampFloat(barThickness, BAR_THICKNESS_MIN, BAR_THICKNESS_MAX, BAR_THICKNESS_DEFAULT);
        this.minScreenWidthPx = clampFloat(minScreenWidthPx, 0.0F, 8.0F, MIN_SCREEN_WIDTH_FALLBACK);
        this.depthModeId = nonNull(depthModeId, PreviewDepthMode.defaultValue().id());
        this.animationId = nonNull(animationId, PreviewAnimationMode.defaultValue().id());
        this.animationPhaseId = nonNull(animationPhaseId, PreviewAnimationPhase.defaultValue().id());
        this.fadeModeId = nonNull(fadeModeId, PreviewFadeMode.defaultValue().id());
        this.colorSourceId = nonNull(colorSourceId, PreviewColorSource.defaultValue().id());
        this.renderBackendId = PreviewRenderBackend.fromId(renderBackendId) == null
            ? PreviewRenderBackend.defaultValue().id() : renderBackendId;
        this.colorChain = clampColor(colorChain);
        this.colorArea = clampColor(colorArea);
        this.colorInteract = clampColor(colorInteract);
        this.colorSecondary = clampColor(colorSecondary);
        this.colorRemote = clampColor(colorRemote);
        this.colorTruncated = clampColor(colorTruncated);
        this.animationDurationMs = clampInt(animationDurationMs, 0, 2000, 120);
        this.fadeRefreshDistance = clampFloat(fadeRefreshDistance, 0.0F, 8.0F, 0.5F);
        this.fadeFallbackMs = clampInt(fadeFallbackMs, 50, 5000, 250);
        this.alphaFadeStartRadius = clampFloat(alphaFadeStartRadius, 0.0F, Float.MAX_VALUE, 2.0F);
        this.alphaFadeEndRadius = Math.max(
            this.alphaFadeStartRadius + 0.001F,
            clampFloat(alphaFadeEndRadius, 0.0F, Float.MAX_VALUE, 6.0F));
        this.alphaStartValue = clampAlpha(alphaStartValue, 0.78F);
        this.alphaEndValue = clampAlpha(alphaEndValue, 0.15F);
        this.lodId = nonNull(lodId, PreviewLodMode.defaultValue().id());
        this.lodMinAlpha = clampFloat(lodMinAlpha, 0.0F, 1.0F, 0.05F);
        this.truncationSignal = truncationSignal;
        this.maxTargetsHardCap = clampInt(maxTargetsHardCap, 1, 4096, 4096);
        this.suppressVanillaHighlight = suppressVanillaHighlight;
        this.outlineWidthPx = clampFloat(outlineWidthPx, 0.0F, 8.0F, OUTLINE_WIDTH_FALLBACK);
        this.faceShading = faceShadingEnabled;
        this.orderMinBrightness = clampFloat(orderMinBrightness, 0.0F, 1.0F, ORDER_MIN_BRIGHTNESS_FALLBACK);
        this.interiorDim = clampFloat(interiorDim, 0.0F, 1.0F, INTERIOR_DIM_FALLBACK);
    }

    /**
     * 从顶层 Config 静态字段聚合快照。
     *
     * <p>在生产路径统一读取配置并收窄数值，缺省枚举使用稳定回退档位。</p>
     *
     * @return 不可变视觉参数快照
     */
    public static ChainPreviewVisualSettings fromConfig() {
        return new ChainPreviewVisualSettings(
            clampFloat(Config.clientPreviewBarThickness, BAR_THICKNESS_MIN, BAR_THICKNESS_MAX, BAR_THICKNESS_DEFAULT),
            clampFloat(Config.clientPreviewMinScreenWidthPx, 0.0F, 8.0F, MIN_SCREEN_WIDTH_FALLBACK),
            Config.clientPreviewDepthMode == null
                ? PreviewDepthMode.defaultValue().id() : Config.clientPreviewDepthMode.id(),
            Config.clientPreviewAnimation == null
                ? PreviewAnimationMode.defaultValue().id() : Config.clientPreviewAnimation.id(),
            Config.clientPreviewAnimationPhase == null
                ? PreviewAnimationPhase.defaultValue().id() : Config.clientPreviewAnimationPhase.id(),
            Config.clientPreviewFadeMode == null
                ? PreviewFadeMode.defaultValue().id() : Config.clientPreviewFadeMode.id(),
            Config.clientPreviewColorSource == null
                ? PreviewColorSource.defaultValue().id() : Config.clientPreviewColorSource.id(),
            Config.clientPreviewRenderBackend == null
                ? PreviewRenderBackend.defaultValue().id() : Config.clientPreviewRenderBackend.id(),
            Config.clientPreviewColorChain,
            Config.clientPreviewColorArea,
            Config.clientPreviewColorInteract,
            Config.clientPreviewColorSecondary,
            Config.clientPreviewColorRemote,
            Config.clientPreviewColorTruncated,
            Config.clientPreviewAnimationDurationMs,
            (float) Config.clientPreviewFadeRefreshDistance,
            Config.clientPreviewFadeFallbackMs,
            (float) Config.clientPreviewAlphaFadeStartRadius,
            (float) Config.clientPreviewAlphaFadeEndRadius,
            (float) Config.clientPreviewAlphaStartValue,
            (float) Config.clientPreviewAlphaEndValue,
            Config.clientPreviewLod == null
                ? PreviewLodMode.defaultValue().id() : Config.clientPreviewLod.id(),
            (float) Config.clientPreviewLodMinAlpha,
            Config.clientPreviewTruncationSignal,
            Config.clientPreviewMaxTargetsHardCap,
            Config.clientPreviewSuppressVanillaHighlight,
            clampFloat(Config.clientPreviewOutlineWidthPx, 0.0F, 8.0F, OUTLINE_WIDTH_FALLBACK),
            Config.clientPreviewFaceShading,
            clampFloat(Config.clientPreviewOrderMinBrightness, 0.0F, 1.0F, ORDER_MIN_BRIGHTNESS_FALLBACK),
            clampFloat(Config.clientPreviewInteriorDim, 0.0F, 1.0F, INTERIOR_DIM_FALLBACK));
    }

    /** 从页面已校验文档读取实例参数；不触碰 Config、全局 current 或运行轮次。 */
    public static ChainPreviewVisualSettings fromDocument(ConfigDocument document) {
        return new ChainPreviewVisualSettings(
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_BAR_THICKNESS).floatValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_MIN_SCREEN_WIDTH_PX).floatValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_DEPTH_MODE),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_ANIMATION),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_ANIMATION_PHASE),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_FADE_MODE),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_COLOR_SOURCE),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_RENDER_BACKEND),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_COLOR_CHAIN).intValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_COLOR_AREA).intValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_COLOR_INTERACT).intValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_COLOR_SECONDARY).intValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_COLOR_REMOTE).intValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_COLOR_TRUNCATED).intValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_ANIMATION_DURATION_MS).intValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_FADE_REFRESH_DISTANCE).floatValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_FADE_FALLBACK_MS).intValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_ALPHA_FADE_START_RADIUS).floatValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_ALPHA_FADE_END_RADIUS).floatValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_ALPHA_START_VALUE).floatValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_ALPHA_END_VALUE).floatValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_LOD),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_LOD_MIN_ALPHA).floatValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_TRUNCATION_SIGNAL),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_MAX_TARGETS_HARD_CAP).intValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_SUPPRESS_VANILLA_HIGHLIGHT),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_OUTLINE_WIDTH_PX).floatValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_FACE_SHADING),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_ORDER_MIN_BRIGHTNESS).floatValue(),
            document.get(QzMinerConfigSchema.CLIENT_PREVIEW_INTERIOR_DIM).floatValue());
    }

    /** 给正式宿主内容载荷的封闭纯值；它不是配置持久格式或网络协议。 */
    public java.util.Map<String, Object> values() {
        java.util.Map<String, Object> values = new java.util.LinkedHashMap<String, Object>();
        values.put("barThickness", barThickness);
        values.put("minScreenWidthPx", minScreenWidthPx);
        values.put("depthModeId", depthModeId);
        values.put("animationId", animationId);
        values.put("animationPhaseId", animationPhaseId);
        values.put("fadeModeId", fadeModeId);
        values.put("colorSourceId", colorSourceId);
        values.put("renderBackendId", renderBackendId);
        values.put("colorChain", colorChain);
        values.put("colorArea", colorArea);
        values.put("colorInteract", colorInteract);
        values.put("colorSecondary", colorSecondary);
        values.put("colorRemote", colorRemote);
        values.put("colorTruncated", colorTruncated);
        values.put("animationDurationMs", animationDurationMs);
        values.put("fadeRefreshDistance", fadeRefreshDistance);
        values.put("fadeFallbackMs", fadeFallbackMs);
        values.put("alphaFadeStartRadius", alphaFadeStartRadius);
        values.put("alphaFadeEndRadius", alphaFadeEndRadius);
        values.put("alphaStartValue", alphaStartValue);
        values.put("alphaEndValue", alphaEndValue);
        values.put("lodId", lodId);
        values.put("lodMinAlpha", lodMinAlpha);
        values.put("truncationSignal", truncationSignal);
        values.put("maxTargetsHardCap", maxTargetsHardCap);
        values.put("suppressVanillaHighlight", suppressVanillaHighlight);
        values.put("outlineWidthPx", outlineWidthPx);
        values.put("faceShading", faceShading);
        values.put("orderMinBrightness", orderMinBrightness);
        values.put("interiorDim", interiorDim);
        return java.util.Collections.unmodifiableMap(values);
    }

    /** 只重建本实例的视觉参数，调用者按内容样式版本缓存结果。 */
    public static ChainPreviewVisualSettings fromValues(java.util.Map<String, Object> values) {
        return new ChainPreviewVisualSettings(
            ((Number) values.get("barThickness")).floatValue(),
            ((Number) values.get("minScreenWidthPx")).floatValue(),
            ((String) values.get("depthModeId")),
            ((String) values.get("animationId")),
            ((String) values.get("animationPhaseId")),
            ((String) values.get("fadeModeId")),
            ((String) values.get("colorSourceId")),
            ((String) values.get("renderBackendId")),
            ((Number) values.get("colorChain")).intValue(),
            ((Number) values.get("colorArea")).intValue(),
            ((Number) values.get("colorInteract")).intValue(),
            ((Number) values.get("colorSecondary")).intValue(),
            ((Number) values.get("colorRemote")).intValue(),
            ((Number) values.get("colorTruncated")).intValue(),
            ((Number) values.get("animationDurationMs")).intValue(),
            ((Number) values.get("fadeRefreshDistance")).floatValue(),
            ((Number) values.get("fadeFallbackMs")).intValue(),
            ((Number) values.get("alphaFadeStartRadius")).floatValue(),
            ((Number) values.get("alphaFadeEndRadius")).floatValue(),
            ((Number) values.get("alphaStartValue")).floatValue(),
            ((Number) values.get("alphaEndValue")).floatValue(),
            ((String) values.get("lodId")),
            ((Number) values.get("lodMinAlpha")).floatValue(),
            ((Boolean) values.get("truncationSignal")),
            ((Number) values.get("maxTargetsHardCap")).intValue(),
            ((Boolean) values.get("suppressVanillaHighlight")),
            ((Number) values.get("outlineWidthPx")).floatValue(),
            ((Boolean) values.get("faceShading")),
            ((Number) values.get("orderMinBrightness")).floatValue(),
            ((Number) values.get("interiorDim")).floatValue());
    }

    public ChainPreviewDrawPlan.Visuals.Colors colors() {
        return ChainPreviewDrawPlan.Visuals.Colors.fromConfig(colorSourceId, colorChain, colorArea,
            colorInteract, colorSecondary, colorRemote, colorTruncated);
    }

    /** 世界与样例的 CPU 构建参数使用同一映射。 */
    public ChainPreviewMeshBuilder.VisualParameters meshParameters(double x, double y, double z) {
        return new ChainPreviewMeshBuilder.VisualParameters(x, y, z, alphaFadeStartRadius,
            alphaFadeEndRadius, alphaStartValue, alphaEndValue, barThickness)
            .withLod(PreviewLodMode.AUTO.id().equals(lodId), lodMinAlpha)
            .withFaceShading(faceShading).withColors(colors());
    }

    /** 世界与样例的后端绘制使用同一映射，不夹带相机或动画时钟。 */
    public ChainPreviewDrawPlan.Visuals drawVisuals() {
        ChainPreviewDrawPlan.DepthChannel depth = ChainPreviewDrawPlan.DepthChannel.XRAY;
        if (PreviewDepthMode.OCCLUDE.id().equals(depthModeId)) {
            depth = ChainPreviewDrawPlan.DepthChannel.OCCLUDE;
        } else if (PreviewDepthMode.OUTLINE.id().equals(depthModeId)) {
            depth = ChainPreviewDrawPlan.DepthChannel.OUTLINE;
        } else if ("depthOpaque".equals(depthModeId)) {
            depth = ChainPreviewDrawPlan.DepthChannel.DEPTH_OPAQUE;
        }
        return new ChainPreviewDrawPlan.Visuals(barThickness, minScreenWidthPx,
            ChainPreviewDrawPlan.ANIMATION_COMPLETE, alphaFadeStartRadius, alphaFadeEndRadius,
            alphaStartValue, alphaEndValue, depth, 1.0F, colors(),
            ChainPreviewDrawPlan.Visuals.Lod.fromConfig(lodId, lodMinAlpha), false, 0.0F,
            faceShading, orderMinBrightness, interiorDim);
    }

    public float alphaFor(float distance) {
        return alphaFor(distance, alphaFadeStartRadius, alphaFadeEndRadius, alphaStartValue, alphaEndValue);
    }

    /** @return 条柱半厚（格） */
    public float getBarThickness() {
        return barThickness;
    }

    /** @return 屏幕最小宽度（像素）；0 = 关闭钳制 */
    public float getMinScreenWidthPx() {
        return minScreenWidthPx;
    }

    /** @return 描边壳外扩宽度（物理像素）；0 = 关闭描边（仅着色器 OUTLINE 深度档消费） */
    public float getOutlineWidthPx() {
        return outlineWidthPx;
    }

    /** @return 是否按面法线烘焙亮度，两个后端共享同一系数表 */
    public boolean isFaceShadingEnabled() {
        return faceShading;
    }

    /** @return 深度通道稳定 id（xray / occlude / outline） */
    public String getDepthModeId() {
        return depthModeId;
    }

    /** @return 动画档位稳定 id（off / flow / wave） */
    public String getAnimationId() {
        return animationId;
    }

    /** @return 保留的动画相位稳定 id；当前生产绘制路径尚未消费 */
    public String getAnimationPhaseId() {
        return animationPhaseId;
    }

    /** @return 淡出刷新档位稳定 id（timer / signal / gpu） */
    public String getFadeModeId() {
        return fadeModeId;
    }

    /** @return 颜色来源稳定 id（builtin / config） */
    public String getColorSourceId() {
        return colorSourceId;
    }

    /** @return 后端档位稳定 id（auto / shader / legacy） */
    public String getRenderBackendId() {
        return renderBackendId;
    }

    /** @return CHAIN 大模式颜色 0xRRGGBB */
    public int getColorChain() {
        return colorChain;
    }

    /** @return AREA 大模式颜色 0xRRGGBB */
    public int getColorArea() {
        return colorArea;
    }

    /** @return INTERACT 大模式颜色 0xRRGGBB */
    public int getColorInteract() {
        return colorInteract;
    }

    /** @return 扩展子模式颜色 0xRRGGBB */
    public int getColorSecondary() {
        return colorSecondary;
    }

    /** @return 远端预测颜色 0xRRGGBB */
    public int getColorRemote() {
        return colorRemote;
    }

    /** @return 截断颜色 0xRRGGBB */
    public int getColorTruncated() {
        return colorTruncated;
    }

    /** @return 动画时长（毫秒） */
    public int getAnimationDurationMs() {
        return animationDurationMs;
    }

    /** @return 淡出刷新位移阈值（格） */
    public float getFadeRefreshDistance() {
        return fadeRefreshDistance;
    }

    /** @return 淡出兜底刷新（毫秒） */
    public int getFadeFallbackMs() {
        return fadeFallbackMs;
    }

    /** @return 距离淡出起点（格） */
    public float getAlphaFadeStartRadius() {
        return alphaFadeStartRadius;
    }

    /** @return 距离淡出终点（格） */
    public float getAlphaFadeEndRadius() {
        return alphaFadeEndRadius;
    }

    /** @return 近处 alpha */
    public float getAlphaStartValue() {
        return alphaStartValue;
    }

    /** @return 远处 alpha */
    public float getAlphaEndValue() {
        return alphaEndValue;
    }

    /**
     * 距离淡出曲线（与 legacy CPU 路径同源的 quadratic 形式，供着色器按同一形式复现）。
     *
     * @param distance 目标到相机距离
     * @param fadeStart 淡出起点
     * @param fadeEnd 淡出终点
     * @param maxAlpha 近处 alpha
     * @param minAlpha 远处 alpha
     * @return 该距离的 alpha
     */
    public static float alphaFor(
            double distance, float fadeStart, float fadeEnd, float maxAlpha, float minAlpha) {
        double start = Math.max(0.0D, fadeStart);
        double end = Math.max(start + 0.001D, fadeEnd);
        float clampedMax = clampAlpha(maxAlpha, 1.0F);
        float clampedMin = clampAlpha(minAlpha, 0.0F);
        if (distance <= start) {
            return clampedMax;
        }
        if (distance >= end) {
            return clampedMin;
        }
        float normalized = (float) ((distance - start) / (end - start));
        return clampedMax - (clampedMax - clampedMin) * normalized * normalized;
    }

    /** @return LOD 档位稳定 id（off / auto） */
    public String getLodId() {
        return lodId;
    }

    /** @return LOD alpha 剔除阈值 */
    public float getLodMinAlpha() {
        return lodMinAlpha;
    }

    /** @return shader 连锁序 rgb 亮度权重下限，距离 alpha 独立计算 */
    public float getOrderMinBrightness() {
        return orderMinBrightness;
    }

    /** @return shader 主体内部格线的 rgb 亮度系数，贯通管面与描边保留原亮度 */
    public float getInteriorDim() {
        return interiorDim;
    }

    /** @return 是否启用截断可见信号 */
    public boolean isTruncationSignalEnabled() {
        return truncationSignal;
    }

    /** @return 预览目标上限硬顶 */
    public int getMaxTargetsHardCap() {
        return maxTargetsHardCap;
    }

    /**
     * @return 是否抑制原版方块选择框（B2.5 原版高亮协同；默认 false = 原版行为不变）
     */
    public boolean isSuppressVanillaHighlight() {
        return suppressVanillaHighlight;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof ChainPreviewVisualSettings)) {
            return false;
        }
        ChainPreviewVisualSettings that = (ChainPreviewVisualSettings) other;
        return Float.compare(barThickness, that.barThickness) == 0
            && Float.compare(minScreenWidthPx, that.minScreenWidthPx) == 0
            && Float.compare(outlineWidthPx, that.outlineWidthPx) == 0
            && Float.compare(fadeRefreshDistance, that.fadeRefreshDistance) == 0
            && Float.compare(alphaFadeStartRadius, that.alphaFadeStartRadius) == 0
            && Float.compare(alphaFadeEndRadius, that.alphaFadeEndRadius) == 0
            && Float.compare(alphaStartValue, that.alphaStartValue) == 0
            && Float.compare(alphaEndValue, that.alphaEndValue) == 0
            && Float.compare(lodMinAlpha, that.lodMinAlpha) == 0
            && animationDurationMs == that.animationDurationMs
            && fadeFallbackMs == that.fadeFallbackMs
            && maxTargetsHardCap == that.maxTargetsHardCap
            && colorChain == that.colorChain
            && colorArea == that.colorArea
            && colorInteract == that.colorInteract
            && colorSecondary == that.colorSecondary
            && colorRemote == that.colorRemote
            && colorTruncated == that.colorTruncated
            && truncationSignal == that.truncationSignal
            && suppressVanillaHighlight == that.suppressVanillaHighlight
            && faceShading == that.faceShading
            && Float.compare(orderMinBrightness, that.orderMinBrightness) == 0
            && Float.compare(interiorDim, that.interiorDim) == 0
            && depthModeId.equals(that.depthModeId)
            && animationId.equals(that.animationId)
            && animationPhaseId.equals(that.animationPhaseId)
            && fadeModeId.equals(that.fadeModeId)
            && colorSourceId.equals(that.colorSourceId)
            && renderBackendId.equals(that.renderBackendId)
            && lodId.equals(that.lodId);
    }

    @Override
    public int hashCode() {
        int result = Float.floatToIntBits(barThickness);
        result = 31 * result + Float.floatToIntBits(minScreenWidthPx);
        result = 31 * result + Float.floatToIntBits(outlineWidthPx);
        result = 31 * result + depthModeId.hashCode();
        result = 31 * result + animationId.hashCode();
        result = 31 * result + animationPhaseId.hashCode();
        result = 31 * result + fadeModeId.hashCode();
        result = 31 * result + colorSourceId.hashCode();
        result = 31 * result + renderBackendId.hashCode();
        result = 31 * result + colorChain;
        result = 31 * result + colorArea;
        result = 31 * result + colorInteract;
        result = 31 * result + colorSecondary;
        result = 31 * result + colorRemote;
        result = 31 * result + colorTruncated;
        result = 31 * result + animationDurationMs;
        result = 31 * result + Float.floatToIntBits(fadeRefreshDistance);
        result = 31 * result + fadeFallbackMs;
        result = 31 * result + Float.floatToIntBits(alphaFadeStartRadius);
        result = 31 * result + Float.floatToIntBits(alphaFadeEndRadius);
        result = 31 * result + Float.floatToIntBits(alphaStartValue);
        result = 31 * result + Float.floatToIntBits(alphaEndValue);
        result = 31 * result + lodId.hashCode();
        result = 31 * result + Float.floatToIntBits(lodMinAlpha);
        result = 31 * result + (truncationSignal ? 1 : 0);
        result = 31 * result + maxTargetsHardCap;
        result = 31 * result + (suppressVanillaHighlight ? 1 : 0);
        result = 31 * result + (faceShading ? 1 : 0);
        result = 31 * result + Float.floatToIntBits(orderMinBrightness);
        result = 31 * result + Float.floatToIntBits(interiorDim);
        return result;
    }

    @Override
    public String toString() {
        return "ChainPreviewVisualSettings{barThickness=" + barThickness
            + ", minScreenWidthPx=" + minScreenWidthPx
            + ", outlineWidthPx=" + outlineWidthPx
            + ", depthMode=" + depthModeId
            + ", animation=" + animationId + "/" + animationPhaseId
            + ", fadeMode=" + fadeModeId
            + ", colorSource=" + colorSourceId
            + ", backend=" + renderBackendId
            + ", alphaFade=" + alphaFadeStartRadius + ".." + alphaFadeEndRadius
            + " (" + alphaStartValue + "->" + alphaEndValue + ")"
            + ", lod=" + lodId
            + ", truncationSignal=" + truncationSignal
            + ", maxTargetsHardCap=" + maxTargetsHardCap
            + ", suppressVanillaHighlight=" + suppressVanillaHighlight
            + ", faceShading=" + faceShading
            + ", orderMinBrightness=" + orderMinBrightness
            + ", interiorDim=" + interiorDim
            + "}";
    }

    private static String nonNull(String value, String fallback) {
        return value == null ? fallback : value;
    }

    private static float clampFloat(double value, float min, float max, float fallback) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return fallback;
        }
        return (float) Math.max((double) min, Math.min((double) max, value));
    }

    private static int clampInt(int value, int min, int max, int fallback) {
        if (value <= 0 && min > 0) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static float clampAlpha(float value, float fallback) {
        if (Float.isNaN(value) || Float.isInfinite(value)) {
            return fallback;
        }
        return Math.max(0.0F, Math.min(1.0F, value));
    }

    private static int clampColor(int value) {
        return value & 0xFFFFFF;
    }
}
