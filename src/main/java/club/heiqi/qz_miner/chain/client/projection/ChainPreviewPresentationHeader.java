package club.heiqi.qz_miner.chain.client.projection;

import club.heiqi.qz_miner.chain.client.ChainPreviewBackendDiagnostics;
import club.heiqi.qz_miner.chain.client.ChainPreviewState;
import club.heiqi.qz_miner.chain.statemachine.ChainPhase;
import club.heiqi.qz_miner.chain.state.TargetRulesStatus;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/**
 * 预览表现的不可变标量快照，身份维度参与内容比较，目标集合由 ChainPreviewState 持有。
 * 场景提交计数取 GPU 事务确认，不代表屏幕像素可见量；executedCount 取客户端世界采样及位置去重。
 * configRevision 取预览启动时冻结的配置 epoch；规则呈现代际与本轮实际采用版本分开，generation 为轮次主身份。
 */
@SideOnly(Side.CLIENT)
public final class ChainPreviewPresentationHeader {

    private final ChainPhase phase;
    private final int serverGeneration;
    private final int previewGeneration;
    private final boolean previewActive;
    private final boolean previewCompleted;
    private final int scannedCount;
    private final int matchedCount;
    private final int sceneSubmittedCount;
    private final int executedCount;
    private final ChainPreviewState.TruncationReason truncationReason;
    private final int truncatedCount;
    private final int totalCount;
    private final ChainPreviewState.CancelReason cancelReason;
    private final boolean remoteRequestPending;
    private final int remoteRequestId;
    private final long worldIdentity;
    private final long lifecycleEpoch;
    private final long serverRoundId;
    private final long configRevision;
    private final long targetRulesRevision;
    private final TargetRulesPresentation targetRules;
    private final boolean truncationSignalEnabled;
    private final boolean executionProgressEnabled;
    /**
     * 预览后端诊断快照（{@code clientPreviewBackendDiagnostics} 的投影位，Q4）。
     *
     * <p>合成一个不可变值对象而不是三个裸字段：header 有「字段数必须有界（O(1) 结构）」的契约断言，
     * 而且这三项本就是同一件事。关闭时恒为 {@code ChainPreviewBackendDiagnostics.DISABLED}。</p>
     */
    private final ChainPreviewBackendDiagnostics backendDiagnostics;
    private final long revision;

    /**
     * 构造 header（包级：生产侧经 {@link ChainPreviewPresentationProjection} 发布，不直接 new）。
     */
    ChainPreviewPresentationHeader(
            ChainPhase phase,
            int serverGeneration,
            int previewGeneration,
            boolean previewActive,
            boolean previewCompleted,
            int scannedCount,
            int matchedCount,
            int sceneSubmittedCount,
            int executedCount,
            ChainPreviewState.TruncationReason truncationReason,
            int truncatedCount,
            int totalCount,
            ChainPreviewState.CancelReason cancelReason,
            boolean remoteRequestPending,
            int remoteRequestId,
            long worldIdentity,
            long lifecycleEpoch,
            long serverRoundId,
            long configRevision,
            long targetRulesRevision,
            boolean truncationSignalEnabled,
            boolean executionProgressEnabled,
            ChainPreviewBackendDiagnostics backendDiagnostics,
            long revision) {
        this(phase, serverGeneration, previewGeneration, previewActive, previewCompleted, scannedCount,
                matchedCount, sceneSubmittedCount, executedCount, truncationReason, truncatedCount, totalCount,
                cancelReason, remoteRequestPending, remoteRequestId, worldIdentity, lifecycleEpoch, serverRoundId,
                configRevision, targetRulesRevision, truncationSignalEnabled, executionProgressEnabled,
                backendDiagnostics, TargetRulesPresentation.UNAVAILABLE, revision);
    }

    /** 构造带规则确认事实的完整快照；保留标量构造入口供未装配调用方安全降级。 */
    ChainPreviewPresentationHeader(
            ChainPhase phase,
            int serverGeneration,
            int previewGeneration,
            boolean previewActive,
            boolean previewCompleted,
            int scannedCount,
            int matchedCount,
            int sceneSubmittedCount,
            int executedCount,
            ChainPreviewState.TruncationReason truncationReason,
            int truncatedCount,
            int totalCount,
            ChainPreviewState.CancelReason cancelReason,
            boolean remoteRequestPending,
            int remoteRequestId,
            long worldIdentity,
            long lifecycleEpoch,
            long serverRoundId,
            long configRevision,
            long targetRulesRevision,
            boolean truncationSignalEnabled,
            boolean executionProgressEnabled,
            ChainPreviewBackendDiagnostics backendDiagnostics,
            TargetRulesPresentation targetRules,
            long revision) {
        this.phase = phase == null ? ChainPhase.IDLE : phase;
        this.serverGeneration = serverGeneration;
        this.previewGeneration = previewGeneration;
        this.previewActive = previewActive;
        this.previewCompleted = previewCompleted;
        this.scannedCount = scannedCount;
        this.matchedCount = matchedCount;
        this.sceneSubmittedCount = sceneSubmittedCount;
        this.executedCount = executedCount;
        this.truncationReason = truncationReason == null
                ? ChainPreviewState.TruncationReason.NONE : truncationReason;
        this.truncatedCount = truncatedCount;
        this.totalCount = totalCount;
        this.cancelReason = cancelReason == null
                ? ChainPreviewState.CancelReason.NONE : cancelReason;
        this.remoteRequestPending = remoteRequestPending;
        this.remoteRequestId = remoteRequestId;
        this.worldIdentity = worldIdentity;
        this.lifecycleEpoch = lifecycleEpoch;
        this.serverRoundId = serverRoundId;
        this.configRevision = configRevision;
        this.targetRulesRevision = targetRulesRevision;
        this.targetRules = targetRules == null ? TargetRulesPresentation.UNAVAILABLE : targetRules;
        this.truncationSignalEnabled = truncationSignalEnabled;
        this.executionProgressEnabled = executionProgressEnabled;
        this.backendDiagnostics = backendDiagnostics == null
                ? ChainPreviewBackendDiagnostics.DISABLED : backendDiagnostics;
        this.revision = revision;
    }

    /** @return 服务端状态机投影阶段 */
    public ChainPhase getPhase() {
        return phase;
    }

    /** @return 服务端状态机代际（ClientPhaseProjection） */
    public int getServerGeneration() {
        return serverGeneration;
    }

    /** @return 客户端预览代际（ChainPreviewState） */
    public int getPreviewGeneration() {
        return previewGeneration;
    }

    /** @return 预览是否处于活动态 */
    public boolean isPreviewActive() {
        return previewActive;
    }

    /** @return 预览本代是否已完成（扫描侧收尾） */
    public boolean isPreviewCompleted() {
        return previewCompleted;
    }

    /** @return 已扫描计数 */
    public int getScannedCount() {
        return scannedCount;
    }

    /** @return 已匹配（已接收）目标数 */
    public int getMatchedCount() {
        return matchedCount;
    }

    /** @return 场景提交目标数；保留既有访问器名，不将 GPU 提交解释为像素可见。 */
    public int getVisibleCount() {
        return sceneSubmittedCount;
    }

    /** @return 已经成功提交到当前 GPU 场景的目标数。 */
    public int getSceneSubmittedCount() {
        return sceneSubmittedCount;
    }

    /**
     * @return 已执行目标数（客户端世界采样 + 位置去重）：同一预览代内单调不减，
     *         换代 / lifecycle / 世界切换归零；开关关闭或无活动代时恒 0
     */
    public int getExecutedCount() {
        return executedCount;
    }

    /** @return 截断原因；NONE 表示无截断 */
    public ChainPreviewState.TruncationReason getTruncationReason() {
        return truncationReason;
    }

    /** @return 已知被截断目标数；0 表示未截断或数量未知（只有下界，配合 reason 解释） */
    public int getTruncatedCount() {
        return truncatedCount;
    }

    /** @return 本代已知目标总数（含被截断） */
    public int getTotalCount() {
        return totalCount;
    }

    /** @return 失败取消原因；NONE 表示未因失败取消 */
    public ChainPreviewState.CancelReason getCancelReason() {
        return cancelReason;
    }

    /** @return 是否存在在途远端预览请求 */
    public boolean isRemoteRequestPending() {
        return remoteRequestPending;
    }

    /** @return 在途远端预览请求 id；无在途请求时为 0 */
    public int getRemoteRequestId() {
        return remoteRequestId;
    }

    /** @return 世界身份（装配侧提供，0 表示未接线） */
    public long getWorldIdentity() {
        return worldIdentity;
    }

    /** @return 生命周期 epoch（装配侧提供，0 表示未接线） */
    public long getLifecycleEpoch() {
        return lifecycleEpoch;
    }

    /** @return 服务端 round id；零值合法，轮次身份以 serverGeneration 为主。 */
    public long getServerRoundId() {
        return serverRoundId;
    }

    /** @return 展示预览实际冻结的配置 epoch；无确定场景时为零。 */
    public long getConfigRevision() {
        return configRevision;
    }

    /** @return 连接规则状态的呈现代际，不代表活动轮采用的来源版本。 */
    public long getTargetRulesRevision() {
        return targetRulesRevision;
    }

    /** @return 当前连接规则更新的确认状态；与活动轮冻结版本相互独立。 */
    public TargetRulesStatus getTargetRulesStatus() {
        return targetRules.status();
    }

    /** @return 展示轮是否已有精确可用的策略，合法空规则同样为 true。 */
    public boolean isTargetPolicyConfirmed() {
        return targetRules.isConfirmed();
    }

    /** @return 本地动作或活动阶段正等待本轮精确绑定，不回落到当前 ACK。 */
    public boolean isTargetPolicyBindingPending() {
        return targetRules.isBindingPending();
    }

    /** @return 展示轮实际采用的服务器规则版本；未知为 -1。 */
    public long getServerRulesRevision() {
        return targetRules.serverRevision();
    }

    /** @return 展示轮实际采用的个人规则版本；未知为 -1。 */
    public long getPlayerRulesRevision() {
        return targetRules.playerRevision();
    }

    /**
     * @return 截断可见信号开关（clientPreviewTruncationSignal 的投影位，供 HUD 零分配读取；
     *         装配未接线时恒 false = 不显示截断行）
     */
    public boolean isTruncationSignalEnabled() {
        return truncationSignalEnabled;
    }

    /**
     * @return 执行进度开关（clientPreviewExecutionProgress 的投影位，供 HUD 零分配读取；
     *         false = 不采样不计数，executedCount 恒 0）
     */
    public boolean isExecutionProgressEnabled() {
        return executionProgressEnabled;
    }

    /** @return 预览后端诊断快照（Q4；{@code isEnabled()} 为 false 时 HUD 不产出诊断行） */
    public ChainPreviewBackendDiagnostics getBackendDiagnostics() {
        return backendDiagnostics;
    }

    /** @return 预览后端诊断开关（clientPreviewBackendDiagnostics 的投影位；false = HUD 不产出该行） */
    public boolean isBackendDiagnosticsEnabled() {
        return backendDiagnostics.isEnabled();
    }

    /** @return 当前生效后端 id（{@code shader} / {@code legacy}）；空串 = 尚未判定 */
    public String getActiveBackendId() {
        return backendDiagnostics.getActiveBackendId();
    }

    /** @return 一次性回退原因；空串 = 未发生回退 */
    public String getBackendFallbackReason() {
        return backendDiagnostics.getFallbackReason();
    }

    /** @return header 自身单调递增 revision（每次发布 +1） */
    public long getRevision() {
        return revision;
    }

    /**
     * @param other 候选 header
     * @return 除 {@link #getRevision()} 外全部内容及身份字段是否相等
     */
    boolean sameContent(ChainPreviewPresentationHeader other) {
        if (other == null) {
            return false;
        }
        return serverGeneration == other.serverGeneration
            && previewGeneration == other.previewGeneration
            && previewActive == other.previewActive
            && previewCompleted == other.previewCompleted
            && scannedCount == other.scannedCount
            && matchedCount == other.matchedCount
            && sceneSubmittedCount == other.sceneSubmittedCount
            && executedCount == other.executedCount
            && truncatedCount == other.truncatedCount
            && totalCount == other.totalCount
            && remoteRequestPending == other.remoteRequestPending
            && remoteRequestId == other.remoteRequestId
            && worldIdentity == other.worldIdentity
            && lifecycleEpoch == other.lifecycleEpoch
            && serverRoundId == other.serverRoundId
            && configRevision == other.configRevision
            && targetRulesRevision == other.targetRulesRevision
            && targetRules.equals(other.targetRules)
            && truncationSignalEnabled == other.truncationSignalEnabled
            && executionProgressEnabled == other.executionProgressEnabled
            && backendDiagnostics.equals(other.backendDiagnostics)
            && phase == other.phase
            && truncationReason == other.truncationReason
            && cancelReason == other.cancelReason;
    }

    /** @return 替换自身 revision 的副本（包级：仅投影发布路径使用） */
    ChainPreviewPresentationHeader withRevision(long nextRevision) {
        return new ChainPreviewPresentationHeader(
            phase,
            serverGeneration,
            previewGeneration,
            previewActive,
            previewCompleted,
            scannedCount,
            matchedCount,
            sceneSubmittedCount,
            executedCount,
            truncationReason,
            truncatedCount,
            totalCount,
            cancelReason,
            remoteRequestPending,
            remoteRequestId,
            worldIdentity,
            lifecycleEpoch,
            serverRoundId,
            configRevision,
            targetRulesRevision,
            truncationSignalEnabled,
            executionProgressEnabled,
            backendDiagnostics,
            targetRules,
            nextRevision);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof ChainPreviewPresentationHeader)) {
            return false;
        }
        ChainPreviewPresentationHeader that = (ChainPreviewPresentationHeader) other;
        return revision == that.revision && sameContent(that);
    }

    @Override
    public int hashCode() {
        int result = phase.hashCode();
        result = 31 * result + serverGeneration;
        result = 31 * result + previewGeneration;
        result = 31 * result + (previewActive ? 1 : 0);
        result = 31 * result + (previewCompleted ? 1 : 0);
        result = 31 * result + scannedCount;
        result = 31 * result + matchedCount;
        result = 31 * result + sceneSubmittedCount;
        result = 31 * result + executedCount;
        result = 31 * result + truncationReason.hashCode();
        result = 31 * result + truncatedCount;
        result = 31 * result + totalCount;
        result = 31 * result + cancelReason.hashCode();
        result = 31 * result + (remoteRequestPending ? 1 : 0);
        result = 31 * result + remoteRequestId;
        result = 31 * result + (int) (worldIdentity ^ (worldIdentity >>> 32));
        result = 31 * result + (int) (lifecycleEpoch ^ (lifecycleEpoch >>> 32));
        result = 31 * result + (int) (serverRoundId ^ (serverRoundId >>> 32));
        result = 31 * result + (int) (configRevision ^ (configRevision >>> 32));
        result = 31 * result + (int) (targetRulesRevision ^ (targetRulesRevision >>> 32));
        result = 31 * result + targetRules.hashCode();
        result = 31 * result + (truncationSignalEnabled ? 1 : 0);
        result = 31 * result + (executionProgressEnabled ? 1 : 0);
        result = 31 * result + (int) (revision ^ (revision >>> 32));
        return result;
    }

    @Override
    public String toString() {
        return "ChainPreviewPresentationHeader{revision=" + revision
            + ", phase=" + phase
            + ", serverGen=" + serverGeneration
            + ", previewGen=" + previewGeneration
            + ", active=" + previewActive
            + ", completed=" + previewCompleted
            + ", scanned=" + scannedCount
            + ", matched=" + matchedCount
            + ", sceneSubmitted=" + sceneSubmittedCount
            + ", executed=" + executedCount
            + ", truncated=" + truncationReason + "/" + truncatedCount
            + ", total=" + totalCount
            + ", remotePending=" + remoteRequestPending + "#" + remoteRequestId
            + ", cancel=" + cancelReason
            + ", world=" + worldIdentity
            + ", lifecycle=" + lifecycleEpoch
            + ", round=" + serverRoundId
            + ", configRev=" + configRevision
            + ", targetRulesRev=" + targetRulesRevision
            + ", rules=" + targetRules.status() + "/" + targetRules.isConfirmed()
            + ", ruleVersions=" + targetRules.serverRevision() + "/" + targetRules.playerRevision()
            + ", truncationSignal=" + truncationSignalEnabled
            + ", executionProgress=" + executionProgressEnabled
            + '}';
    }
}
