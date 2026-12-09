package club.heiqi.qz_miner.toolswap.server;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.chain.eventbus.ChainEventBus;
import club.heiqi.qz_miner.chain.eventbus.ChainTickSource;
import club.heiqi.qz_miner.chain.eventbus.event.LifecycleCleanup;
import club.heiqi.qz_miner.chain.eventbus.event.PlanCancelled;
import club.heiqi.qz_miner.chain.eventbus.event.PlanStarted;
import club.heiqi.qz_miner.chain.eventbus.event.WatchdogTimeout;
import club.heiqi.qz_miner.chain.planner.ChainTarget;
import club.heiqi.qz_miner.config.CommittedSnapshot;
import club.heiqi.qz_miner.toolswap.AutoToolUsabilityPolicy;
import club.heiqi.qz_miner.toolswap.MiningToolMode;
import club.heiqi.qz_miner.toolswap.MiningToolPolicy;
import club.heiqi.qz_miner.toolswap.ToolCandidate;
import club.heiqi.qz_miner.toolswap.ToolSelector;
import club.heiqi.qz_miner.toolswap.protocol.AutoToolSwapProtocol;
import club.heiqi.qz_miner.toolswap.protocol.AutoToolSwapStackState;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.ChatComponentTranslation;

/**
 * 普通 CHAIN/AREA 的服务端本地批量自动工具服务。
 *
 * <p>本类独占 physical ledger 与库存写权，wire round、客户端投影与连锁阶段消费执行结果。
 * 所有入口在服务端主线程调用，同步用于串行化重复生命周期入口。</p>
 */
public final class AutoToolSwapServerBatchService {

    /** 单目标本地决策；正常热路不存在网络 WAIT。 */
    public enum PrepareResult { PROCEED, SKIP_TARGET, STOP }

    /** 一次 ordinary batch 的终局。 */
    public enum BatchOutcome { CONTINUE, FINISHED, STOPPED }

    /** 统一恢复入口的固定原因。 */
    public enum CloseCause {
        NATURAL_FINISH,
        KEY_RELEASE,
        PLAN_CANCELLED,
        ORDINARY_STOP,
        WATCHDOG_TIMEOUT,
        LIFECYCLE_CLEANUP,
        LOGOUT,
        RESPAWN,
        DIMENSION_CHANGE,
        CLONE,
        SERVER_STOP
    }

    /** finalizer 按实际 physical layout 区分恢复、冲突与不可用。 */
    public enum FinalizationStatus {
        NO_SESSION,
        NO_LEDGER,
        RESTORED,
        RESTORED_AFTER_EXCEPTION,
        ALREADY_RESTORED,
        CONFLICT,
        ENDPOINT_UNAVAILABLE,
        MUTATION_NOT_APPLIED,
        MUTATION_UNKNOWN
    }

    /** 候选读取边界的结果。 */
    public enum ScanStatus { READY, TARGET_INVALID, INVENTORY_UNSAFE, BYPASS }

    /** mutation 抛错后按已知 pre/post image 分类，结果决定后续恢复动作。 */
    enum MutationExceptionImage { PRE_IMAGE, POST_IMAGE, UNKNOWN }

    /** 服务端实时候选读取边界。 */
    public interface CandidateSource {
        CandidateScan scan(Object endpoint, ChainTarget target, List<ToolSelector> selectors);

        /** 生产适配只读绑定手；默认实现保留已有纯值边界的调用兼容。 */
        default CandidateScan inspectHand(Object endpoint, ChainTarget target) {
            return scan(endpoint, target, Collections.<ToolSelector>emptyList());
        }

        /** 补位只需当前槽的白名单身份；未知适配不接纳新实例。 */
        default ToolCandidate inspectIdentity(Object endpoint, int slot) {
            return null;
        }

        /** 只读取本轮原工具所在槽，避免为恢复原工具遍历全背包。 */
        default CandidateSnapshot inspectSlot(Object endpoint, ChainTarget target, int slot) {
            CandidateScan scan = scan(endpoint, target, Collections.<ToolSelector>emptyList());
            if (scan != null && scan.status() == ScanStatus.READY) {
                for (CandidateSnapshot candidate : scan.candidates()) {
                    if (candidate.slot() == slot) {
                        return candidate;
                    }
                }
            }
            return null;
        }

        /** 玩家池先限定授权集合，服务器 priority 仅在集合内排序。 */
        default CandidateScan scan(Object endpoint, ChainTarget target, MiningToolPolicy toolPolicy,
                List<ToolSelector> priorities) {
            CandidateScan scan = scan(endpoint, target, priorities);
            if (scan == null || scan.status() != ScanStatus.READY) {
                return scan;
            }
            List<CandidateSnapshot> allowed = new ArrayList<CandidateSnapshot>();
            boolean available = false;
            for (CandidateSnapshot candidate : scan.candidates()) {
                if (toolPolicy.allowsInventoryTool(candidate.candidate())) {
                    available |= AutoToolUsabilityPolicy.hasDurabilityReserve(
                            candidate.stackState().remainingDurability());
                    if (candidate.candidate().isEligibleForSwap()) {
                        allowed.add(candidate);
                    }
                }
            }
            return CandidateScan.ready(scan.worldIdentity(), scan.dimension(), scan.anchorSlot(),
                    scan.targetIdentity(), scan.anchorState(), scan.handEligible(), allowed, available);
        }

        boolean targetStillMatches(Object endpoint, ChainTarget target, TargetIdentity identity);

        boolean canHarvest(Object endpoint, ChainTarget target);

        /** 空规划收口只检查显式工具池的寿命，不读取目标或执行库存换位。 */
        default boolean hasAuthorizedToolWithLifetime(Object endpoint, MiningToolPolicy toolPolicy) {
            throw new UnsupportedOperationException("targetless tool lifetime scan is not implemented");
        }
    }

    /** 只有通过 token 与 live identity gate 后才可创建的库存端口。 */
    public interface InventoryFactory {
        AutoToolSwapInventoryPort create(Object endpoint);
    }

    /** 单个有序候选的纯值快照。 */
    public static final class CandidateSnapshot {
        private final ToolCandidate candidate;
        private final AutoToolSwapStackState stackState;

        public CandidateSnapshot(ToolCandidate candidate, AutoToolSwapStackState stackState) {
            if (candidate == null || stackState == null || stackState.isEmpty()
                    || candidate.slot() < AutoToolSwapProtocol.INVENTORY_FIRST_SLOT
                    || candidate.slot() > AutoToolSwapProtocol.INVENTORY_LAST_SLOT) {
                throw new IllegalArgumentException("candidate snapshot must contain one occupied inventory slot");
            }
            this.candidate = candidate;
            this.stackState = stackState;
        }

        public int slot() { return candidate.slot(); }
        public ToolCandidate candidate() { return candidate; }
        public AutoToolSwapStackState stackState() { return stackState; }
    }

    /** 不含坐标对象或 Minecraft 可变类型的实时目标身份。 */
    public static final class TargetIdentity {
        private final int blockId;
        private final int metadata;

        public TargetIdentity(int blockId, int metadata) {
            if (blockId <= 0 || metadata < 0) {
                throw new IllegalArgumentException("target identity must be a present block and non-negative meta");
            }
            this.blockId = blockId;
            this.metadata = metadata;
        }

        public int blockId() { return blockId; }
        public int metadata() { return metadata; }

        public boolean sameTarget(TargetIdentity other) {
            return other != null && blockId == other.blockId && metadata == other.metadata;
        }
    }

    /** 一次服务端主线程候选扫描的不可变结果。 */
    public static final class CandidateScan {
        private final ScanStatus status;
        private final Object worldIdentity;
        private final int dimension;
        private final int anchorSlot;
        private final TargetIdentity targetIdentity;
        private final AutoToolSwapStackState anchorState;
        private final boolean handEligible;
        private final List<CandidateSnapshot> candidates;
        private final boolean authorizedToolAvailable;

        private CandidateScan(ScanStatus status, Object worldIdentity, int dimension, int anchorSlot,
                TargetIdentity targetIdentity, AutoToolSwapStackState anchorState, boolean handEligible,
                List<CandidateSnapshot> candidates, boolean authorizedToolAvailable) {
            if (status == null) throw new IllegalArgumentException("scan status must not be null");
            this.status = status;
            this.worldIdentity = worldIdentity;
            this.dimension = dimension;
            this.anchorSlot = anchorSlot;
            this.targetIdentity = targetIdentity;
            this.anchorState = anchorState;
            this.handEligible = handEligible;
            this.authorizedToolAvailable = authorizedToolAvailable;
            this.candidates = Collections.unmodifiableList(new ArrayList<CandidateSnapshot>(
                    candidates == null ? Collections.<CandidateSnapshot>emptyList() : candidates));
        }

        public static CandidateScan ready(Object worldIdentity, int dimension, int anchorSlot,
                TargetIdentity targetIdentity, AutoToolSwapStackState anchorState, boolean handEligible,
                List<CandidateSnapshot> candidates) {
            boolean available = false;
            if (candidates != null) {
                for (CandidateSnapshot candidate : candidates) {
                    available |= candidate != null && AutoToolUsabilityPolicy.hasDurabilityReserve(
                            candidate.stackState().remainingDurability());
                }
            }
            return ready(worldIdentity, dimension, anchorSlot, targetIdentity, anchorState,
                    handEligible, candidates, available);
        }

        public static CandidateScan ready(Object worldIdentity, int dimension, int anchorSlot,
                TargetIdentity targetIdentity, AutoToolSwapStackState anchorState, boolean handEligible,
                List<CandidateSnapshot> candidates, boolean authorizedToolAvailable) {
            if (worldIdentity == null || !AutoToolSwapProtocol.isHotbarSlot(anchorSlot)
                    || targetIdentity == null || anchorState == null) {
                throw new IllegalArgumentException("ready scan must contain complete live identity");
            }
            return new CandidateScan(ScanStatus.READY, worldIdentity, dimension, anchorSlot,
                    targetIdentity, anchorState, handEligible, candidates, authorizedToolAvailable);
        }

        public static CandidateScan classified(ScanStatus status, Object worldIdentity,
                int dimension, int anchorSlot) {
            if (status == ScanStatus.READY) throw new IllegalArgumentException("READY requires ready factory");
            return new CandidateScan(status, worldIdentity, dimension, anchorSlot, null, null,
                    false, Collections.<CandidateSnapshot>emptyList(), false);
        }

        public ScanStatus status() { return status; }
        public Object worldIdentity() { return worldIdentity; }
        public int dimension() { return dimension; }
        public int anchorSlot() { return anchorSlot; }
        public TargetIdentity targetIdentity() { return targetIdentity; }
        public AutoToolSwapStackState anchorState() { return anchorState; }
        public boolean handEligible() { return handEligible; }
        public List<CandidateSnapshot> candidates() { return candidates; }
        public boolean authorizedToolAvailable() { return authorizedToolAvailable; }
    }

    /** begin 时冻结的执行身份。 */
    public static final class BatchContext {
        private final UUID playerId;
        private final Object endpoint;
        private final Object worldIdentity;
        private final int dimension;
        private final int generation;
        private final long serverRoundId;
        private final int anchorSlot;

        public BatchContext(UUID playerId, Object endpoint, Object worldIdentity, int dimension,
                int generation, long serverRoundId, int anchorSlot) {
            if (playerId == null || endpoint == null || worldIdentity == null || generation < 0
                    || serverRoundId < AutoToolSwapProtocol.NO_SERVER_ROUND_ID
                    || !AutoToolSwapProtocol.isHotbarSlot(anchorSlot)) {
                throw new IllegalArgumentException("batch context contains an invalid execution identity");
            }
            this.playerId = playerId;
            this.endpoint = endpoint;
            this.worldIdentity = worldIdentity;
            this.dimension = dimension;
            this.generation = generation;
            this.serverRoundId = serverRoundId;
            this.anchorSlot = anchorSlot;
        }
    }

    /** 每个 ordinary batch 的不可变 mutation token。 */
    public static final class BatchToken {
        private final UUID playerId;
        private final long ownerEpoch;
        private final long batchEpoch;
        private final long serverTick;

        private BatchToken(UUID playerId, long ownerEpoch, long batchEpoch, long serverTick) {
            this.playerId = playerId;
            this.ownerEpoch = ownerEpoch;
            this.batchEpoch = batchEpoch;
            this.serverTick = serverTick;
        }

        public UUID playerId() { return playerId; }
        public long ownerEpoch() { return ownerEpoch; }
        public long serverTick() { return serverTick; }
    }

    /** batch 尾处理结果；terminal completion 不因可见性失败无限阻塞。 */
    public static final class BatchEndResult {
        private final boolean accepted;
        private final boolean completionReleased;
        private final FinalizationResult finalization;

        private BatchEndResult(boolean accepted, boolean completionReleased,
                FinalizationResult finalization) {
            this.accepted = accepted;
            this.completionReleased = completionReleased;
            this.finalization = finalization;
        }

        public boolean accepted() { return accepted; }
        public boolean completionReleased() { return completionReleased; }
        public FinalizationResult finalization() { return finalization; }
    }

    /** finalizer 的不可变结果。 */
    public static final class FinalizationResult {
        private final long ownerEpoch;
        private final FinalizationStatus status;
        private final CloseCause cause;
        private final boolean publicationAttempted;
        private final boolean publicationSucceeded;

        private FinalizationResult(long ownerEpoch, FinalizationStatus status, CloseCause cause,
                boolean publicationAttempted, boolean publicationSucceeded) {
            this.ownerEpoch = ownerEpoch;
            this.status = status;
            this.cause = cause;
            this.publicationAttempted = publicationAttempted;
            this.publicationSucceeded = publicationSucceeded;
        }

        public long ownerEpoch() { return ownerEpoch; }
        public FinalizationStatus status() { return status; }
        public CloseCause cause() { return cause; }
        public boolean publicationAttempted() { return publicationAttempted; }
        public boolean publicationSucceeded() { return publicationSucceeded; }
    }

    /** flush 的纯值计数，便于 server tick 与测试观察。 */
    public static final class PublicationSummary {
        private final int attempted;
        private final int succeeded;

        private PublicationSummary(int attempted, int succeeded) {
            this.attempted = attempted;
            this.succeeded = succeeded;
        }

        public int attempted() { return attempted; }
        public int succeeded() { return succeeded; }
    }

    /** 玩家当前 local owner 的只读快照。 */
    public static final class LocalSessionSnapshot {
        private final long ownerEpoch;
        private final long policyEpoch;
        private final long serverRoundId;
        private final int generation;
        private final int anchorSlot;
        private final boolean ledgerPresent;
        private final int carrierSlot;
        private final boolean recoveryOnly;
        private final boolean visibilityDirty;
        private final long lastPublicationAttemptTick;

        private LocalSessionSnapshot(long ownerEpoch, long policyEpoch, long serverRoundId,
                int generation, int anchorSlot, boolean ledgerPresent, int carrierSlot,
                boolean recoveryOnly, boolean visibilityDirty, long lastPublicationAttemptTick) {
            this.ownerEpoch = ownerEpoch;
            this.policyEpoch = policyEpoch;
            this.serverRoundId = serverRoundId;
            this.generation = generation;
            this.anchorSlot = anchorSlot;
            this.ledgerPresent = ledgerPresent;
            this.carrierSlot = carrierSlot;
            this.recoveryOnly = recoveryOnly;
            this.visibilityDirty = visibilityDirty;
            this.lastPublicationAttemptTick = lastPublicationAttemptTick;
        }

        public long ownerEpoch() { return ownerEpoch; }
        public long policyEpoch() { return policyEpoch; }
        public long serverRoundId() { return serverRoundId; }
        public int generation() { return generation; }
        public int anchorSlot() { return anchorSlot; }
        public boolean hasLedger() { return ledgerPresent; }
        public int carrierSlot() { return carrierSlot; }
        public boolean recoveryOnly() { return recoveryOnly; }
        public boolean visibilityDirty() { return visibilityDirty; }
        public long lastPublicationAttemptTick() { return lastPublicationAttemptTick; }
    }

    private static final DiagnosticSink PRODUCTION_DIAGNOSTICS = new DiagnosticSink() {
        @Override
        public void log(String message) {
            MyMod.LOG.warn(message);
        }
    };

    interface DiagnosticSink { void log(String message); }

    private final Map<UUID, LocalSession> sessions = new HashMap<UUID, LocalSession>();
    private final Map<UUID, PendingAuthorization> pendingAuthorizations =
            new HashMap<UUID, PendingAuthorization>();
    private final Map<UUID, PublicationGate> publicationGates = new HashMap<UUID, PublicationGate>();
    private final Map<UUID, FinalizationResult> lastFinalizations =
            new HashMap<UUID, FinalizationResult>();
    private final CandidateSource candidateSource;
    private final InventoryFactory inventoryFactory;
    private final DiagnosticSink diagnosticSink;
    private Policy latestPolicy = Policy.disabled();
    private long lastOwnerEpoch;
    private long lastAuthorizationId;
    private boolean lifecycleSubscribed;

    /** 创建 Minecraft 主线程候选与库存适配。 */
    public AutoToolSwapServerBatchService() {
        this(new MinecraftAutoToolSwapCandidateSource(), new InventoryFactory() {
            @Override
            public AutoToolSwapInventoryPort create(Object endpoint) {
                return endpoint instanceof EntityPlayerMP
                        ? new MinecraftAutoToolSwapInventoryPort((EntityPlayerMP) endpoint) : null;
            }
        }, PRODUCTION_DIAGNOSTICS);
    }

    /** 可注入纯值边界的包内构造。 */
    AutoToolSwapServerBatchService(CandidateSource candidateSource, InventoryFactory inventoryFactory) {
        this(candidateSource, inventoryFactory, new DiagnosticSink() {
            @Override public void log(String message) { }
        });
    }

    AutoToolSwapServerBatchService(CandidateSource candidateSource, InventoryFactory inventoryFactory,
            DiagnosticSink diagnosticSink) {
        if (candidateSource == null || inventoryFactory == null || diagnosticSink == null) {
            throw new IllegalArgumentException("local service dependencies must not be null");
        }
        this.candidateSource = candidateSource;
        this.inventoryFactory = inventoryFactory;
        this.diagnosticSink = diagnosticSink;
    }

    /** 发布下一 local session 使用的服务器 Authority；活动 session 保留创建时策略。 */
    public synchronized void publishPolicy(CommittedSnapshot committed) {
        if (committed == null || committed.snapshot == null) return;
        publishPolicy(committed.epoch, committed.snapshot.autoToolSwapEnabled,
                committed.snapshot.autoToolPrioritySelectors);
    }

    /** 包内测试策略入口。 */
    synchronized void publishPolicy(long epoch, boolean enabled, List<ToolSelector> selectors) {
        if (epoch < 0L || epoch < latestPolicy.epoch) return;
        latestPolicy = new Policy(epoch, enabled, selectors);
    }

    /** 在状态机之前订阅取消/看门狗/生命周期恢复屏障。 */
    public synchronized void subscribeLifecycle(ChainEventBus bus) {
        if (bus == null || lifecycleSubscribed) return;
        lifecycleSubscribed = true;
        bus.subscribe(PlanStarted.class, this::bindPendingAuthorization);
        bus.subscribe(PlanCancelled.class, event -> finalizeFromEvent(event.getPlayerUUID(),
                event.getServerRoundId(), event.getGeneration(), false, CloseCause.PLAN_CANCELLED));
        bus.subscribe(WatchdogTimeout.class, event -> finalizeFromEvent(event.getPlayerUUID(),
                event.getServerRoundId(), event.getGeneration(), false, CloseCause.WATCHDOG_TIMEOUT));
        bus.subscribe(LifecycleCleanup.class, event -> finalizeFromEvent(event.getPlayerUUID(),
                event.getServerRoundId(), event.getGeneration(), event.isForced(),
                CloseCause.LIFECYCLE_CLEANUP));
    }

    /** 注册 server tick END 的统一 publication flush。 */
    public void bootstrap() {
        FMLCommonHandler.instance().bus().register(this);
    }

    /** 每 tick END 对每玩家至多尝试一次完整 window 0 publication。 */
    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event != null && event.phase == TickEvent.Phase.END) {
            flushPublications(Math.max(0L, ChainTickSource.currentServerTick()));
        }
    }

    /** 动作窗口只认同 tick 的首个捕获，避免后续观测抢占尚未 drain 的首个动作。 */
    public long captureAuthorization(EntityPlayerMP player, MiningToolPolicy toolPolicy, long serverTick) {
        BatchContext context = playerContext(player, 0L, 0);
        return captureAuthorization(context, toolPolicy, serverTick);
    }

    /** 主线程纯值边界入口；真实栈实例仅保存在本服务。 */
    public synchronized long captureAuthorization(BatchContext context, MiningToolPolicy toolPolicy,
            long serverTick) {
        if (context == null || serverTick < 0L || sessions.containsKey(context.playerId)) {
            return 0L;
        }
        PendingAuthorization previous = pendingAuthorizations.get(context.playerId);
        if (previous != null && (previous.bound || serverTick <= previous.capturedTick)) {
            return 0L;
        }
        pendingAuthorizations.remove(context.playerId);
        if (lastAuthorizationId == Long.MAX_VALUE) {
            return 0L;
        }
        long authorizationId = ++lastAuthorizationId;
        PendingAuthorization authorization = capture(context, toolPolicy, serverTick, authorizationId);
        if (authorization == null) {
            return 0L;
        }
        pendingAuthorizations.put(context.playerId, authorization);
        return authorizationId;
    }

    /** 观测被拒绝或丢弃时仅释放其自身捕获，旧事件不能删除较新的授权。 */
    public synchronized void discardAuthorization(UUID playerId, long authorizationId) {
        PendingAuthorization pending = pendingAuthorizations.get(playerId);
        if (authorizationId > 0L && pending != null && pending.id == authorizationId) {
            pendingAuthorizations.remove(playerId);
        }
    }

    /** 空规划收口的只读健康检查；不创建 session，不借用或写入库存。 */
    public synchronized PrepareResult checkAuthorizationHealth(EntityPlayerMP player, long serverRoundId,
            int generation, long serverTick, long authorizationId) {
        if (player == null || authorizationId <= 0L || serverTick < 0L) {
            return PrepareResult.STOP;
        }
        UUID playerId = player.getUniqueID();
        LocalSession session = sessions.get(playerId);
        PendingAuthorization pending = pendingAuthorizations.get(playerId);
        if (session != null) {
            if (session.authorizationId != authorizationId || session.serverRoundId != serverRoundId
                    || session.generation != generation) {
                return PrepareResult.STOP;
            }
            if (session.recoveryOnly || session.finalizing) {
                return stopAuthorizationHealth(session, null, "tool_changed");
            }
        } else {
            if (pending == null || pending.id != authorizationId || !pending.bound
                    || pending.serverRoundId != serverRoundId || pending.generation != generation
                    || serverTick < pending.capturedTick) {
                return PrepareResult.STOP;
            }
            if (pending.stopNotified) {
                return PrepareResult.STOP;
            }
        }
        Object endpoint = session == null ? pending.endpoint : session.endpoint;
        Object world = session == null ? pending.worldIdentity : session.worldIdentity;
        int dimension = session == null ? pending.dimension : session.dimension;
        int anchorSlot = session == null ? pending.anchorSlot : session.anchorSlot;
        MiningToolPolicy policy = session == null ? pending.toolPolicy : session.toolPolicy;
        try {
            AutoToolSwapInventoryPort inventory = inventoryFactory.create(player);
            if (!healthEndpointMatches(player, endpoint, world, dimension, anchorSlot, inventory)) {
                return stopAuthorizationHealth(session, pending, "tool_changed");
            }
            if (inventory.isCreativeMode()) {
                return PrepareResult.PROCEED;
            }
            if (!healthBindingMatches(session, pending, inventory)) {
                return stopAuthorizationHealth(session, pending, "tool_changed");
            }
            AutoToolSwapStackState hand = read(inventory, anchorSlot);
            boolean initialEmpty = session == null ? pending.initialHandEmpty
                    : session.initialHandEmpty && session.ledger == null;
            if (hasLifetime(hand) || (initialEmpty && hand != null && hand.isEmpty())) {
                return PrepareResult.PROCEED;
            }
            if (session != null && session.ledger != null
                    && hasLifetime(read(inventory, session.ledger.carrierSlot))) {
                return PrepareResult.PROCEED;
            }
            if (policy.mode() != MiningToolMode.TOOL_POOL) {
                return stopAuthorizationHealth(session, pending, "tools_exhausted");
            }
            boolean available = candidateSource.hasAuthorizedToolWithLifetime(player, policy);
            if (!healthEndpointMatches(player, endpoint, world, dimension, anchorSlot, inventory)
                    || !healthBindingMatches(session, pending, inventory)) {
                return stopAuthorizationHealth(session, pending, "tool_changed");
            }
            return available ? PrepareResult.PROCEED
                    : stopAuthorizationHealth(session, pending, "tools_exhausted");
        } catch (RuntimeException | LinkageError failure) {
            return stopAuthorizationHealth(session, pending, "tool_changed");
        }
    }

    private static boolean healthEndpointMatches(EntityPlayerMP player, Object endpoint, Object world,
            int dimension, int anchorSlot, AutoToolSwapInventoryPort inventory) {
        return player == endpoint && player.worldObj == world && player.dimension == dimension
                && player.inventory != null && inventory != null && inventory.isPlayerAlive()
                && inventory.selectedHotbarSlot() == anchorSlot;
    }

    private boolean healthBindingMatches(LocalSession session, PendingAuthorization pending,
            AutoToolSwapInventoryPort inventory) {
        if (session != null) {
            return bindingStillMatches(session, inventory);
        }
        HandBinding binding = matchingHandBinding(pending.endpoint, pending.toolPolicy,
                pending.anchorSlot, pending.handBinding, inventory);
        if (binding == null) {
            return false;
        }
        pending.handBinding = binding;
        return true;
    }

    private PrepareResult stopAuthorizationHealth(LocalSession session, PendingAuthorization pending,
            String reason) {
        if (session != null) {
            return stop(session, reason);
        }
        if (!pending.stopNotified) {
            pending.stopNotified = true;
            notifyToolStop(pending.endpoint, reason);
        }
        return PrepareResult.STOP;
    }

    /** 原入口安全缺省：仅绑定此刻手持，不授权背包工具。 */
    public BatchToken beginOrdinaryBatch(EntityPlayerMP player, long serverRoundId,
            int generation, long serverTick) {
        return beginOrdinaryBatch(playerContext(player, serverRoundId, generation), serverTick);
    }

    /** 生产入口必须携带原动作窗口签发的正数授权 id。 */
    public BatchToken beginOrdinaryBatch(EntityPlayerMP player, long serverRoundId,
            int generation, long serverTick, long authorizationId) {
        return beginOrdinaryBatch(playerContext(player, serverRoundId, generation), serverTick, authorizationId);
    }

    public synchronized BatchToken beginOrdinaryBatch(BatchContext context, long serverTick) {
        if (context == null || serverTick < 0L) {
            return null;
        }
        LocalSession session = sessions.get(context.playerId);
        if (session == null) {
            if (pendingAuthorizations.containsKey(context.playerId) || lastOwnerEpoch == Long.MAX_VALUE) {
                return null;
            }
            PendingAuthorization safeDefault = capture(context, MiningToolPolicy.heldOnly(), serverTick, 0L);
            if (safeDefault == null) {
                return null;
            }
            session = new LocalSession(++lastOwnerEpoch, context, safeDefault);
            sessions.put(context.playerId, session);
            lastFinalizations.remove(context.playerId);
        }
        return session.authorizationId == 0L ? issueBatchToken(session, context, serverTick) : null;
    }

    public synchronized BatchToken beginOrdinaryBatch(BatchContext context, long serverTick,
            long authorizationId) {
        if (context == null || serverTick < 0L || authorizationId <= 0L) {
            return null;
        }
        LocalSession session = sessions.get(context.playerId);
        if (session == null) {
            PendingAuthorization pending = pendingAuthorizations.get(context.playerId);
            if (pending == null || pending.id != authorizationId || !pending.matches(context)
                    || serverTick < pending.capturedTick || lastOwnerEpoch == Long.MAX_VALUE) {
                return null;
            }
            pendingAuthorizations.remove(context.playerId);
            session = new LocalSession(++lastOwnerEpoch, context, pending);
            sessions.put(context.playerId, session);
            lastFinalizations.remove(context.playerId);
        }
        return session.authorizationId == authorizationId ? issueBatchToken(session, context, serverTick) : null;
    }

    private BatchToken issueBatchToken(LocalSession session, BatchContext context, long serverTick) {
        if (!session.matches(context) || session.recoveryOnly || session.finalizing
                || session.lastBatchEpoch == Long.MAX_VALUE) {
            return null;
        }
        session.lastBatchEpoch++;
        session.activeBatchEpoch = session.lastBatchEpoch;
        session.activeBatchTick = serverTick;
        return new BatchToken(context.playerId, session.ownerEpoch, session.activeBatchEpoch, serverTick);
    }

    private PendingAuthorization capture(BatchContext context, MiningToolPolicy toolPolicy,
            long serverTick, long authorizationId) {
        try {
            AutoToolSwapInventoryPort inventory = inventoryFactory.create(context.endpoint);
            if (inventory == null || !inventory.isPlayerAlive()
                    || inventory.selectedHotbarSlot() != context.anchorSlot) {
                return null;
            }
            AutoToolSwapStackState hand = inventory.readInventorySlot(context.anchorSlot);
            Object identity = inventory.readStackIdentity(context.anchorSlot);
            if (hand == null || (hand.isEmpty() ? identity != null : identity == null)) {
                return null;
            }
            MiningToolPolicy effective = (toolPolicy == null ? MiningToolPolicy.heldOnly() : toolPolicy)
                    .restrictToServer(latestPolicy.enabled);
            return new PendingAuthorization(authorizationId, serverTick, context, latestPolicy,
                    effective, identity, hand.isEmpty(), stackType(hand));
        } catch (RuntimeException | LinkageError failure) {
            return null;
        }
    }

    private static BatchContext playerContext(EntityPlayerMP player, long serverRoundId, int generation) {
        if (player == null || player.worldObj == null || player.inventory == null
                || !AutoToolSwapProtocol.isHotbarSlot(player.inventory.currentItem)) {
            return null;
        }
        return new BatchContext(player.getUniqueID(), player, player.worldObj, player.dimension,
                generation, serverRoundId, player.inventory.currentItem);
    }


    /** 每目标先验证绑定实例，当前手适用时不读取工具池。 */
    public synchronized PrepareResult prepareTarget(BatchToken token, ChainTarget target, long serverTick) {
        LocalSession session = matchingActiveSession(token, serverTick);
        if (session == null) {
            return PrepareResult.STOP;
        }
        if (session.recoveryOnly) {
            return stop(session, "tool_changed");
        }
        AutoToolSwapInventoryPort inventory = createBoundInventory(session);
        if (inventory == null || !bindingStillMatches(session, inventory)) {
            return stop(session, "tool_changed");
        }
        if (target == null) {
            return PrepareResult.SKIP_TARGET;
        }
        if (inventory.isCreativeMode()) {
            return harvestAuthority(session, target);
        }
        CandidateScan hand;
        try {
            hand = candidateSource.inspectHand(session.endpoint, target);
        } catch (RuntimeException | LinkageError failure) {
            return PrepareResult.SKIP_TARGET;
        }
        PrepareResult classified = classifyScan(session, hand);
        if (classified != null) {
            return classified;
        }
        boolean emptyStart = session.initialHandEmpty && session.ledger == null;
        if (hand.handEligible() && (!hand.anchorState().isEmpty() || emptyStart)) {
            return harvestAuthority(session, target);
        }
        if (hasLifetime(hand.anchorState())) {
            // 主线程权威保留 HarvestCheck 等扩展；静态能力门不能提前否定正常手持。
            PrepareResult authority = harvestAuthority(session, target);
            if (authority != PrepareResult.SKIP_TARGET) {
                return authority;
            }
        }
        boolean available = hasLifetime(hand.anchorState()) || (emptyStart && hand.anchorState().isEmpty());
        if (session.ledger != null) {
            AutoToolSwapStackState original = read(inventory, session.ledger.carrierSlot);
            available |= hasLifetime(original);
            if (hasLifetime(original)) {
                try {
                    CandidateSnapshot candidate = candidateSource.inspectSlot(
                            session.endpoint, target, session.ledger.carrierSlot);
                    if (candidate != null && candidate.candidate().isEligibleForSwap()) {
                        PrepareResult restored = restoreSegment(session, hand.targetIdentity(), target);
                        return restored == PrepareResult.PROCEED ? harvestAuthority(session, target) : restored;
                    }
                } catch (RuntimeException | LinkageError failure) {
                    return PrepareResult.SKIP_TARGET;
                }
            }
        }
        if (session.toolPolicy.mode() != MiningToolMode.TOOL_POOL) {
            return available ? PrepareResult.SKIP_TARGET : stop(session, "tools_exhausted");
        }
        CandidateScan pool;
        try {
            pool = candidateSource.scan(session.endpoint, target, session.toolPolicy, session.policy.selectors);
        } catch (RuntimeException | LinkageError failure) {
            return PrepareResult.SKIP_TARGET;
        }
        classified = classifyScan(session, pool);
        if (classified != null) {
            return classified;
        }
        if (!bindingStillMatches(session, inventory)) {
            return stop(session, "tool_changed");
        }
        CandidateSnapshot selected = null;
        for (CandidateSnapshot candidate : pool.candidates()) {
            if (session.toolPolicy.allowsInventoryTool(candidate.candidate())
                    && candidate.candidate().isEligibleForSwap()) {
                selected = candidate;
                break;
            }
        }
        if (selected == null) {
            return available || pool.authorizedToolAvailable()
                    ? PrepareResult.SKIP_TARGET : stop(session, "tools_exhausted");
        }
        if (session.ledger != null && selected.slot() == session.ledger.carrierSlot) {
            PrepareResult restored = restoreSegment(session, pool.targetIdentity(), target);
            return restored == PrepareResult.PROCEED ? harvestAuthority(session, target) : restored;
        }
        PrepareResult mutation = session.ledger == null
                ? firstSwap(session, pool, selected, target)
                : rotateBorrowedTool(session, pool, selected, target);
        return mutation == PrepareResult.PROCEED ? harvestAuthority(session, target) : mutation;
    }

    private PrepareResult classifyScan(LocalSession session, CandidateScan scan) {
        if (scan == null || scan.worldIdentity() != session.worldIdentity
                || scan.dimension() != session.dimension || scan.anchorSlot() != session.anchorSlot
                || scan.status() == ScanStatus.INVENTORY_UNSAFE) {
            return stop(session, "tool_changed");
        }
        if (scan.status() == ScanStatus.TARGET_INVALID) {
            return PrepareResult.SKIP_TARGET;
        }
        return scan.status() == ScanStatus.BYPASS ? PrepareResult.SKIP_TARGET : null;
    }

    private PrepareResult stop(LocalSession session, String reason) {
        session.recoveryOnly = true;
        if (!session.stopNotified) {
            session.stopNotified = true;
            diagnose("tool-stop", session, reason);
            notifyToolStop(session.endpoint, reason);
        }
        return PrepareResult.STOP;
    }

    private static void notifyToolStop(Object endpoint, String reason) {
        if (endpoint instanceof EntityPlayerMP) {
            try {
                ((EntityPlayerMP) endpoint).addChatMessage(
                        new ChatComponentTranslation("qz_miner.toolswap.stop." + reason));
            } catch (RuntimeException | LinkageError ignored) {
            }
        }
    }

    private static boolean hasLifetime(AutoToolSwapStackState state) {
        return state != null && !state.isEmpty()
                && AutoToolUsabilityPolicy.hasDurabilityReserve(state.remainingDurability());
    }


    /** batch 结束；terminal 路径先恢复并尝试最终 publication，再释放连锁 completion。 */
    public synchronized BatchEndResult endOrdinaryBatch(BatchToken token, BatchOutcome outcome,
            long serverTick) {
        LocalSession session = matchingActiveSession(token, serverTick);
        if (session == null || outcome == null) return new BatchEndResult(false, false, null);
        session.activeBatchEpoch = 0L;
        if (outcome == BatchOutcome.CONTINUE) {
            return new BatchEndResult(true, false, null);
        }
        CloseCause cause = outcome == BatchOutcome.FINISHED
                ? CloseCause.NATURAL_FINISH : CloseCause.ORDINARY_STOP;
        FinalizationResult result = finalizeSession(session, session.endpoint, null, cause, serverTick);
        return new BatchEndResult(true, true, result);
    }

    /** 生命周期直接 finalizer；preferred/alternate 支持 clone 的 old/new endpoint。 */
    public synchronized FinalizationResult finalizePlayer(UUID playerId, Object preferredEndpoint,
            Object alternateEndpoint, CloseCause cause, long serverTick) {
        if (playerId == null || cause == null || serverTick < 0L) {
            return new FinalizationResult(0L, FinalizationStatus.NO_SESSION, cause, false, false);
        }
        pendingAuthorizations.remove(playerId);
        LocalSession session = sessions.get(playerId);
        if (session == null) {
            FinalizationResult previous = lastFinalizations.get(playerId);
            PublicationAttempt publication = attemptPublication(playerId, preferredEndpoint, serverTick);
            if (previous != null) {
                FinalizationStatus repeated = isSuccessfulFinalization(previous.status)
                        ? FinalizationStatus.ALREADY_RESTORED : previous.status;
                return new FinalizationResult(previous.ownerEpoch, repeated,
                        cause, publication.attempted, publication.succeeded);
            }
            return new FinalizationResult(0L, FinalizationStatus.NO_SESSION, cause,
                    publication.attempted, publication.succeeded);
        }
        return finalizeSession(session, preferredEndpoint, alternateEndpoint, cause, serverTick);
    }

    /** 服务停止时逐 owner 结算恢复，ledger 经各自终局释放。 */
    public synchronized void finalizeAll(CloseCause cause, long serverTick) {
        pendingAuthorizations.clear();
        for (UUID playerId : new ArrayList<UUID>(sessions.keySet())) {
            LocalSession session = sessions.get(playerId);
            if (session != null) finalizeSession(session, session.endpoint, null, cause, serverTick);
        }
    }

    /** 统一 flush；失败只保留无 mutation 权限的 visibility dirty gate。 */
    public synchronized PublicationSummary flushPublications(long serverTick) {
        int attempted = 0;
        int succeeded = 0;
        for (UUID playerId : new ArrayList<UUID>(publicationGates.keySet())) {
            PublicationAttempt result = attemptPublication(playerId, null, serverTick);
            if (result.attempted) attempted++;
            if (result.succeeded) succeeded++;
            PublicationGate gate = publicationGates.get(playerId);
            if (gate != null && !gate.dirty && !sessions.containsKey(playerId)) {
                publicationGates.remove(playerId);
            }
        }
        return new PublicationSummary(attempted, succeeded);
    }

    /** 清理层只能释放已无 ledger 且无 visibility dirty 的完成记录。 */
    public synchronized void releaseFinalizedPlayer(UUID playerId) {
        pendingAuthorizations.remove(playerId);
        if (playerId == null || sessions.containsKey(playerId)) return;
        PublicationGate gate = publicationGates.get(playerId);
        if (gate == null || !gate.dirty) {
            publicationGates.remove(playerId);
            lastFinalizations.remove(playerId);
        }
    }

    /** @return 当前 local owner/visibility 的只读快照。 */
    public synchronized LocalSessionSnapshot snapshot(UUID playerId) {
        LocalSession session = sessions.get(playerId);
        PublicationGate gate = publicationGates.get(playerId);
        if (session == null && gate == null) return null;
        return new LocalSessionSnapshot(session == null ? 0L : session.ownerEpoch,
                session == null ? 0L : session.policy.epoch,
                session == null ? 0L : session.serverRoundId,
                session == null ? 0 : session.generation,
                session == null ? -1 : session.anchorSlot,
                session != null && session.ledger != null,
                session == null || session.ledger == null ? -1 : session.ledger.carrierSlot,
                session != null && session.recoveryOnly,
                gate != null && gate.dirty,
                gate == null ? -1L : gate.lastAttemptTick);
    }

    private PrepareResult firstSwap(LocalSession session, CandidateScan scan,
            CandidateSnapshot selected, ChainTarget target) {
        if (selected.slot() == session.anchorSlot) {
            return PrepareResult.SKIP_TARGET;
        }
        AutoToolSwapInventoryPort inventory = createSafeInventory(session);
        if (inventory == null || !bindingStillMatches(session, inventory)) {
            return stop(session, "tool_changed");
        }
        AutoToolSwapStackState anchor = read(inventory, session.anchorSlot);
        AutoToolSwapStackState candidate = read(inventory, selected.slot());
        Object anchorIdentity = identity(inventory, session.anchorSlot);
        Object candidateIdentity = identity(inventory, selected.slot());
        if (!sameContent(anchor, scan.anchorState()) || !sameContent(candidate, selected.stackState())
                || candidate == null || candidate.isEmpty() || candidateIdentity == null
                || (!anchor.isEmpty() && anchorIdentity == null)
                || !targetMatches(session, target, scan.targetIdentity())) {
            return PrepareResult.SKIP_TARGET;
        }
        PhysicalLedger after = new PhysicalLedger(session.anchorSlot, selected.slot(),
                anchorIdentity, candidateIdentity, stackType(anchor), stackType(candidate));
        MutationPlan plan = MutationPlan.swap(session.anchorSlot, selected.slot(), anchor, candidate,
                after, anchorIdentity, candidateIdentity);
        return executeMutation(session, inventory, plan);
    }

    private PrepareResult rotateBorrowedTool(LocalSession session, CandidateScan scan,
            CandidateSnapshot selected, ChainTarget target) {
        PhysicalLedger ledger = session.ledger;
        if (ledger == null || selected.slot() == ledger.carrierSlot) {
            return stop(session, "tool_changed");
        }
        if (selected.slot() == session.anchorSlot) {
            return PrepareResult.SKIP_TARGET;
        }
        AutoToolSwapInventoryPort inventory = createSafeInventory(session);
        if (inventory == null || !knownBorrowedLayout(ledger, inventory)) {
            session.conflict = true;
            return stop(session, "tool_changed");
        }
        AutoToolSwapStackState anchor = read(inventory, session.anchorSlot);
        AutoToolSwapStackState carrier = read(inventory, ledger.carrierSlot);
        AutoToolSwapStackState candidate = read(inventory, selected.slot());
        Object candidateIdentity = identity(inventory, selected.slot());
        if (!sameContent(candidate, selected.stackState()) || candidate == null || candidate.isEmpty()
                || candidateIdentity == null || !targetMatches(session, target, scan.targetIdentity())) {
            return PrepareResult.SKIP_TARGET;
        }
        PhysicalLedger after = new PhysicalLedger(session.anchorSlot, selected.slot(),
                ledger.originalAnchorIdentity, candidateIdentity, ledger.originalAnchorType, stackType(candidate));
        MutationPlan plan = MutationPlan.rotate(session.anchorSlot, ledger.carrierSlot, selected.slot(),
                anchor, carrier, candidate, after, identity(inventory, session.anchorSlot),
                identity(inventory, ledger.carrierSlot), candidateIdentity);
        return executeMutation(session, inventory, plan);
    }

    /** 显式选择回原工具时恢复 segment，空手不作为耗尽后的备选。 */
    private PrepareResult restoreSegment(LocalSession session, TargetIdentity targetIdentity, ChainTarget target) {
        PhysicalLedger ledger = session.ledger;
        if (ledger == null) {
            return PrepareResult.PROCEED;
        }
        AutoToolSwapInventoryPort inventory = createSafeInventory(session);
        if (inventory == null || !knownBorrowedLayout(ledger, inventory)) {
            session.conflict = true;
            return stop(session, "tool_changed");
        }
        AutoToolSwapStackState anchor = read(inventory, ledger.anchorSlot);
        AutoToolSwapStackState carrier = read(inventory, ledger.carrierSlot);
        if (!targetMatches(session, target, targetIdentity)) {
            return PrepareResult.SKIP_TARGET;
        }
        return executeMutation(session, inventory, MutationPlan.swap(ledger.anchorSlot, ledger.carrierSlot,
                anchor, carrier, null, identity(inventory, ledger.anchorSlot),
                identity(inventory, ledger.carrierSlot)));
    }


    private PrepareResult executeMutation(LocalSession session, AutoToolSwapInventoryPort inventory,
            MutationPlan plan) {
        if (classifyImage(inventory, plan) != MutationExceptionImage.PRE_IMAGE) {
            session.conflict = true;
            return stop(session, "tool_changed");
        }
        try {
            if (plan.rotation) {
                inventory.rotateInventorySlotsAtomically(plan.slots[0], plan.slots[1], plan.slots[2]);
            } else {
                inventory.swapInventorySlotsAtomically(plan.slots[0], plan.slots[1]);
            }
        } catch (RuntimeException failure) {
            return classifyMutationFailure(session, inventory, plan, failure);
        } catch (LinkageError failure) {
            return classifyMutationFailure(session, inventory, plan, failure);
        }
        commitMutation(session, plan.ledgerAfter);
        return PrepareResult.PROCEED;
    }

    private PrepareResult classifyMutationFailure(LocalSession session, AutoToolSwapInventoryPort inventory,
            MutationPlan plan, Throwable failure) {
        MutationExceptionImage image = classifyImage(inventory, plan);
        diagnose("mutation-exception", session, image + ":" + failure.getClass().getSimpleName());
        if (image == MutationExceptionImage.PRE_IMAGE) return PrepareResult.SKIP_TARGET;
        if (image == MutationExceptionImage.POST_IMAGE) {
            commitMutation(session, plan.ledgerAfter);
            session.recoveryOnly = true;
            return PrepareResult.STOP;
        }
        session.recoveryOnly = true;
        session.conflict = true;
        markVisibilityDirty(session);
        return PrepareResult.STOP;
    }

    private static MutationExceptionImage classifyImage(AutoToolSwapInventoryPort inventory, MutationPlan plan) {
        AutoToolSwapStackState[] current = new AutoToolSwapStackState[plan.slots.length];
        Object[] currentIdentities = new Object[plan.slots.length];
        try {
            for (int i = 0; i < plan.slots.length; i++) {
                current[i] = inventory.readInventorySlot(plan.slots[i]);
                currentIdentities[i] = inventory.readStackIdentity(plan.slots[i]);
            }
        } catch (RuntimeException failure) {
            return MutationExceptionImage.UNKNOWN;
        } catch (LinkageError failure) {
            return MutationExceptionImage.UNKNOWN;
        }
        if (sameImage(current, plan.pre) && sameIdentities(currentIdentities, plan.preIdentities)) {
            return MutationExceptionImage.PRE_IMAGE;
        }
        if (sameImage(current, plan.post) && sameIdentities(currentIdentities, plan.postIdentities)) {
            return MutationExceptionImage.POST_IMAGE;
        }
        return MutationExceptionImage.UNKNOWN;
    }

    private void commitMutation(LocalSession session, PhysicalLedger ledgerAfter) {
        session.ledger = ledgerAfter;
        markVisibilityDirty(session);
    }

    private void markVisibilityDirty(LocalSession session) {
        PublicationGate gate = publicationGate(session.playerId);
        gate.dirty = true;
        gate.endpoint = session.endpoint;
    }

    private FinalizationResult finalizeSession(LocalSession session, Object preferredEndpoint,
            Object alternateEndpoint, CloseCause cause, long serverTick) {
        session.finalizing = true;
        FinalizationStatus status = session.ledger == null
                ? session.conflict ? FinalizationStatus.CONFLICT : FinalizationStatus.NO_LEDGER
                : restoreFinalLayout(session, preferredEndpoint, alternateEndpoint);
        sessions.remove(session.playerId);
        PublicationAttempt publication = attemptPublication(session.playerId,
                session.endpoint, serverTick);
        PublicationGate gate = publicationGates.get(session.playerId);
        if (gate != null && !gate.dirty) publicationGates.remove(session.playerId);
        FinalizationResult result = new FinalizationResult(session.ownerEpoch, status, cause,
                publication.attempted, publication.succeeded);
        lastFinalizations.put(session.playerId, result);
        diagnose("finalize", session, cause + ":" + status);
        return result;
    }

    private FinalizationStatus restoreFinalLayout(LocalSession session, Object preferredEndpoint,
            Object alternateEndpoint) {
        PhysicalLedger ledger = session.ledger;
        if (ledger == null) return FinalizationStatus.NO_LEDGER;
        boolean foundEndpoint = false;
        for (Object endpoint : endpointCandidates(session.endpoint, preferredEndpoint, alternateEndpoint)) {
            AutoToolSwapInventoryPort inventory;
            try {
                inventory = inventoryFactory.create(endpoint);
            } catch (RuntimeException failure) {
                continue;
            } catch (LinkageError failure) {
                continue;
            }
            if (inventory == null) continue;
            foundEndpoint = true;
            if (endpoint == session.endpoint && !knownBorrowedLayout(ledger, inventory)
                    && adoptBorrowedRefill(session, inventory)) {
                ledger = session.ledger;
            }
            AutoToolSwapStackState anchor = read(inventory, ledger.anchorSlot);
            AutoToolSwapStackState carrier = read(inventory, ledger.carrierSlot);
            if (anchor == null || carrier == null) continue;
            if (knownBorrowedLayout(ledger, inventory)) {
                MutationPlan plan = MutationPlan.swap(ledger.anchorSlot, ledger.carrierSlot,
                        anchor, carrier, null, identity(inventory, ledger.anchorSlot),
                        identity(inventory, ledger.carrierSlot));
                if (classifyImage(inventory, plan) != MutationExceptionImage.PRE_IMAGE) {
                    session.conflict = true;
                    return FinalizationStatus.CONFLICT;
                }
                session.endpoint = endpoint;
                try {
                    inventory.swapInventorySlotsAtomically(ledger.anchorSlot, ledger.carrierSlot);
                    commitMutation(session, null);
                    return FinalizationStatus.RESTORED;
                } catch (RuntimeException failure) {
                    return classifyFinalRestoreFailure(session, inventory, plan);
                } catch (LinkageError failure) {
                    return classifyFinalRestoreFailure(session, inventory, plan);
                }
            }
            if (knownRestoredLayout(ledger, inventory)) {
                session.ledger = null;
                session.endpoint = endpoint;
                return FinalizationStatus.ALREADY_RESTORED;
            }
        }
        session.recoveryOnly = true;
        session.conflict = foundEndpoint;
        return foundEndpoint ? FinalizationStatus.CONFLICT : FinalizationStatus.ENDPOINT_UNAVAILABLE;
    }

    private FinalizationStatus classifyFinalRestoreFailure(LocalSession session,
            AutoToolSwapInventoryPort inventory, MutationPlan plan) {
        MutationExceptionImage image = classifyImage(inventory, plan);
        if (image == MutationExceptionImage.POST_IMAGE) {
            commitMutation(session, null);
            return FinalizationStatus.RESTORED_AFTER_EXCEPTION;
        }
        session.recoveryOnly = true;
        if (image == MutationExceptionImage.PRE_IMAGE) return FinalizationStatus.MUTATION_NOT_APPLIED;
        session.conflict = true;
        markVisibilityDirty(session);
        return FinalizationStatus.MUTATION_UNKNOWN;
    }

    private PublicationAttempt attemptPublication(UUID playerId, Object preferredEndpoint, long serverTick) {
        PublicationGate gate = publicationGates.get(playerId);
        if (gate == null || !gate.dirty || gate.lastAttemptTick == serverTick) {
            return PublicationAttempt.NONE;
        }
        gate.lastAttemptTick = serverTick;
        Object endpoint = preferredEndpoint == null ? gate.endpoint : preferredEndpoint;
        try {
            AutoToolSwapInventoryPort inventory = endpoint == null ? null : inventoryFactory.create(endpoint);
            if (inventory == null) return PublicationAttempt.FAILED;
            inventory.syncInventoryDifference();
            gate.dirty = false;
            gate.endpoint = endpoint;
            return PublicationAttempt.SUCCEEDED;
        } catch (RuntimeException failure) {
            return PublicationAttempt.FAILED;
        } catch (LinkageError failure) {
            return PublicationAttempt.FAILED;
        }
    }

    private AutoToolSwapInventoryPort createBoundInventory(LocalSession session) {
        try {
            if (session.endpoint instanceof EntityPlayerMP) {
                EntityPlayerMP player = (EntityPlayerMP) session.endpoint;
                if (player.worldObj != session.worldIdentity || player.dimension != session.dimension
                        || !session.playerId.equals(player.getUniqueID())) {
                    return null;
                }
            }
            AutoToolSwapInventoryPort inventory = inventoryFactory.create(session.endpoint);
            if (inventory == null || !inventory.isPlayerAlive()
                    || !inventory.hasPersonalInventoryWindow0() || !inventory.isCursorEmpty()
                    || inventory.selectedHotbarSlot() != session.anchorSlot) {
                return null;
            }
            return inventory;
        } catch (RuntimeException | LinkageError failure) {
            return null;
        }
    }

    private AutoToolSwapInventoryPort createSafeInventory(LocalSession session) {
        AutoToolSwapInventoryPort inventory = createBoundInventory(session);
        return inventory == null || inventory.isCreativeMode() ? null : inventory;
    }

    private boolean bindingStillMatches(LocalSession session, AutoToolSwapInventoryPort inventory) {
        PhysicalLedger ledger = session.ledger;
        if (ledger == null) {
            HandBinding binding = matchingHandBinding(session.endpoint, session.toolPolicy,
                    session.anchorSlot, session.handBinding, inventory);
            if (binding == null) {
                return false;
            }
            session.handBinding = binding;
            return true;
        }
        if (knownBorrowedLayout(ledger, inventory) || adoptBorrowedRefill(session, inventory)) {
            return true;
        }
        session.conflict = true;
        return false;
    }

    /** 已授权池允许耗尽后的同手槽补位；只更新绑定，不接管第三方的库存换位。 */
    private HandBinding matchingHandBinding(Object endpoint, MiningToolPolicy toolPolicy, int anchorSlot,
            HandBinding expected, AutoToolSwapInventoryPort inventory) {
        if (matchesStackIdentity(inventory, anchorSlot, expected.identity, expected.type, true)) {
            return expected;
        }
        try {
            if (toolPolicy.mode() != MiningToolMode.TOOL_POOL || expected.identity == null
                    || !inventory.hasPersonalInventoryWindow0() || !inventory.isCursorEmpty()
                    || inventory.selectedHotbarSlot() != anchorSlot
                    || !inventory.isStackBelowDurabilityReserve(expected.identity)) {
                return null;
            }
            Object replacement = inventory.readStackIdentity(anchorSlot);
            AutoToolSwapStackState state = read(inventory, anchorSlot);
            if (replacement == null || replacement == expected.identity || !hasLifetime(state)) {
                return null;
            }
            ToolCandidate identity = candidateSource.inspectIdentity(endpoint, anchorSlot);
            if (identity == null || identity.slot() != anchorSlot || !toolPolicy.allowsInventoryTool(identity)
                    || inventory.readStackIdentity(anchorSlot) != replacement
                    || !sameContent(state, read(inventory, anchorSlot))) {
                return null;
            }
            return new HandBinding(replacement, stackType(state));
        } catch (RuntimeException | LinkageError failure) {
            return null;
        }
    }

    /** 补位发生在借用中时保留原工具载槽责任，不覆盖第三方放置的已耗尽工具。 */
    private boolean adoptBorrowedRefill(LocalSession session, AutoToolSwapInventoryPort inventory) {
        PhysicalLedger ledger = session.ledger;
        if (ledger == null || !matchesStackIdentity(inventory, ledger.carrierSlot,
                ledger.originalAnchorIdentity, ledger.originalAnchorType, false)) {
            return false;
        }
        HandBinding previous = new HandBinding(ledger.activeBorrowedIdentity, ledger.activeBorrowedType);
        HandBinding replacement = matchingHandBinding(session.endpoint, session.toolPolicy,
                ledger.anchorSlot, previous, inventory);
        if (replacement == null || replacement == previous
                || !matchesStackIdentity(inventory, ledger.carrierSlot,
                        ledger.originalAnchorIdentity, ledger.originalAnchorType, false)) {
            return false;
        }
        session.ledger = new PhysicalLedger(ledger.anchorSlot, ledger.carrierSlot,
                ledger.originalAnchorIdentity, replacement.identity, ledger.originalAnchorType, replacement.type);
        return true;
    }

    private static boolean matchesStackIdentity(AutoToolSwapInventoryPort inventory, int slot,
            Object expectedIdentity, String expectedType, boolean allowConsumed) {
        try {
            Object actual = inventory.readStackIdentity(slot);
            if (actual == expectedIdentity) {
                AutoToolSwapStackState state = read(inventory, slot);
                if (state == null || (actual == null && !state.isEmpty())) {
                    return false;
                }
                return state.isEmpty() || (expectedType != null && expectedType.equals(stackType(state)));
            }
            return allowConsumed && actual == null && expectedIdentity != null
                    && inventory.isStackConsumed(expectedIdentity);
        } catch (RuntimeException | LinkageError failure) {
            return false;
        }
    }


    private boolean targetMatches(LocalSession session, ChainTarget target, TargetIdentity identity) {
        try {
            return identity != null && candidateSource.targetStillMatches(session.endpoint, target, identity);
        } catch (RuntimeException failure) {
            return false;
        } catch (LinkageError failure) {
            return false;
        }
    }

    private PrepareResult harvestAuthority(LocalSession session, ChainTarget target) {
        try {
            AutoToolSwapInventoryPort inventory = createBoundInventory(session);
            if (inventory == null || !bindingStillMatches(session, inventory)) {
                return stop(session, "tool_changed");
            }
            Object checkedHand = inventory.readStackIdentity(session.anchorSlot);
            boolean accepted = candidateSource.canHarvest(session.endpoint, target);
            inventory = createBoundInventory(session);
            if (inventory == null || !bindingStillMatches(session, inventory)) {
                return stop(session, "tool_changed");
            }
            if (inventory.readStackIdentity(session.anchorSlot) != checkedHand) {
                return PrepareResult.SKIP_TARGET;
            }
            AutoToolSwapStackState hand = read(inventory, session.anchorSlot);
            boolean allowedEmpty = session.initialHandEmpty && session.ledger == null
                    && hand != null && hand.isEmpty();
            if (!inventory.isCreativeMode() && !hasLifetime(hand) && !allowedEmpty) {
                return session.toolPolicy.mode() == MiningToolMode.TOOL_POOL
                        ? PrepareResult.SKIP_TARGET : stop(session, "tools_exhausted");
            }
            return accepted ? PrepareResult.PROCEED : PrepareResult.SKIP_TARGET;
        } catch (RuntimeException | LinkageError failure) {
            return PrepareResult.SKIP_TARGET;
        }
    }


    private LocalSession matchingActiveSession(BatchToken token, long serverTick) {
        if (token == null || serverTick < 0L || token.serverTick != serverTick) return null;
        LocalSession session = sessions.get(token.playerId);
        return session != null && session.ownerEpoch == token.ownerEpoch
                && session.activeBatchEpoch == token.batchEpoch
                && session.activeBatchTick == serverTick ? session : null;
    }

    private synchronized void bindPendingAuthorization(PlanStarted event) {
        if (event.getMiningTools() == null) {
            return;
        }
        PendingAuthorization pending = pendingAuthorizations.get(event.getPlayerUUID());
        if (pending != null && pending.id == event.getMiningTools().getAuthorizationId() && !pending.bound) {
            pending.serverRoundId = event.getServerRoundId();
            pending.generation = event.getGeneration();
            pending.bound = true;
        }
    }

    private synchronized void finalizeFromEvent(UUID playerId, long serverRoundId, int generation,
            boolean forced, CloseCause cause) {
        PendingAuthorization pending = pendingAuthorizations.get(playerId);
        if (pending != null && (forced || (pending.bound && pending.serverRoundId == serverRoundId
                && pending.generation == generation))) {
            pendingAuthorizations.remove(playerId);
        }
        LocalSession session = sessions.get(playerId);
        if (!forced && (session == null || session.serverRoundId != serverRoundId
                || session.generation != generation)) {
            return;
        }
        Object endpoint = MyMod.playerManager == null ? null : MyMod.playerManager.getPlayer(playerId);
        long tick = Math.max(0L, ChainTickSource.currentServerTick());
        if (forced) {
            finalizePlayer(playerId, endpoint, null, cause, tick);
        } else {
            finalizeSession(session, endpoint, null, cause, tick);
        }
    }


    private PublicationGate publicationGate(UUID playerId) {
        PublicationGate gate = publicationGates.get(playerId);
        if (gate == null) {
            gate = new PublicationGate();
            publicationGates.put(playerId, gate);
        }
        return gate;
    }

    private void diagnose(String event, LocalSession session, String detail) {
        try {
            diagnosticSink.log("[AutoToolSwapLocal] event=" + event + " player=" + session.playerId
                    + " owner=" + session.ownerEpoch + " round=" + session.serverRoundId
                    + " detail=" + detail);
        } catch (RuntimeException ignored) {
        } catch (LinkageError ignored) {
        }
    }

    private static AutoToolSwapStackState read(AutoToolSwapInventoryPort inventory, int slot) {
        try {
            return inventory.readInventorySlot(slot);
        } catch (RuntimeException failure) {
            return null;
        } catch (LinkageError failure) {
            return null;
        }
    }

    private static Object identity(AutoToolSwapInventoryPort inventory, int slot) {
        try {
            return inventory.readStackIdentity(slot);
        } catch (RuntimeException | LinkageError failure) {
            return null;
        }
    }

    private static boolean knownBorrowedLayout(PhysicalLedger ledger, AutoToolSwapInventoryPort inventory) {
        return ledger != null
                && matchesStackIdentity(inventory, ledger.anchorSlot, ledger.activeBorrowedIdentity,
                        ledger.activeBorrowedType, true)
                && matchesStackIdentity(inventory, ledger.carrierSlot, ledger.originalAnchorIdentity,
                        ledger.originalAnchorType, false);
    }

    private static boolean knownRestoredLayout(PhysicalLedger ledger, AutoToolSwapInventoryPort inventory) {
        return ledger != null
                && matchesStackIdentity(inventory, ledger.anchorSlot, ledger.originalAnchorIdentity,
                        ledger.originalAnchorType, false)
                && matchesStackIdentity(inventory, ledger.carrierSlot, ledger.activeBorrowedIdentity,
                        ledger.activeBorrowedType, true);
    }

    /** 只冻结 registry 类型，避免把 GT 等工具的正常 damage/subtype 变化当成替换。 */
    private static String stackType(AutoToolSwapStackState state) {
        if (state == null || state.isEmpty()) {
            return null;
        }
        String role = state.roleKey();
        int subtypeSeparator = role.lastIndexOf("@");
        return subtypeSeparator < 0 ? role : role.substring(0, subtypeSeparator);
    }


    private static boolean sameContent(AutoToolSwapStackState left, AutoToolSwapStackState right) {
        return left != null && left.sameContent(right);
    }

    private static boolean isSuccessfulFinalization(FinalizationStatus status) {
        return status == FinalizationStatus.NO_LEDGER || status == FinalizationStatus.RESTORED
                || status == FinalizationStatus.RESTORED_AFTER_EXCEPTION
                || status == FinalizationStatus.ALREADY_RESTORED;
    }

    private static boolean sameImage(AutoToolSwapStackState[] left, AutoToolSwapStackState[] right) {
        if (left == null || right == null || left.length != right.length) {
            return false;
        }
        for (int i = 0; i < left.length; i++) {
            if (!sameContent(left[i], right[i])) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameIdentities(Object[] left, Object[] right) {
        if (left == null || right == null || left.length != right.length) return false;
        for (int i = 0; i < left.length; i++) {
            if (left[i] != right[i]) {
                return false;
            }
        }
        return true;
    }

    private static List<Object> endpointCandidates(Object stored, Object preferred, Object alternate) {
        Set<Object> unique = new LinkedHashSet<Object>();
        if (preferred != null) unique.add(preferred);
        if (alternate != null) unique.add(alternate);
        if (stored != null) unique.add(stored);
        return new ArrayList<Object>(unique);
    }

    /** 创建时冻结的服务器策略。 */
    private static final class Policy {
        private final long epoch;
        private final boolean enabled;
        private final List<ToolSelector> selectors;

        private Policy(long epoch, boolean enabled, List<ToolSelector> selectors) {
            this.epoch = epoch;
            this.enabled = enabled;
            this.selectors = Collections.unmodifiableList(new ArrayList<ToolSelector>(
                    selectors == null ? Collections.<ToolSelector>emptyList() : selectors));
        }

        private static Policy disabled() {
            return new Policy(0L, false, Collections.<ToolSelector>emptyList());
        }
    }

    /** 当前授权手持的真实实例与注册类型，补位通过白名单后整体替换。 */
    private static final class HandBinding {
        private final Object identity;
        private final String type;

        private HandBinding(Object identity, String type) {
            this.identity = identity;
            this.type = type;
        }
    }

    /** 未进入执行的单玩家有界捕获；原始栈实例只在服务端主线程持有。 */
    private static final class PendingAuthorization {
        private final long id;
        private final long capturedTick;
        private final Object endpoint;
        private final Object worldIdentity;
        private final int dimension;
        private final int anchorSlot;
        private final Policy policy;
        private final MiningToolPolicy toolPolicy;
        private HandBinding handBinding;
        private final boolean initialHandEmpty;
        private boolean bound;
        private long serverRoundId;
        private int generation;
        private boolean stopNotified;

        private PendingAuthorization(long id, long capturedTick, BatchContext context, Policy policy,
                MiningToolPolicy toolPolicy, Object initialHandIdentity, boolean initialHandEmpty,
                String initialHandType) {
            this.id = id;
            this.capturedTick = capturedTick;
            this.endpoint = context.endpoint;
            this.worldIdentity = context.worldIdentity;
            this.dimension = context.dimension;
            this.anchorSlot = context.anchorSlot;
            this.policy = policy;
            this.toolPolicy = toolPolicy;
            this.handBinding = new HandBinding(initialHandIdentity, initialHandType);
            this.initialHandEmpty = initialHandEmpty;
        }

        private boolean matches(BatchContext context) {
            return endpoint == context.endpoint && worldIdentity == context.worldIdentity
                    && dimension == context.dimension && anchorSlot == context.anchorSlot
                    && (!bound || (serverRoundId == context.serverRoundId && generation == context.generation));
        }
    }

    /** 单玩家 local session；唯一 physical ledger 字段只存在于本类。 */
    private static final class LocalSession {
        private final UUID playerId;
        private Object endpoint;
        private final Object worldIdentity;
        private final int dimension;
        private final int generation;
        private final long serverRoundId;
        private final int anchorSlot;
        private final long ownerEpoch;
        private final long authorizationId;
        private HandBinding handBinding;
        private final boolean initialHandEmpty;
        private final Policy policy;
        private final MiningToolPolicy toolPolicy;
        private long lastBatchEpoch;
        private long activeBatchEpoch;
        private long activeBatchTick;
        private PhysicalLedger ledger;
        private boolean recoveryOnly;
        private boolean conflict;
        private boolean finalizing;
        private boolean stopNotified;

        private LocalSession(long ownerEpoch, BatchContext context, PendingAuthorization authorization) {
            this.playerId = context.playerId;
            this.endpoint = context.endpoint;
            this.worldIdentity = context.worldIdentity;
            this.dimension = context.dimension;
            this.generation = context.generation;
            this.serverRoundId = context.serverRoundId;
            this.anchorSlot = context.anchorSlot;
            this.ownerEpoch = ownerEpoch;
            this.authorizationId = authorization.id;
            this.handBinding = authorization.handBinding;
            this.initialHandEmpty = authorization.initialHandEmpty;
            this.policy = authorization.policy;
            this.toolPolicy = authorization.toolPolicy;
        }

        private boolean matches(BatchContext context) {
            return context != null && playerId.equals(context.playerId) && endpoint == context.endpoint
                    && worldIdentity == context.worldIdentity && dimension == context.dimension
                    && generation == context.generation && serverRoundId == context.serverRoundId
                    && anchorSlot == context.anchorSlot;
        }
    }


    /** 二槽/三槽/segment/final restore 共用的唯一物理实例账本。 */
    private static final class PhysicalLedger {
        private final int anchorSlot;
        private final int carrierSlot;
        private final Object originalAnchorIdentity;
        private final Object activeBorrowedIdentity;
        private final String originalAnchorType;
        private final String activeBorrowedType;

        private PhysicalLedger(int anchorSlot, int carrierSlot, Object originalAnchorIdentity,
                Object activeBorrowedIdentity, String originalAnchorType, String activeBorrowedType) {
            this.anchorSlot = anchorSlot;
            this.carrierSlot = carrierSlot;
            this.originalAnchorIdentity = originalAnchorIdentity;
            this.activeBorrowedIdentity = activeBorrowedIdentity;
            this.originalAnchorType = originalAnchorType;
            this.activeBorrowedType = activeBorrowedType;
        }
    }

    /** mutation 同时冻结内容和实例 pre/post image，异常只按真实布局归类。 */
    private static final class MutationPlan {
        private final int[] slots;
        private final AutoToolSwapStackState[] pre;
        private final AutoToolSwapStackState[] post;
        private final Object[] preIdentities;
        private final Object[] postIdentities;
        private final boolean rotation;
        private final PhysicalLedger ledgerAfter;

        private MutationPlan(int[] slots, AutoToolSwapStackState[] pre, AutoToolSwapStackState[] post,
                Object[] preIdentities, Object[] postIdentities, boolean rotation, PhysicalLedger ledgerAfter) {
            this.slots = slots;
            this.pre = pre;
            this.post = post;
            this.preIdentities = preIdentities;
            this.postIdentities = postIdentities;
            this.rotation = rotation;
            this.ledgerAfter = ledgerAfter;
        }

        private static MutationPlan swap(int first, int second, AutoToolSwapStackState firstState,
                AutoToolSwapStackState secondState, PhysicalLedger ledgerAfter, Object firstIdentity,
                Object secondIdentity) {
            return new MutationPlan(new int[] { first, second },
                    new AutoToolSwapStackState[] { firstState, secondState },
                    new AutoToolSwapStackState[] { secondState, firstState },
                    new Object[] { firstIdentity, secondIdentity },
                    new Object[] { secondIdentity, firstIdentity }, false, ledgerAfter);
        }

        private static MutationPlan rotate(int anchor, int oldCarrier, int nextCarrier,
                AutoToolSwapStackState anchorState, AutoToolSwapStackState oldCarrierState,
                AutoToolSwapStackState nextCarrierState, PhysicalLedger ledgerAfter, Object anchorIdentity,
                Object oldCarrierIdentity, Object nextCarrierIdentity) {
            return new MutationPlan(new int[] { anchor, oldCarrier, nextCarrier },
                    new AutoToolSwapStackState[] { anchorState, oldCarrierState, nextCarrierState },
                    new AutoToolSwapStackState[] { nextCarrierState, anchorState, oldCarrierState },
                    new Object[] { anchorIdentity, oldCarrierIdentity, nextCarrierIdentity },
                    new Object[] { nextCarrierIdentity, anchorIdentity, oldCarrierIdentity }, true, ledgerAfter);
        }
    }


    /** publication 与 mutation owner 解耦的无权 tombstone。 */
    private static final class PublicationGate {
        private boolean dirty;
        private Object endpoint;
        private long lastAttemptTick = -1L;
    }

    private static final class PublicationAttempt {
        private static final PublicationAttempt NONE = new PublicationAttempt(false, false);
        private static final PublicationAttempt FAILED = new PublicationAttempt(true, false);
        private static final PublicationAttempt SUCCEEDED = new PublicationAttempt(true, true);
        private final boolean attempted;
        private final boolean succeeded;

        private PublicationAttempt(boolean attempted, boolean succeeded) {
            this.attempted = attempted;
            this.succeeded = succeeded;
        }
    }
}
