package club.heiqi.qz_miner.chain.client;

import club.heiqi.qz_miner.Config;
import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.chain.mode.ChainMode;
import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import club.heiqi.qz_miner.chain.mode.ChainSubModeRegistry;
import club.heiqi.qz_miner.chain.mode.ChainSubModeTrigger;
import club.heiqi.qz_miner.chain.interaction.InteractionRayTrace;
import club.heiqi.qz_miner.chain.planner.AxisAlignedTunnelDirection;
import club.heiqi.qz_miner.chain.planner.BlockSeedSnapshot;
import club.heiqi.qz_miner.chain.planner.ChainPlanningRuntime;
import club.heiqi.qz_miner.chain.planner.ChainPlanningRuntimeFactory;
import club.heiqi.qz_miner.chain.planner.ChainTarget;
import club.heiqi.qz_miner.chain.planner.MiningToolSnapshot;
import club.heiqi.qz_miner.chain.planner.TargetPolicyBlockPredicate;
import club.heiqi.qz_miner.chain.planner.TunnelDirectionSource;
import club.heiqi.qz_miner.chain.state.ChainSession;
import club.heiqi.qz_miner.chain.state.ChainRequest;
import club.heiqi.qz_miner.chain.state.TargetPolicyRoundAnchor;
import club.heiqi.qz_miner.chain.state.TargetRulesStatus;
import club.heiqi.qz_miner.chain.statemachine.ChainPhase;
import club.heiqi.qz_miner.ClientProxy;
import club.heiqi.qz_miner.chain.client.projection.ClientPhaseProjection;
import club.heiqi.qz_miner.parallel.ParallelTaskResult;
import club.heiqi.qz_miner.parallel.ParallelTickSubscription;
import club.heiqi.qz_miner.parallel.ParallelTickControl;
import club.heiqi.qz_miner.parallel.ParallelTickTask;
import club.heiqi.qz_miner.parallel.ParallelTickStage;
import club.heiqi.qz_miner.parallel.TickTimeBudget;
import club.heiqi.qz_miner.objectrule.TargetPolicy;
import club.heiqi.qz_miner.objectrule.TargetPolicySnapshot;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.world.World;

/** 客户端采样输入与目标，按身份变化启动或取消预算化预览，并向状态容器发布规划结果。 */
@SideOnly(Side.CLIENT)
public class ChainPreviewController {

    private final ChainPreviewState previewState = new ChainPreviewState();
    private final PreviewOriginLease previewOriginLease = new PreviewOriginLease();
    private final RemotePreviewRequest remotePreviewRequest = new RemotePreviewRequest();
    private volatile ChainTarget currentTarget;
    private ParallelTickSubscription previewTaskSubscription;
    private volatile PreviewSession currentPreviewSession;
    private int specialPreviewRequestId;
    private int remotePreviewMaxTargets;
    private int remotePreviewGeneration;
    private BlockSeedSnapshot previewSeedSnapshot;
    private World previewSeedWorld;
    /** 只保留当前预览/活动轮的冻结策略与能力，不积累历史 ACK。 */
    private TargetPolicySnapshot previewTargetPolicy;
    private MiningToolSnapshot previewMiningTools;
    private ChainPreviewState.TruncationReason previewLimitReason;
    private boolean previewLocked;
    private int lockedServerGeneration = Integer.MIN_VALUE;
    private int previewServerGeneration = Integer.MIN_VALUE;
    private volatile int previewConcreteFace;
    private volatile ChainMode previewMode;
    private volatile ChainSubMode previewSubMode;
    /** 当前已接受的输入快照，值变化决定换代。 */
    private PreviewInputSnapshot currentInputSnapshot;
    private final PreviewMiningToolState previewTools = new PreviewMiningToolState();
    /** 仅目标抖动使用的稳定窗口，语义变化即时换代。 */
    private final PreviewTargetDebounce targetDebounce = new PreviewTargetDebounce();

    /** 目标抖动默认稳定窗口（tick）。 */
    static final int TARGET_DEBOUNCE_TICKS = 2;

    public void register() {
        FMLCommonHandler.instance().bus().register(this);
    }

    public ChainPreviewState getPreviewState() {
        return previewState;
    }

    /**
     * 在客户端生命周期结束时停止当前预览任务并清空状态。
     */
    public void stopPreviewForLifecycle() {
        stopPreview();
    }

    /** 库存包只合并真实同步槽；能力重建仍沿客户端 tick 的既有预览入口。 */
    public void onToolInventoryChanged(EntityPlayer player, long synchronizedSlots) {
        previewTools.onInventorySync(player, synchronizedSlots);
    }

    /**
     * 本地成功破坏当前预览 origin 后立即建立租约，覆盖服务端 phase 投影尚未可见的窗口。
     *
     * <p>入口只核对既有 frozen seed、world 与坐标身份，不回读已变为空气的 origin。</p>
     */
    public void onLocalBlockDestroyed(int x, int y, int z) {
        Minecraft minecraft = Minecraft.getMinecraft();
        World world = minecraft.theWorld;
        if (world == null || currentTarget == null || !previewState.isActive()
                || previewSeedSnapshot == null || previewSeedWorld == null
                || !previewState.containsPreviewTarget(currentTarget)
                || world != previewSeedWorld
                || !currentTarget.equals(previewSeedSnapshot.getOrigin())
                || currentTarget.getX() != x || currentTarget.getY() != y || currentTarget.getZ() != z) {
            return;
        }
        ClientPhaseProjection projection = ClientProxy.clientPhaseProjection;
        if (projection == null) {
            return;
        }
        previewOriginLease.acquire(projection.getCurrentPhase(), projection.getCurrentGeneration());
        previewLocked = true;
        // 动作已发生但尚无本轮 generation 绑定时，旧预测不能继续冒充确定规则场景。
        if (!isActivePhase(projection.getCurrentPhase())) {
            suspendLockedPreview();
        }
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }

        Minecraft minecraft = Minecraft.getMinecraft();
        World world = minecraft.theWorld;
        EntityPlayer player = minecraft.thePlayer;
        if (world == null || player == null || MyMod.chainStateService == null) {
            stopPreview();
            return;
        }

        // 恢复缺失轮次绑定独立于本地预览开关和按键，连接与单轮限次由协议入口复核。
        ClientProxy.pollMissingTargetPolicyResync();

        if (!Config.clientEnablePreviewRender) {
            stopPreview();
            return;
        }

        if (!MyMod.chainStateService.getClientState().isChainKeyPressed()) {
            stopPreview();
            return;
        }

        PreviewSession session = currentPreviewSession;
        if (previewSeedWorld != null && previewSeedWorld != world
                || session != null && (session.world != world || session.player != player || session.hasFailed())) {
            stopPreview();
        }

        if (checkRemotePreviewTimeout(System.nanoTime())) {
            return;
        }
        if (shouldLockCurrentPreview()) {
            previewLocked = true;
            synchronizeLockedPreview(world);
            preparePreviewSource();
            return;
        }
        if (previewLocked) {
            // 终态之后再使用 next confirmed；在途 ACK 不触碰活动轮。
            stopPreview();
        }
        TargetPolicy inputTargetPolicy = PreviewInputSnapshot.currentTargetPolicy();
        if (inputTargetPolicy == null) {
            stopPreview();
            return;
        }
        preparePreviewSource();

        ChainMode selectedMode = MyMod.chainStateService.getClientState().getSelectedMode();
        ChainSubMode selectedSubMode = MyMod.chainStateService.getClientState().getSelectedSubMode();
        if (selectedSubMode == ChainSubMode.AREA_CUBOID_CLEAR) {
            stopPreview();
            return;
        }

        MovingObjectPosition lookHit = resolveLookHit(minecraft, player, selectedSubMode);
        ChainTarget target = getCurrentLookTarget(lookHit);
        if (target == null) {
            stopPreview();
            return;
        }

        TunnelDirectionSource acceptedSource = MyMod.chainStateService.getClientState()
                .getAcceptedTunnelDirectionSource();
        int concreteFace = resolveConcreteFace(
                selectedSubMode, acceptedSource, player, lookHit, target);
        // 标量采样与快照比较决定换代，仅目标抖动经过稳定窗口。
        ChainPreviewVisualSettings inputSettings = ChainPreviewVisualSettings.current();
        int inputRadius = getEffectivePreviewRadius();
        int inputMaxTargets = getEffectivePreviewMaxTargets();
        long inputConfigRevision = PreviewInputSnapshot.currentConfigRevision();
        // 服务端请求采用的已确认界限；不是本机原始配置，也不是预览显示收窄值。
        int inputRequestedRadius = MyMod.chainStateService.getClientState().getServerChainRadius();
        int inputRequestedMaxBlocks = MyMod.chainStateService.getClientState().getServerChainMaxBlocks();
        PreviewInputSnapshot currentSnapshot = currentInputSnapshot;
        boolean toolChanged = false;
        if (selectedMode == ChainMode.CHAIN) {
            toolChanged = previewTools.refresh(player,
                    MyMod.chainStateService.getClientState().getAcceptedMiningToolPolicy(),
                    minecraft.currentScreen != null);
        } else {
            previewTools.clear();
        }
        boolean semanticChanged = toolChanged || world.provider == null
                || PreviewInputSnapshot.requestBoundsDiffer(currentSnapshot, world.provider.dimensionId,
                        inputRequestedRadius, inputRequestedMaxBlocks, null)
                || PreviewInputSnapshot.semanticIdentityDiffers(
            currentSnapshot,
            world,
            concreteFace,
            selectedMode,
            selectedSubMode,
            inputRadius,
            inputMaxTargets,
            inputSettings,
            inputConfigRevision,
            inputTargetPolicy);
        boolean targetChanged = PreviewInputSnapshot.targetDiffers(currentSnapshot, target);
        if (!semanticChanged && !targetChanged) {
            targetDebounce.reset();
            return;
        }
        if (!semanticChanged) {
            // 仅目标抖动：连续 TARGET_DEBOUNCE_TICKS 稳定后才换 generation（首 tick 由 current==null 走立即启动）。
            if (!targetDebounce.shouldAccept(target, TARGET_DEBOUNCE_TICKS)) {
                return;
            }
        } else {
            targetDebounce.reset();
        }
        try {
            TargetPolicyRoundAnchor requestAnchor = capturePreviewAnchor(world, target, concreteFace,
                    selectedSubMode, lookHit, inputRequestedRadius, inputRequestedMaxBlocks);
            if (requestAnchor == null) {
                stopPreview();
                return;
            }
            currentInputSnapshot = new PreviewInputSnapshot(
                world,
                target,
                concreteFace,
                selectedMode,
                selectedSubMode,
                inputRadius,
                inputMaxTargets,
                inputSettings,
                inputConfigRevision,
                inputTargetPolicy,
                requestAnchor);
            startPreview(world, target, concreteFace, selectedMode, selectedSubMode);
        } catch (RuntimeException | LinkageError failure) {
            stopPreview();
            MyMod.LOG.warn("[ChainPreview] Failed to start preview source; retrying on next tick", failure);
        }
    }

    private void startPreview(
            World world,
            ChainTarget target,
            int concreteFace,
            ChainMode selectedMode,
            ChainSubMode selectedSubMode) {
        Block sampleBlock = world.getBlock(target.getX(), target.getY(), target.getZ());
        int sampleMeta = world.getBlockMetadata(target.getX(), target.getY(), target.getZ());
        TileEntity sampleTileEntity = world.getTileEntity(target.getX(), target.getY(), target.getZ());
        startPreview(world, target, new BlockSeedSnapshot(target, sampleBlock, sampleMeta, sampleTileEntity),
                concreteFace, selectedMode, selectedSubMode, true,
                currentInputSnapshot.getTargetPolicy().forSeed(selectedSubMode,
                        TargetPolicyBlockPredicate.registryName(sampleBlock), sampleMeta),
                currentInputSnapshot.getRequestAnchor());
    }

    /** 以启动时捕获的 seed 启动或刷新预览，保留 origin 破坏前的身份。 */
    private void startPreview(World world, ChainTarget target, BlockSeedSnapshot seedSnapshot,
            int concreteFace, ChainMode selectedMode, ChainSubMode selectedSubMode,
            boolean replaceSeedLease, TargetPolicySnapshot targetPolicy, TargetPolicyRoundAnchor requestAnchor) {
        resetPreview(replaceSeedLease);

        if (requestAnchor == null) {
            return;
        }

        // 普通种子被排除时整个自动轮都不会启动，不能从邻居继续生成看似可执行的目标。
        // 框选模式的点击只是空间控制点，不使用本入口的种子排除门。
        if (selectedSubMode != ChainSubMode.AREA_CUBOID_CLEAR
                && targetPolicy.isExcluded(TargetPolicyBlockPredicate.registryName(seedSnapshot.getSampleBlock()),
                        seedSnapshot.getSampleMeta())) {
            return;
        }

        Minecraft minecraft = Minecraft.getMinecraft();
        EntityPlayer player = minecraft.thePlayer;
        if (player == null) {
            return;
        }

        currentTarget = target;
        previewConcreteFace = AxisAlignedTunnelDirection.normalizeFace(concreteFace);
        previewMode = selectedMode;
        previewSubMode = selectedSubMode;
        previewTargetPolicy = targetPolicy;
        if (replaceSeedLease) {
            previewSeedSnapshot = seedSnapshot;
            previewSeedWorld = world;
        }
        // begin 冻结本代语义类别，沿远端、本地大模式与扩展子模式分别标记。
        final boolean remotePreviewPath = ChainSubModeRegistry.usesRemotePreview(selectedSubMode);
        final int semanticClass = remotePreviewPath
            ? ChainPreviewSemanticClass.REMOTE_PREDICTED
            : ChainPreviewSemanticClass.resolveLocal(selectedSubMode);
        final TileEntity sampleTileEntity = seedSnapshot.getSampleTileEntity();
        final int previewRadius = currentInputSnapshot.getRadius();
        final int previewMaxTargets = currentInputSnapshot.getMaxTargets();
        if (replaceSeedLease || previewLimitReason == null) {
            previewLimitReason = isPreviewLimitClampedByHardCap(
                currentServerChainMaxBlocks(), Config.clientPreviewMaxTargets, Config.clientPreviewMaxTargetsHardCap)
                    ? ChainPreviewState.TruncationReason.HARD_CAP
                    : ChainPreviewState.TruncationReason.MAX_TARGETS;
        }
        final ChainPreviewState.TruncationReason limitReason = previewLimitReason;
        final int generation = previewState.begin(target, semanticClass, previewMaxTargets);
        final PreviewSession session = new PreviewSession(previewState, generation, world, player, target,
                previewConcreteFace, selectedMode, selectedSubMode, previewMaxTargets, limitReason);
        currentPreviewSession = session;
        MyMod.chainStateService.getClientState().setPreviewActive(true);
        if (!ChainSubModeRegistry.canStartPreview(selectedSubMode, world, target, sampleTileEntity)) {
            session.complete();
            return;
        }
        if (remotePreviewPath) {
            startRemotePreview(
                selectedMode,
                selectedSubMode,
                target,
                previewRadius,
                previewMaxTargets,
                generation);
            return;
        }
        if (replaceSeedLease || previewMiningTools == null) {
            if (selectedMode == ChainMode.CHAIN) {
                previewTools.captureBaseline(player,
                        MyMod.chainStateService.getClientState().getAcceptedMiningToolPolicy(),
                        minecraft.currentScreen != null);
            }
            previewMiningTools = MiningToolSnapshot.preview(player,
                    MyMod.chainStateService.getClientState().getAcceptedMiningToolPolicy());
        }
        final ChainSession planningSession = new ChainSession(new ChainRequest(
            player.getUniqueID(),
            selectedMode,
            selectedSubMode,
            target,
            requestAnchor.getInteractFace(),
            requestAnchor.getInteractHitX(), requestAnchor.getInteractHitY(), requestAnchor.getInteractHitZ(),
            requestAnchor.getRequestedChainRadius(), requestAnchor.getRequestedChainMaxBlocks(), targetPolicy,
            seedSnapshot.getSampleBlock(), seedSnapshot.getSampleMeta(),
            seedSnapshot.getSampleTileIdentity(), requestAnchor.getCuboidBounds(),
            previewMiningTools));
        final ChainPlanningRuntime runtime = ChainPlanningRuntimeFactory.createForPreview(
            world,
            player,
            planningSession,
            seedSnapshot,
            previewRadius,
            previewMaxTargets);
        if (runtime == null) {
            session.complete();
            return;
        }
        try {
            final PreviewSource source = PreviewSource.local(session, runtime, () -> isPreviewStillValid(session));
            if (!session.attach(source)) {
                return;
            }
            previewTaskSubscription = MyMod.ensureParallelTickExecutor().registerClientPre(
                "chain-preview-" + target.getX() + "-" + target.getY() + "-" + target.getZ(),
                new ParallelTickTask() {
                    @Override
                    public void prepare(java.util.function.BooleanSupplier hasBudget) {
                        source.prepare(hasBudget);
                    }

                    @Override
                    public long preparationRevision() {
                        return source.preparationRevision();
                    }

                    @Override
                    public ParallelTaskResult run(ParallelTickControl control) {
                        return source.run(control);
                    }

                    @Override
                    public void cleanupAfterTermination() {
                        session.release();
                    }
                });
        } catch (RuntimeException | LinkageError failure) {
            runtime.getSearchContext().getRuleReads().close();
            if (previewState.getGeneration() == generation) {
                resetPreview(replaceSeedLease);
                if (replaceSeedLease) {
                    currentInputSnapshot = null;
                }
            }
            MyMod.LOG.warn("[ChainPreview] Failed to register preview planner; retrying on next tick", failure);
            return;
        }

        MyMod.LOG.debug("[ChainPreview] Started preview for target ({}, {}, {})", target.getX(), target.getY(), target.getZ());
    }

    void startRemotePreview(
            ChainMode selectedMode,
            ChainSubMode selectedSubMode,
            ChainTarget target,
            int previewRadius,
            int previewMaxTargets,
            int generation) {
        MyMod.ensureParallelTickExecutor();
        remotePreviewGeneration = generation;
        specialPreviewRequestId++;
        int requestId = specialPreviewRequestId;
        if (!ChainSubModeRegistry.requestRemotePreview(
                selectedSubMode, requestId, target, previewRadius, previewMaxTargets)) {
            cancelRemotePreview(generation, ChainPreviewState.CancelReason.REMOTE_UNAVAILABLE);
            return;
        }
        remotePreviewMaxTargets = previewMaxTargets;
        remotePreviewRequest.begin(requestId, System.nanoTime(), remotePreviewTimeoutMillis());
        MyMod.LOG.debug(
            "[ChainPreview] Requested remote preview for mode={} subMode={} target=({}, {}, {}) radius={} maxTargets={} requestId={}",
            selectedMode,
            selectedSubMode,
            target.getX(),
            target.getY(),
            target.getZ(),
            previewRadius,
            previewMaxTargets,
            requestId);
    }

    /** 本地事实在 CLIENT_PRE 同窗准备；远端仍在 CLIENT_POST 仅导入原有一小批。 */
    private void preparePreviewSource() {
        PreviewSession session = currentPreviewSession;
        if (session == null || !session.isOpen() || !isPreviewStillValid(session)
                || MyMod.parallelTickExecutor == null) {
            return;
        }
        PreviewSource source = session.getSource();
        TickTimeBudget budget = MyMod.parallelTickExecutor.currentTimeBudget(ParallelTickStage.CLIENT_POST);
        if (source == null || source.usesStagePreparation() || budget == null) {
            return;
        }
        try {
            source.prepare(budget::hasTimeLeft);
        } catch (RuntimeException | LinkageError failure) {
            session.fail();
            clearPreviewActiveFlag();
            MyMod.LOG.warn("[ChainPreview] Failed to prepare preview source; retrying on next tick", failure);
        }
    }

    /**
     * 远端预览超时检查：命中即按失败取消本代预览并记录原因。
     *
     * @param nowNanos 当前时刻（调用方注入，便于无 Minecraft 的定时断言）
     * @return 本次是否发生超时取消
     */
    boolean checkRemotePreviewTimeout(long nowNanos) {
        if (!remotePreviewRequest.expire(nowNanos)) {
            return false;
        }
        return cancelRemotePreview(
            remotePreviewGeneration, ChainPreviewState.CancelReason.REMOTE_TIMEOUT);
    }

    /**
     * 以失败原因取消本代预览：State 记录 cancelReason 并失活，同时清客户端 previewActive。
     *
     * @param generation 目标代
     * @param reason 失败原因
     * @return 是否确实取消了本代预览
     */
    boolean cancelRemotePreview(int generation, ChainPreviewState.CancelReason reason) {
        if (!previewState.cancelPreview(generation, reason)) {
            return false;
        }
        PreviewSession session = currentPreviewSession;
        if (session != null && session.generation == generation) {
            session.cancel();
            session.release();
        }
        remotePreviewRequest.clear();
        clearPreviewActiveFlag();
        ChainTarget target = currentTarget;
        if (target != null) {
            MyMod.LOG.debug(
                "[ChainPreview] Remote preview cancelled: reason={} target=({}, {}, {})",
                reason, target.getX(), target.getY(), target.getZ());
        }
        return true;
    }

    private void clearPreviewActiveFlag() {
        if (MyMod.chainStateService != null) {
            MyMod.chainStateService.getClientState().setPreviewActive(false);
        }
    }

    private static long remotePreviewTimeoutMillis() {
        return Math.max(1L, (long) Config.clientPreviewRemoteTimeoutMs);
    }

    /** @return 是否存在在途远端请求，供客户端主线程采样表现投影 */
    public boolean isRemotePreviewPending() {
        return remotePreviewRequest.isPending();
    }

    /** @return 在途远端预览请求 id；无在途请求时为 0（仅客户端主线程读取） */
    public int getRemotePreviewRequestId() {
        return remotePreviewRequest.getPendingRequestId();
    }

    /**
     * 应用 LootGames 扫雷预览结果。
     *
     * @param requestId 请求编号
     * @param origin 请求原点
     * @param targets 服务端返回的雷坐标
     */
    public void applyLootGamesMinesweeperPreview(int requestId, ChainTarget origin, java.util.List<ChainTarget> targets) {
        PreviewSession session = currentPreviewSession;
        if (session == null || !session.isOpen() || !isPreviewStillValid(session)
                || origin == null || !session.origin.equals(origin)
                || !ChainSubModeRegistry.usesRemotePreview(session.subMode)
                || !remotePreviewRequest.accept(requestId)) {
            return;
        }
        session.attach(PreviewSource.remote(session, targets, remotePreviewMaxTargets));
        MyMod.LOG.debug(
            "[ChainPreview] Queued LootGames minesweeper preview for ({}, {}, {}) targets={} requestId={}",
            origin.getX(),
            origin.getY(),
            origin.getZ(),
            targets == null ? 0 : targets.size(),
            requestId);
    }

    /**
     * 获取当前实际使用的预览半径。
     *
     * @return 预览半径
     */
    public int getEffectivePreviewRadius() {
        if (!Config.clientEnablePreviewRender) {
            return 1;
        }

        int serverChainRadius = MyMod.chainStateService == null
            ? Config.chainRadius
            : MyMod.chainStateService.getClientState().getServerChainRadius();
        return Math.max(1, Math.min(serverChainRadius, Config.clientPreviewMaxRadius));
    }

    /**
     * 获取当前实际使用的预览目标数量上限。
     *
     * @return 预览目标数量上限
     */
    public int getEffectivePreviewMaxTargets() {
        if (!Config.clientEnablePreviewRender) {
            return 1;
        }

        return clampPreviewMaxTargets(
            currentServerChainMaxBlocks(),
            Config.clientPreviewMaxTargets,
            Config.clientPreviewMaxTargetsHardCap);
    }

    /**
     * 预览上限收窄纯函数：服务端上限与客户端配置取小后，再受硬顶约束。
     *
     * @param serverLimit 服务端 chainMaxBlocks
     * @param configuredLimit 客户端 clientPreviewMaxTargets
     * @param hardCap clientPreviewMaxTargetsHardCap 硬顶
     * @return 生效上限，恒 >= 1
     */
    static int clampPreviewMaxTargets(int serverLimit, int configuredLimit, int hardCap) {
        int requested = Math.max(1, Math.min(serverLimit, configuredLimit));
        return Math.max(1, Math.min(requested, Math.max(1, hardCap)));
    }

    /**
     * @return 生效上限是否被 clientPreviewMaxTargetsHardCap 收窄（截断原因归因用）
     */
    static boolean isPreviewLimitClampedByHardCap(int serverLimit, int configuredLimit, int hardCap) {
        int requested = Math.max(1, Math.min(serverLimit, configuredLimit));
        return requested > Math.max(1, hardCap);
    }

    private int currentServerChainMaxBlocks() {
        return MyMod.chainStateService == null
            ? Config.chainMaxBlocks
            : MyMod.chainStateService.getClientState().getServerChainMaxBlocks();
    }

    private boolean isPreviewStillValid(PreviewSession session) {
        if (MyMod.chainStateService == null || !MyMod.chainStateService.getClientState().isChainKeyPressed()) {
            return false;
        }
        Minecraft minecraft = Minecraft.getMinecraft();
        if (session != currentPreviewSession || !session.matches(minecraft.theWorld, minecraft.thePlayer)) {
            return false;
        }
        return session.origin.equals(currentTarget)
            && session.concreteFace == previewConcreteFace
            && session.mode == previewMode
            && session.subMode == previewSubMode;
    }

    /** 服务端活动阶段始终锁定，不因缺少本地场景而改用当前 ACK 建立预览。 */
    private boolean shouldLockCurrentPreview() {
        ClientPhaseProjection projection = ClientProxy.clientPhaseProjection;
        if (projection == null) {
            return previewOriginLease.isActive();
        }
        boolean localOriginLocked = previewOriginLease.shouldLock(
                projection.getCurrentPhase(), projection.getCurrentGeneration());
        return localOriginLocked || isActivePhase(projection.getCurrentPhase());
    }

    /** 绑定缺失时释放确定场景，但保留一份原始 seed、空间参数与冻结能力等待本轮绑定。 */
    private void suspendLockedPreview() {
        if (currentPreviewSession != null || previewState.isActive() || currentTarget != null) {
            resetPreview(false);
        }
        if (currentInputSnapshot != null) {
            currentInputSnapshot = currentInputSnapshot.withTargetPolicy(null);
        }
    }

    /** 活动轮只采用同 generation 的绑定；新 ACK 只留作下一轮。 */
    private void synchronizeLockedPreview(World world) {
        ClientPhaseProjection projection = ClientProxy.clientPhaseProjection;
        if (projection == null || !isActivePhase(projection.getCurrentPhase())) {
            suspendLockedPreview();
            return;
        }
        int serverGeneration = projection.getCurrentGeneration();
        if (lockedServerGeneration != Integer.MIN_VALUE && lockedServerGeneration != serverGeneration) {
            // 未观察到中间终态时无法证明旧空间锚点属于新轮，宁可不显示确定目标。
            suspendLockedPreview();
            currentInputSnapshot = null;
            previewSeedSnapshot = null;
            previewSeedWorld = null;
            previewMiningTools = null;
        }
        lockedServerGeneration = serverGeneration;
        TargetPolicySnapshot boundPolicy = MyMod.chainStateService.getClientState()
                .getBoundTargetPolicy(serverGeneration);
        TargetPolicyRoundAnchor boundAnchor = MyMod.chainStateService.getClientState()
                .getBoundTargetAnchor(serverGeneration);
        if (boundPolicy == null || boundAnchor == null) {
            suspendLockedPreview();
            return;
        }
        PreviewInputSnapshot input = currentInputSnapshot;
        BlockSeedSnapshot seed = previewSeedSnapshot;
        if (input == null || seed == null || previewSeedWorld != world
                || !matchesBoundTargetAnchor(input, seed, world, boundAnchor)
                || boundPolicy.subMode() != input.getSubMode()
                || input.getSubMode().getParentMode() != input.getMode()
                || boundPolicy.seedMetadata() != seed.getSampleMeta()
                || !java.util.Objects.equals(boundPolicy.seedRegistry(),
                        TargetPolicyBlockPredicate.registryName(seed.getSampleBlock()))) {
            suspendLockedPreview();
            return;
        }
        // 即使版本相同，也先通过完整空间身份门，不能把 A 的轮绑定同类型的 B。
        if (previewServerGeneration == serverGeneration && samePolicySnapshot(previewTargetPolicy, boundPolicy)) {
            return;
        }
        currentInputSnapshot = input.withTargetPolicy(boundPolicy.policy());
        try {
            startPreview(world, seed.getOrigin(), seed, input.getConcreteFace(), input.getMode(),
                    input.getSubMode(), false, boundPolicy, boundAnchor);
            previewServerGeneration = serverGeneration;
        } catch (RuntimeException | LinkageError failure) {
            suspendLockedPreview();
            MyMod.LOG.warn("[ChainPreview] 活动轮预览绑定失败，等待有效规划源", failure);
        }
    }

    private static boolean samePolicySnapshot(TargetPolicySnapshot first, TargetPolicySnapshot second) {
        return first != null && second != null
                && first.policy().serverRevision() == second.policy().serverRevision()
                && first.policy().playerRevision() == second.policy().playerRevision()
                && first.subMode() == second.subMode()
                && first.seedMetadata() == second.seedMetadata()
                && java.util.Objects.equals(first.seedRegistry(), second.seedRegistry());
    }

    /** 原始请求空间证据必须完全相同；绑定 hit 只补请求，不从当前准星重新采样。 */
    private static boolean matchesBoundTargetAnchor(PreviewInputSnapshot input, BlockSeedSnapshot seed,
            World world, TargetPolicyRoundAnchor boundAnchor) {
        TargetPolicyRoundAnchor frozenAnchor = input.getRequestAnchor();
        ChainTarget origin = seed.getOrigin();
        if (frozenAnchor == null || origin == null || world.provider == null || input.getWorld() != world
                || !origin.equals(input.getTarget())) {
            return false;
        }
        return boundAnchor.getDimensionId() == world.provider.dimensionId
                && frozenAnchor.getDimensionId() == boundAnchor.getDimensionId()
                && origin.getX() == boundAnchor.getOriginX()
                && origin.getY() == boundAnchor.getOriginY()
                && origin.getZ() == boundAnchor.getOriginZ()
                && frozenAnchor.getOriginX() == boundAnchor.getOriginX()
                && frozenAnchor.getOriginY() == boundAnchor.getOriginY()
                && frozenAnchor.getOriginZ() == boundAnchor.getOriginZ()
                && input.getConcreteFace() == boundAnchor.getInteractFace()
                && frozenAnchor.getInteractFace() == boundAnchor.getInteractFace()
                && frozenAnchor.getRequestedChainRadius() == boundAnchor.getRequestedChainRadius()
                && frozenAnchor.getRequestedChainMaxBlocks() == boundAnchor.getRequestedChainMaxBlocks()
                && java.util.Objects.equals(frozenAnchor.getCuboidBounds(), boundAnchor.getCuboidBounds());
    }

    private static boolean isActivePhase(ChainPhase phase) {
        return phase == ChainPhase.PLANNING || phase == ChainPhase.RUNNING || phase == ChainPhase.FINISHING;
    }

    /** @return 本地预览实际采用的配置 epoch；无确定场景时为零，不读当前提交冒充本轮。 */
    public long getPreviewConfigRevision() {
        return previewState.isActive() && currentInputSnapshot != null
                ? currentInputSnapshot.getConfigRevision() : 0L;
    }

    /** @return 展示轮精确策略；活动轮未绑定为 null，不能回落到 next confirmed。 */
    public TargetPolicy getPresentationTargetPolicy() {
        if (MyMod.chainStateService == null) {
            return null;
        }
        ClientPhaseProjection projection = ClientProxy.clientPhaseProjection;
        if (projection != null && isActivePhase(projection.getCurrentPhase())) {
            TargetPolicySnapshot binding = MyMod.chainStateService.getClientState()
                    .getBoundTargetPolicy(projection.getCurrentGeneration());
            TargetPolicyRoundAnchor anchor = MyMod.chainStateService.getClientState()
                    .getBoundTargetAnchor(projection.getCurrentGeneration());
            return binding == null || anchor == null ? null : binding.policy();
        }
        if (previewOriginLease.isActive()) {
            return null;
        }
        if (previewState.isActive() && previewTargetPolicy != null) {
            return previewTargetPolicy.policy();
        }
        return PreviewInputSnapshot.currentTargetPolicy();
    }

    /** @return 活动轮或本地动作正等待精确 generation 绑定。 */
    public boolean isTargetPolicyBindingPending() {
        ClientPhaseProjection projection = ClientProxy.clientPhaseProjection;
        boolean activeRound = projection != null && isActivePhase(projection.getCurrentPhase());
        return (activeRound || previewOriginLease.isActive()) && getPresentationTargetPolicy() == null;
    }

    /** @return 当前连接的规则同步状态，独立于活动轮所采用的确认版本。 */
    public TargetRulesStatus getTargetRulesStatus() {
        return MyMod.chainStateService == null ? TargetRulesStatus.UNAVAILABLE
                : MyMod.chainStateService.getClientState().getTargetRulesStatus();
    }

    /** @return 当前连接的规则呈现代际，不作为活动轮的采用版本。 */
    public long getTargetRulesRevision() {
        return MyMod.chainStateService == null ? 0L
                : MyMod.chainStateService.getClientState().getTargetRulesRevision();
    }

    private void stopPreview() {
        // 失活清空输入快照和去抖窗口，下次按键从首 tick 建立新预览。
        currentInputSnapshot = null;
        previewTools.clear();
        targetDebounce.reset();
        resetPreview(true);
    }

    /** 取消旧 generation；生命周期/新目标同时释放 seed 租约和租约内去重身份。 */
    private void resetPreview(boolean clearSeedLease) {
        PreviewSession previous = currentPreviewSession;
        boolean hadPreview = previous != null || previewState.getOrigin() != null
                || remotePreviewRequest.isPending();
        currentPreviewSession = null;
        if (previous != null) {
            previous.cancel();
        }
        if (previewTaskSubscription != null) {
            previewTaskSubscription.unregister();
            previewTaskSubscription = null;
        } else if (previous != null) {
            // 尚未注册 worker 的提前返回仍由主线程释放；已注册任务沿终止清理钩子释放。
            previous.release();
        }

        if (previewState.isActive() || currentTarget != null) {
            MyMod.LOG.debug("[ChainPreview] Stopped preview");
        }

        if (previewState.isActive() || previewState.getOrigin() != null) {
            previewState.clear();
        }
        currentTarget = null;
        previewConcreteFace = 0;
        previewMode = null;
        previewSubMode = null;
        previewTargetPolicy = null;
        previewServerGeneration = Integer.MIN_VALUE;
        remotePreviewRequest.clear();
        if (hadPreview) {
            specialPreviewRequestId++;
        }
        remotePreviewGeneration = 0;
        remotePreviewMaxTargets = 0;
        if (clearSeedLease) {
            previewSeedSnapshot = null;
            previewSeedWorld = null;
            previewOriginLease.reset();
            previewMiningTools = null;
            previewLimitReason = null;
            previewLocked = false;
            lockedServerGeneration = Integer.MIN_VALUE;
        }
        if (MyMod.chainStateService != null) {
            MyMod.chainStateService.getClientState().setPreviewActive(false);
        }
    }

    private ChainTarget getCurrentLookTarget(MovingObjectPosition movingObjectPosition) {
        if (movingObjectPosition == null || movingObjectPosition.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) {
            return null;
        }

        return new ChainTarget(movingObjectPosition.blockX, movingObjectPosition.blockY, movingObjectPosition.blockZ);
    }

    /** 液体源预览使用包含液体的共享射线；其它模式保留原版 objectMouseOver。 */
    private MovingObjectPosition resolveLookHit(
            Minecraft minecraft, EntityPlayer player, ChainSubMode selectedSubMode) {
        if (selectedSubMode != ChainSubMode.INTERACT_LIQUID_SOURCE) {
            return minecraft.objectMouseOver;
        }
        if (minecraft.playerController == null) {
            return null;
        }
        try {
            return InteractionRayTrace.trace(
                    player, minecraft.playerController.getBlockReachDistance(), true);
        } catch (RuntimeException | LinkageError failure) {
            return null;
        }
    }

    /** 冻结与动作请求相同的面语义；隧道使用 accepted source，交互和替换使用命中外法线。 */
    private static int resolveConcreteFace(ChainSubMode subMode, TunnelDirectionSource source,
            EntityPlayer player, MovingObjectPosition hit, ChainTarget target) {
        if (subMode != ChainSubMode.AREA_TUNNEL) {
            ChainSubModeTrigger trigger = ChainSubModeRegistry.getTrigger(subMode);
            if (trigger == ChainSubModeTrigger.RIGHT_CLICK || trigger == ChainSubModeTrigger.RIGHT_CLICK_BLOCK
                    || trigger == ChainSubModeTrigger.LEFT_CLICK_BLOCK) {
                return hit == null ? 1 : AxisAlignedTunnelDirection.normalizeFace(hit.sideHit);
            }
            return 0;
        }
        int lookFace = AxisAlignedTunnelDirection.resolveFace(player);
        if (source != TunnelDirectionSource.HIT_FACE || hit == null || target == null
                || hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK
                || hit.blockX != target.getX() || hit.blockY != target.getY() || hit.blockZ != target.getZ()) {
            return lookFace;
        }
        return AxisAlignedTunnelDirection.resolveHitFaceOrLook(hit.sideHit, lookFace);
    }

    /** 在接受本地输入时冻结全量 ACK 请求界限，显示半径/配额仍独立由 InputSnapshot 持有。 */
    private static TargetPolicyRoundAnchor capturePreviewAnchor(World world, ChainTarget target, int face,
            ChainSubMode subMode, MovingObjectPosition hit, int requestedRadius, int requestedMaxBlocks) {
        if (world.provider == null) {
            return null;
        }
        float hitX = 0.0F;
        float hitY = 0.0F;
        float hitZ = 0.0F;
        ChainSubModeTrigger trigger = ChainSubModeRegistry.getTrigger(subMode);
        if (trigger == ChainSubModeTrigger.RIGHT_CLICK || trigger == ChainSubModeTrigger.RIGHT_CLICK_BLOCK) {
            if (hit == null || hit.hitVec == null) {
                return null;
            }
            hitX = Math.max(0.0F, Math.min(1.0F, (float) (hit.hitVec.xCoord - target.getX())));
            hitY = Math.max(0.0F, Math.min(1.0F, (float) (hit.hitVec.yCoord - target.getY())));
            hitZ = Math.max(0.0F, Math.min(1.0F, (float) (hit.hitVec.zCoord - target.getZ())));
        }
        return new TargetPolicyRoundAnchor(world.provider.dimensionId, target.getX(), target.getY(), target.getZ(),
                face, hitX, hitY, hitZ, requestedRadius, requestedMaxBlocks, null);
    }

    /** 输入快照值发生变化时换代；目标去抖由调用点按语义身份分别处理。 */
    static boolean shouldRestartPreview(PreviewInputSnapshot current, PreviewInputSnapshot next) {
        return current == null || next == null || !current.equals(next);
    }

    static boolean shouldProjectOriginBeforeTraversal(ChainSubMode subMode) {
        return subMode != ChainSubMode.SPECIAL_GT_CABLE_REPLACE;
    }
}
