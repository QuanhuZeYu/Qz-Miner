package club.heiqi.qz_miner.config;

import java.util.ArrayList;
import java.util.Collections;

import club.heiqi.qz_miner.Config;
import club.heiqi.qz_miner.config.ConfigSemanticValidator.ValidatedSnapshot;

/**
 * 将已严格校验的快照发布到 {@link Config} 静态字段（分 general / client）。
 *
 * <p>调用方先经 {@link ConfigSemanticValidator}，本入口按已校验值发布。
 * preInit 可全量发布；运行时成功提交后必须分侧并交所属主线程 dispatcher（见 ClientConfigChangeListener）。</p>
 *
 * <p>server-safe，零 MC UI / LWJGL。</p>
 */
public final class ConfigValueBridge {

    private ConfigValueBridge() {
    }

    /**
     * 启动时全量回灌（运行前，可同时写 general + client）。
     *
     * @param snapshot 已校验快照
     */
    public static void applyAll(ValidatedSnapshot snapshot) {
        applyGeneralFromSnapshot(snapshot);
        applyClientFromSnapshot(snapshot);
    }

    /**
     * 仅发布 general 段（服务端主线程或 preInit）。
     *
     * @param snapshot 已校验快照
     */
    public static void applyGeneralFromSnapshot(ValidatedSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        Config.greeting = snapshot.greeting;
        Config.chainRadius = snapshot.chainRadius;
        Config.chainMaxBlocks = snapshot.chainMaxBlocks;
        Config.chainLoggingShellLayers = snapshot.chainLoggingShellLayers;
        Config.cableReplaceMaxPerTick = snapshot.cableReplaceMaxPerTick;
        Config.chainWatchdogTimeoutTicks = snapshot.chainWatchdogTimeoutTicks;
        Config.tickBudgetMs = snapshot.tickBudgetMs;
        Config.enableUnlimitedOreFortune = snapshot.enableUnlimitedOreFortune;
        Config.enableFortuneForPlacedOre = snapshot.enableFortuneForPlacedOre;
        Config.parallelBudgetMode = snapshot.parallelBudgetMode;
        Config.parallelSliceBudgetMs = snapshot.parallelSliceBudgetMs;
        Config.harvestExhaustionPerBlock = snapshot.harvestExhaustionPerBlock;
        Config.serverAutoToolSwapEnabled = snapshot.autoToolSwapEnabled;
        Config.serverObjectRules = snapshot.serverObjectRules();
    }

    /**
     * 仅发布 client 段（客户端主线程）。
     *
     * @param snapshot 已校验快照
     */
    public static void applyClientFromSnapshot(ValidatedSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        Config.clientEnablePreviewRender = snapshot.clientEnablePreviewRender;
        Config.tunnelDirectionSource = snapshot.tunnelDirectionSource;
        Config.miningToolMode = snapshot.miningToolMode;
        Config.miningToolPoolSelectors = snapshot.miningToolPoolSelectors;
        Config.playerObjectRules = snapshot.playerObjectRules();
        Config.autoToolSwapEnabled = snapshot.autoToolSwapEnabled;
        Config.autoToolPrioritySelectors = Collections.unmodifiableList(
                new ArrayList<club.heiqi.qz_miner.toolswap.ToolSelector>(snapshot.autoToolPrioritySelectors));
        Config.clientPreviewMaxRadius = snapshot.clientPreviewMaxRadius;
        Config.clientPreviewMaxTargets = snapshot.clientPreviewMaxTargets;
        Config.clientPreviewAlphaFadeStartRadius = snapshot.clientPreviewAlphaFadeStartRadius;
        Config.clientPreviewAlphaFadeEndRadius = snapshot.clientPreviewAlphaFadeEndRadius;
        Config.clientPreviewAlphaStartValue = snapshot.clientPreviewAlphaStartValue;
        Config.clientPreviewAlphaEndValue = snapshot.clientPreviewAlphaEndValue;
        Config.clientPreviewRenderBackend = snapshot.clientPreviewRenderBackend;
        Config.clientPreviewBarThickness = snapshot.clientPreviewBarThickness;
        Config.clientPreviewColorSource = snapshot.clientPreviewColorSource;
        Config.clientPreviewColorChain = snapshot.clientPreviewColorChain;
        Config.clientPreviewColorArea = snapshot.clientPreviewColorArea;
        Config.clientPreviewColorInteract = snapshot.clientPreviewColorInteract;
        Config.clientPreviewColorSecondary = snapshot.clientPreviewColorSecondary;
        Config.clientPreviewColorRemote = snapshot.clientPreviewColorRemote;
        Config.clientPreviewColorTruncated = snapshot.clientPreviewColorTruncated;
        Config.clientPreviewDepthMode = snapshot.clientPreviewDepthMode;
        Config.clientPreviewAnimation = snapshot.clientPreviewAnimation;
        Config.clientPreviewAnimationDurationMs = snapshot.clientPreviewAnimationDurationMs;
        Config.clientPreviewAnimationPhase = snapshot.clientPreviewAnimationPhase;
        Config.clientPreviewFadeMode = snapshot.clientPreviewFadeMode;
        Config.clientPreviewFadeRefreshDistance = snapshot.clientPreviewFadeRefreshDistance;
        Config.clientPreviewFadeFallbackMs = snapshot.clientPreviewFadeFallbackMs;
        Config.clientPreviewMinScreenWidthPx = snapshot.clientPreviewMinScreenWidthPx;
        Config.clientPreviewOutlineWidthPx = snapshot.clientPreviewOutlineWidthPx;
        Config.clientPreviewFaceShading = snapshot.clientPreviewFaceShading;
        Config.clientPreviewTruncationSignal = snapshot.clientPreviewTruncationSignal;
        Config.clientPreviewMaxTargetsHardCap = snapshot.clientPreviewMaxTargetsHardCap;
        Config.clientPreviewLod = snapshot.clientPreviewLod;
        Config.clientPreviewLodMinAlpha = snapshot.clientPreviewLodMinAlpha;
        Config.clientPreviewOrderMinBrightness = snapshot.clientPreviewOrderMinBrightness;
        Config.clientPreviewInteriorDim = snapshot.clientPreviewInteriorDim;
        Config.clientPreviewSuppressVanillaHighlight = snapshot.clientPreviewSuppressVanillaHighlight;
        Config.clientPreviewVersionedInputs = snapshot.clientPreviewVersionedInputs;
        Config.clientPreviewPresentationOverlay = snapshot.clientPreviewPresentationOverlay;
        Config.clientPreviewExecutionProgress = snapshot.clientPreviewExecutionProgress;
        Config.clientPreviewBackendDiagnostics = snapshot.clientPreviewBackendDiagnostics;
        Config.clientPreviewRemoteTimeoutMs = snapshot.clientPreviewRemoteTimeoutMs;
    }
}
