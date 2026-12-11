package club.heiqi.qz_miner.chain.state;

import club.heiqi.qz_miner.Config;
import club.heiqi.qz_miner.chain.mode.ChainMode;
import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import club.heiqi.qz_miner.config.CommittedSnapshot;
import club.heiqi.qz_miner.objectrule.ObjectRuleSet;
import club.heiqi.qz_miner.objectrule.TargetPolicy;
import club.heiqi.qz_miner.objectrule.TargetPolicySnapshot;
import club.heiqi.qz_miner.chain.planner.TunnelDirectionSource;
import club.heiqi.qz_miner.toolswap.MiningToolPolicy;

/**
 * 客户端连锁状态。
 */
public class ChainClientState extends AbstractChainModeState {

    private volatile boolean chainKeyPressed;
    private volatile Object selectionIntent;
    private volatile int selectionDirection;

    /** 输入方向属于客户端呈现事实；两项循环不能从最终枚举反推滚轮方向。 */
    public void recordSelectionIntent(int direction) {
        selectionDirection = Integer.signum(direction); selectionIntent = new Object();
    }
    public Object getSelectionIntent() { return selectionIntent; }
    public int getSelectionDirection() { return selectionDirection; }
    private volatile boolean previewActive;
    private volatile int requestedChainRadius = Config.chainRadius;
    private volatile int requestedChainMaxBlocks = Config.chainMaxBlocks;
    // PacketChainConfigSync 更新本连接已接受的配置与匹配数。
    private volatile int serverChainRadius = Config.chainRadius;
    private volatile int serverChainMaxBlocks = Config.chainMaxBlocks;
    private volatile int serverMatchedTargetCount;
    private volatile TunnelDirectionSource acceptedTunnelDirectionSource = TunnelDirectionSource.legacyDefault();
    private volatile MiningToolPolicy acceptedMiningToolPolicy = MiningToolPolicy.heldOnly();
    private volatile long requestedMiningToolPolicyRevision = -1L;
    private volatile long acceptedMiningToolPolicyRevision = -1L;
    private volatile TargetPolicy confirmedTargetPolicy;
    private volatile TargetRulesStatus targetRulesStatus = TargetRulesStatus.UNAVAILABLE;
    private volatile long targetRulesRevision;
    private long targetRulesConnectionToken = -1L;
    private long requestedTargetRulesRevision = -1L;
    private long lastTargetSyncSequence = -1L;
    private ObjectRuleSet requestedTargetRules;
    private TargetPolicySnapshot boundTargetPolicy;
    private TargetPolicyRoundAnchor boundTargetAnchor;
    private int boundGeneration = -1;
    private int finishedTargetGeneration = -1;
    private long boundServerRevision;
    private long boundPlayerRevision;
    private ChainSubMode boundSubMode;
    private String boundSeedRegistry;
    private int boundSeedMetadata;
    private int resyncRequestedGeneration = -1;
    private int missingTargetGeneration = -1;
    private long missingTargetSinceNanos;
    private static final long MISSING_BINDING_DELAY_NANOS = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(500L);
    public boolean isChainKeyPressed() {
        return chainKeyPressed;
    }

    public void setChainKeyPressed(boolean chainKeyPressed) {
        this.chainKeyPressed = chainKeyPressed;
    }

    public boolean isPreviewActive() {
        return previewActive;
    }

    public void setPreviewActive(boolean previewActive) {
        this.previewActive = previewActive;
    }

    public ChainMode getSelectedMode() {
        return super.getSelectedMode();
    }

    public void setSelectedMode(ChainMode selectedMode) {
        setSelectedModeInternal(selectedMode);
    }

    public ChainSubMode getSelectedSubMode() {
        return super.getSelectedSubMode();
    }

    public void setSelectedSubMode(ChainSubMode selectedSubMode) {
        setSelectedSubModeInternal(selectedSubMode);
    }

    public int getServerChainRadius() {
        return serverChainRadius;
    }

    public int getRequestedChainRadius() {
        return requestedChainRadius;
    }

    public void setRequestedChainRadius(int requestedChainRadius) {
        this.requestedChainRadius = Math.max(1, requestedChainRadius);
    }

    public void setServerChainRadius(int serverChainRadius) {
        this.serverChainRadius = Math.max(1, serverChainRadius);
    }

    public int getServerChainMaxBlocks() {
        return serverChainMaxBlocks;
    }

    public int getRequestedChainMaxBlocks() {
        return requestedChainMaxBlocks;
    }

    public void setRequestedChainMaxBlocks(int requestedChainMaxBlocks) {
        this.requestedChainMaxBlocks = Math.max(1, requestedChainMaxBlocks);
    }

    public void setServerChainMaxBlocks(int serverChainMaxBlocks) {
        this.serverChainMaxBlocks = Math.max(1, serverChainMaxBlocks);
    }

    public int getServerMatchedTargetCount() {
        return serverMatchedTargetCount;
    }

    public void setServerMatchedTargetCount(int serverMatchedTargetCount) {
        this.serverMatchedTargetCount = Math.max(0, serverMatchedTargetCount);
    }

    /** @return 服务端 ACK 后的 accepted 隧道方向来源 */
    public TunnelDirectionSource getAcceptedTunnelDirectionSource() {
        return acceptedTunnelDirectionSource;
    }

    /** 仅客户端主线程合法 S2C publication 调用。 */
    public void setAcceptedTunnelDirectionSource(TunnelDirectionSource source) {
        acceptedTunnelDirectionSource = source == null
                ? TunnelDirectionSource.legacyDefault() : source;
    }

    /** 连接初始化与清理时重置为 legacy LOOK，按本连接 ACK 更新。 */
    public void resetAcceptedTunnelDirectionSource() {
        acceptedTunnelDirectionSource = TunnelDirectionSource.legacyDefault();
    }

    /** 当前请求待确认时安全回退仅手持，最近一次 ACK 事实仍保留。 */
    public MiningToolPolicy getAcceptedMiningToolPolicy() {
        return requestedMiningToolPolicyRevision > acceptedMiningToolPolicyRevision
                ? MiningToolPolicy.heldOnly() : acceptedMiningToolPolicy;
    }

    /** 客户端主线程在同一次配置 ACK publication 内发布。 */
    public void setAcceptedMiningToolPolicy(MiningToolPolicy policy) {
        if (policy == null) {
            throw new IllegalArgumentException("已确认工具策略不能为空");
        }
        acceptedMiningToolPolicy = policy;
    }

    public void resetAcceptedMiningToolPolicy() {
        acceptedMiningToolPolicy = MiningToolPolicy.heldOnly();
        requestedMiningToolPolicyRevision = -1L;
        acceptedMiningToolPolicyRevision = -1L;
    }

    /** 新提交标记 pending，规划 getter 收紧为仅手持。 */
    public void registerMiningToolPolicyRequest(long revision) {
        if (revision >= 0L) {
            requestedMiningToolPolicyRevision = Math.max(requestedMiningToolPolicyRevision, revision);
        }
    }

    /** 旧请求 ACK 不得覆盖最新请求的 accepted 投影。 */
    public boolean acceptsMiningToolPolicyRevision(long revision) {
        return revision >= 0L && revision >= requestedMiningToolPolicyRevision
                && revision >= acceptedMiningToolPolicyRevision;
    }

    public void setAcceptedMiningToolPolicy(MiningToolPolicy policy, long revision) {
        if (!acceptsMiningToolPolicyRevision(revision)) {
            return;
        }
        setAcceptedMiningToolPolicy(policy);
        acceptedMiningToolPolicyRevision = revision;
    }

    public boolean isMiningToolPolicySyncAccepted() {
        return requestedMiningToolPolicyRevision >= 0L
                && acceptedMiningToolPolicyRevision == requestedMiningToolPolicyRevision;
    }

    public long getRequestedMiningToolPolicyRevision() {
        return requestedMiningToolPolicyRevision;
    }

    public long getAcceptedMiningToolPolicyRevision() {
        return acceptedMiningToolPolicyRevision;
    }

    public boolean hasConfirmedTargetPolicy() {
        return confirmedTargetPolicy != null;
    }

    public TargetPolicy getConfirmedTargetPolicy() {
        return confirmedTargetPolicy == null ? TargetPolicy.EMPTY : confirmedTargetPolicy;
    }

    public TargetRulesStatus getTargetRulesStatus() {
        return targetRulesStatus;
    }

    public long getTargetRulesRevision() {
        return targetRulesRevision;
    }

    public ObjectRuleSet getServerObjectRules() {
        return getConfirmedTargetPolicy().serverRules();
    }

    public long getRequestedTargetRulesRevision() {
        return requestedTargetRulesRevision;
    }

    public void beginTargetRulesSync(long connectionToken) {
        clearTargetRulesSync();
        targetRulesConnectionToken = connectionToken;
    }

    /** 只有规则正文变化才创建请求；无关配置保存保持确认与呈现代际。 */
    public boolean registerTargetRulesRequest(long connectionToken, CommittedSnapshot committed, boolean force) {
        if (committed == null || connectionToken <= 0L || connectionToken != targetRulesConnectionToken) {
            return false;
        }
        ObjectRuleSet rules = committed.snapshot.playerObjectRules();
        if (!force && requestedTargetRules != null
                && requestedTargetRules.toConfig().equals(rules.toConfig())) {
            return false;
        }
        requestedTargetRules = rules;
        requestedTargetRulesRevision = committed.epoch;
        targetRulesStatus = TargetRulesStatus.PENDING;
        targetRulesRevision++;
        return true;
    }

    /** 正文及确认在连接主线程一次发布；旧确认可以服务尚在执行的轮次。 */
    public boolean applyTargetRulesSync(long connectionToken, long sequence, long requestedRevision,
            boolean accepted, boolean hasAccepted, TargetPolicy policy) {
        if (connectionToken != targetRulesConnectionToken || sequence <= lastTargetSyncSequence || policy == null) {
            return false;
        }
        if (hasAccepted && confirmedTargetPolicy != null
                && (policy.serverRevision() < confirmedTargetPolicy.serverRevision()
                    || policy.playerRevision() < confirmedTargetPolicy.playerRevision())) {
            return false;
        }
        lastTargetSyncSequence = sequence;
        if (hasAccepted) {
            confirmedTargetPolicy = policy;
            resolveTargetBinding(policy);
        }
        boolean requestedAlreadyConfirmed = hasAccepted && requestedTargetRules != null
                && policy.playerRevision() == requestedTargetRulesRevision
                && policy.playerRules().toConfig().equals(requestedTargetRules.toConfig());
        if (requestedAlreadyConfirmed) {
            // 重复片或超时拒绝不能推翻同一正文已经成功接受的事实。
            targetRulesStatus = TargetRulesStatus.ACCEPTED;
        } else if (requestedRevision == requestedTargetRulesRevision && !accepted) {
            targetRulesStatus = TargetRulesStatus.REJECTED;
        } else if (hasAccepted && policy.playerRevision() >= requestedTargetRulesRevision) {
            targetRulesStatus = TargetRulesStatus.ACCEPTED;
        } else if (targetRulesStatus != TargetRulesStatus.REJECTED) {
            targetRulesStatus = TargetRulesStatus.PENDING;
        }
        targetRulesRevision++;
        return true;
    }

    public TargetPolicySnapshot getBoundTargetPolicy(int generation) {
        return generation == boundGeneration ? boundTargetPolicy : null;
    }

    public TargetPolicyRoundAnchor getBoundTargetAnchor(int generation) {
        return generation == boundGeneration ? boundTargetAnchor : null;
    }

    /** 小帧只引用规则版本并携带原始种子，不能用当前准星或最新确认冒充本轮。 */
    public boolean bindTargetPolicy(int generation, long serverRevision, long playerRevision,
            ChainSubMode subMode, String seedRegistry, int seedMetadata, TargetPolicyRoundAnchor anchor) {
        if (generation <= finishedTargetGeneration || generation < boundGeneration || subMode == null || anchor == null) {
            return false;
        }
        if (generation == boundGeneration && boundSubMode != null) {
            return boundServerRevision == serverRevision && boundPlayerRevision == playerRevision
                    && boundSubMode == subMode && java.util.Objects.equals(boundSeedRegistry, seedRegistry)
                    && boundSeedMetadata == seedMetadata && anchor.equals(boundTargetAnchor) && boundTargetPolicy != null;
        }
        TargetPolicy previous = boundTargetPolicy == null ? null : boundTargetPolicy.policy();
        boundGeneration = generation;
        boundServerRevision = serverRevision;
        boundPlayerRevision = playerRevision;
        boundSubMode = subMode;
        boundSeedRegistry = seedRegistry;
        boundSeedMetadata = seedMetadata;
        boundTargetAnchor = anchor;
        boundTargetPolicy = null;
        resolveTargetBinding(previous);
        resolveTargetBinding(confirmedTargetPolicy);
        targetRulesRevision++;
        return boundTargetPolicy != null;
    }

    public boolean applyBoundTargetPolicy(long connectionToken, int generation, TargetPolicy policy) {
        if (connectionToken != targetRulesConnectionToken || generation != boundGeneration
                || generation <= finishedTargetGeneration) {
            return false;
        }
        resolveTargetBinding(policy);
        targetRulesRevision++;
        return boundTargetPolicy != null;
    }

    public boolean shouldRequestTargetPolicyResync(int generation) {
        if (generation != boundGeneration || generation <= finishedTargetGeneration
                || boundTargetPolicy != null || generation == resyncRequestedGeneration) {
            return false;
        }
        resyncRequestedGeneration = generation;
        return true;
    }

    /** 常态不发包；活动阶段缺引用持续一小段时间才对该代际补同步一次。 */
    public boolean pollMissingTargetPolicyResync(int generation, boolean active, long nowNanos) {
        if (!active || generation <= finishedTargetGeneration || getBoundTargetPolicy(generation) != null) {
            missingTargetGeneration = -1;
            return false;
        }
        if (missingTargetGeneration != generation) {
            missingTargetGeneration = generation;
            missingTargetSinceNanos = nowNanos;
            return false;
        }
        if (generation == resyncRequestedGeneration
                || nowNanos - missingTargetSinceNanos < MISSING_BINDING_DELAY_NANOS) {
            return false;
        }
        resyncRequestedGeneration = generation;
        return true;
    }

    private void resolveTargetBinding(TargetPolicy policy) {
        if (policy != null && boundSubMode != null && policy.serverRevision() == boundServerRevision
                && policy.playerRevision() == boundPlayerRevision) {
            boundTargetPolicy = policy.forSeed(boundSubMode, boundSeedRegistry, boundSeedMetadata);
        }
    }

    public void clearTargetRoundBinding(int generation) {
        finishedTargetGeneration = Math.max(finishedTargetGeneration, generation);
        if (generation == boundGeneration) {
            boundTargetPolicy = null;
            boundTargetAnchor = null;
            boundSubMode = null;
            targetRulesRevision++;
        }
    }

    public void clearTargetRoundBindings() {
        boundTargetPolicy = null;
        boundTargetAnchor = null;
        boundGeneration = -1;
        boundSubMode = null;
        finishedTargetGeneration = -1;
        resyncRequestedGeneration = -1;
        missingTargetGeneration = -1;
        missingTargetSinceNanos = 0L;
        targetRulesRevision++;
    }

    public void clearTargetRulesSync() {
        confirmedTargetPolicy = null;
        requestedTargetRules = null;
        targetRulesConnectionToken = -1L;
        requestedTargetRulesRevision = -1L;
        lastTargetSyncSequence = -1L;
        targetRulesStatus = TargetRulesStatus.UNAVAILABLE;
        clearTargetRoundBindings();
    }
    public boolean isChainActiveDisplay() {
        // 此处提供本机按键状态，HUD 另订阅 ClientPhaseProjection 组合任务阶段。
        return chainKeyPressed;
    }
}
