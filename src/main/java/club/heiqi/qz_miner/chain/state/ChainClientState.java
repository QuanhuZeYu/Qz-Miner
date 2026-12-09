package club.heiqi.qz_miner.chain.state;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

import club.heiqi.qz_miner.Config;
import club.heiqi.qz_miner.chain.mode.ChainMode;
import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import club.heiqi.qz_miner.config.CommittedSnapshot;
import club.heiqi.qz_miner.objectgroup.ObjectGroupRuleSet;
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
    private volatile ObjectGroupRuleSet serverObjectGroups = ObjectGroupRuleSet.EMPTY;
    private volatile long serverObjectGroupRevision;
    private volatile boolean objectGroupSyncAccepted;
    private volatile long latestObjectGroupRequestedRevision = -1L;
    private volatile long lastObjectGroupRequestedRevision = -1L;
    private volatile long lastObjectGroupAuthoritativeRevision = -1L;
    private volatile boolean hasObjectGroupSyncResult;
    private volatile boolean lastObjectGroupResultAccepted;
    private static final int MAX_PENDING_OBJECT_GROUP_REQUESTS = 8;
    private long objectGroupConnectionToken = -1L;
    private final Map<Long, ObjectGroupRequest> pendingObjectGroupRequests =
            new LinkedHashMap<Long, ObjectGroupRequest>();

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

    public ObjectGroupRuleSet getServerObjectGroups() {
        return serverObjectGroups;
    }

    public long getServerObjectGroupRevision() {
        return serverObjectGroupRevision;
    }

    public boolean isObjectGroupSyncAccepted() {
        // 已确认旧快照仍供在途任务持有；新预览只在最新提交获确认后使用扩展。
        return objectGroupSyncAccepted
                && lastObjectGroupRequestedRevision >= latestObjectGroupRequestedRevision;
    }

    /**
     * 开始一个连接级对象组提交序列。
     *
     * <p>重连可能复用同一个本地配置 epoch，因此必须清空上一连接的结果排序水位；旧连接
     * 包本身仍由 {@code ClientConnectionLifecycle} identity gate 丢弃。</p>
     *
     * @param connectionToken 不可复用的连接代际
     * @param committed 同一次 Authority 提交的完整不可变快照
     */
    public void beginObjectGroupSync(long connectionToken, CommittedSnapshot committed) {
        if (connectionToken <= 0L || committed == null) {
            return;
        }
        objectGroupConnectionToken = connectionToken;
        pendingObjectGroupRequests.clear();
        latestObjectGroupRequestedRevision = -1L;
        lastObjectGroupRequestedRevision = -1L;
        lastObjectGroupAuthoritativeRevision = -1L;
        hasObjectGroupSyncResult = false;
        lastObjectGroupResultAccepted = false;
        serverObjectGroups = ObjectGroupRuleSet.EMPTY;
        serverObjectGroupRevision = 0L;
        objectGroupSyncAccepted = false;
        registerObjectGroupRequest(connectionToken, committed);
    }

    /** 保存待确认请求的完整快照；只保留最近的有界数量。 */
    public void registerObjectGroupRequest(long connectionToken, CommittedSnapshot committed) {
        if (connectionToken <= 0L || committed == null || connectionToken != objectGroupConnectionToken) {
            return;
        }
        latestObjectGroupRequestedRevision = Math.max(latestObjectGroupRequestedRevision, committed.epoch);
        pendingObjectGroupRequests.put(committed.epoch,
                new ObjectGroupRequest(connectionToken, committed));
        while (pendingObjectGroupRequests.size() > MAX_PENDING_OBJECT_GROUP_REQUESTS) {
            Iterator<Long> iterator = pendingObjectGroupRequests.keySet().iterator();
            iterator.next();
            iterator.remove();
        }
    }

    /**
     * 在客户端主线程应用对象组确认。
     *
     * <p>结果只接受当前本地提交 epoch，并按
     * {@code (requestedRevision, authoritativeRevision, accepted)} 严格递增；同一
     * authoritative revision 上 accepted 胜过 rejected。这样 rev5 成功后迟到旧拒绝不会
     * 反转状态；若拒绝先到，随后 authoritative revision 更高的成功仍可确认。</p>
     *
     * @return 是否实际发布了新结果
     */
    public boolean applyObjectGroupSyncResult(
            long connectionToken, long requestedRevision, long authoritativeRevision,
            boolean accepted, int groupCount) {
        if (connectionToken <= 0L || requestedRevision < 0L || authoritativeRevision < 0L
                || groupCount < 0 || groupCount > ObjectGroupRuleSet.MAX_GROUPS
                || connectionToken != objectGroupConnectionToken) {
            return false;
        }
        ObjectGroupRequest request = pendingObjectGroupRequests.get(requestedRevision);
        if (request == null || request.connectionToken != connectionToken
                || request.committed.epoch != requestedRevision) {
            return false;
        }
        if (accepted && (authoritativeRevision != requestedRevision
                || request.committed.snapshot.objectGroups.groups().size() != groupCount)) {
            return false;
        }
        if (hasObjectGroupSyncResult && !isStrictlyNewerResult(
                requestedRevision, authoritativeRevision, accepted)) {
            return false;
        }

        lastObjectGroupRequestedRevision = requestedRevision;
        lastObjectGroupAuthoritativeRevision = authoritativeRevision;
        lastObjectGroupResultAccepted = accepted;
        hasObjectGroupSyncResult = true;
        serverObjectGroupRevision = authoritativeRevision;
        objectGroupSyncAccepted = accepted;
        if (accepted) {
            serverObjectGroups = request.committed.snapshot.objectGroups;
        }
        pendingObjectGroupRequests.remove(requestedRevision);
        return true;
    }

    /** 连接清理时释放 pending 请求与结果水位，按连接代际隔离 ACK。 */
    public void clearObjectGroupSyncPending() {
        pendingObjectGroupRequests.clear();
        objectGroupConnectionToken = -1L;
        hasObjectGroupSyncResult = false;
        latestObjectGroupRequestedRevision = -1L;
        lastObjectGroupRequestedRevision = -1L;
        lastObjectGroupAuthoritativeRevision = -1L;
        lastObjectGroupResultAccepted = false;
        serverObjectGroups = ObjectGroupRuleSet.EMPTY;
        serverObjectGroupRevision = 0L;
        objectGroupSyncAccepted = false;
    }

    private static final class ObjectGroupRequest {
        private final long connectionToken;
        private final CommittedSnapshot committed;

        private ObjectGroupRequest(long connectionToken, CommittedSnapshot committed) {
            this.connectionToken = connectionToken;
            this.committed = committed;
        }
    }

    private boolean isStrictlyNewerResult(long requestedRevision, long authoritativeRevision,
            boolean accepted) {
        if (requestedRevision != lastObjectGroupRequestedRevision) {
            return requestedRevision > lastObjectGroupRequestedRevision;
        }
        if (authoritativeRevision != lastObjectGroupAuthoritativeRevision) {
            return authoritativeRevision > lastObjectGroupAuthoritativeRevision;
        }
        return accepted && !lastObjectGroupResultAccepted;
    }

    public boolean isChainActiveDisplay() {
        // 此处提供本机按键状态，HUD 另订阅 ClientPhaseProjection 组合任务阶段。
        return chainKeyPressed;
    }
}
