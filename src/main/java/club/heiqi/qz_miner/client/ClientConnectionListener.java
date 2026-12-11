package club.heiqi.qz_miner.client;

import club.heiqi.qz_miner.ClientProxy;
import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.chain.client.projection.ChainPreviewPresentationProjection;
import club.heiqi.qz_miner.chain.client.projection.ChainPreviewPresentationTicker;
import club.heiqi.qz_miner.config.CommittedSnapshot;
import club.heiqi.qz_miner.config.ConfigBootstrap;
import club.heiqi.qz_miner.config.ConfigSemanticValidator.ValidatedSnapshot;
import club.heiqi.qz_miner.network.PacketChainConfigRequest;
import club.heiqi.qz_miner.network.PacketChainModeSwitch;
import club.heiqi.qz_miner.network.PacketChainSubModeSwitch;
import cpw.mods.fml.client.FMLClientHandler;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.WorldEvent;

/**
 * 将 Forge 连接与世界事件转换为带 identity token 的主线程初始化、接管和清理。
 *
 * <p>真实 handler/world 引用及转移代际隔离迟到事件；仅成功转移时调度回调，重复事件幂等结束。
 * 新连接先统一清旧资源，再初始化投影和发送 C2S；同连接换世界仅清世界资源，保留连接级事实。
 * 首次世界绑定保留初始化状态。
 * 生产回调在 lifecycle monitor 内执行，保持短小并沿单向生命周期入口组织；
 * connect 回调中的 C2S 发送仍处于该监视器范围内。</p>
 */
@SideOnly(Side.CLIENT)
public class ClientConnectionListener {

    /**
     * 主线程任务调度边界。
     *
     * <p>生产委托 {@link ClientMainThreadDispatcher}；测试可注入队列实现以确定性 drain。</p>
     */
    interface TaskDispatcher {
        /**
         * @param task 待在客户端主线程语义下执行的任务
         */
        void run(Runnable task);
    }

    /** 生命周期清理子项边界；生产调用真实资源，测试可逐项注入故障。 */
    interface CleanupActions {
        void clearTargetRulesPending();
        void stopPreviewTask();
        void disposeRenderer();
        void clearPhase();
        void clearEventPending();
        void resetToolSwap();
    }

    private static final TaskDispatcher PRODUCTION_DISPATCHER = new TaskDispatcher() {
        @Override
        public void run(Runnable task) {
            ClientMainThreadDispatcher.run(task);
        }
    };

    private final TaskDispatcher dispatcher;
    private final CleanupActions cleanupActions;

    /**
     * 测试钩子：非 null 时替代真实资源清理（不停订阅关系）。
     * 生产路径保持 null。
     */
    volatile java.util.function.Consumer<String> cleanupHookForTests;

    /**
     * 测试钩子：非 null 时替代真实连接初始化（reset 投影 + C2S）。
     * 生产路径保持 null。
     */
    volatile Runnable initHookForTests;

    /** 测试钩子：非 null 时替代 ready 后的真实四包重放。 */
    volatile Runnable replayHookForTests;

    /**
     * 生产默认构造：调度经 {@link ClientMainThreadDispatcher}。
     */
    public ClientConnectionListener() {
        this(PRODUCTION_DISPATCHER);
    }

    /**
     * 可注入主线程调度边界（测试用；生产走无参构造）。
     *
     * @param dispatcher 主线程调度；null 时回落生产 dispatcher
     */
    ClientConnectionListener(TaskDispatcher dispatcher) {
        this(dispatcher, null);
    }

    /** 可注入调度与清理子项，供 listener 真实入口故障隔离测试使用。 */
    ClientConnectionListener(TaskDispatcher dispatcher, CleanupActions cleanupActions) {
        this.dispatcher = dispatcher != null ? dispatcher : PRODUCTION_DISPATCHER;
        this.cleanupActions = cleanupActions;
    }

    /**
     * 注册客户端连接与世界生命周期监听。
     */
    public void register() {
        FMLCommonHandler.instance().bus().register(this);
        MinecraftForge.EVENT_BUS.register(this);
    }

    /**
     * 连上服务器：字段提取后委托 {@link #handleConnected(Object)}。
     *
     * @param event 客户端连服事件
     */
    @SubscribeEvent
    public void onClientConnected(FMLNetworkEvent.ClientConnectedToServerEvent event) {
        handleConnected(event.handler);
    }

    /**
     * 断线：字段提取后委托 {@link #handleDisconnected(Object)}。
     *
     * @param event 客户端断线事件
     */
    @SubscribeEvent
    public void onClientDisconnected(FMLNetworkEvent.ClientDisconnectionFromServerEvent event) {
        handleDisconnected(event.handler);
    }

    /**
     * 世界加载：字段提取后委托 {@link #handleWorldLoad(Object, boolean)}。
     *
     * @param event 世界加载事件
     */
    @SubscribeEvent
    public void onWorldLoad(WorldEvent.Load event) {
        if (event.world == null) {
            return;
        }
        handleWorldLoad(event.world, event.world.isRemote);
    }

    /**
     * 世界卸载：字段提取后委托 {@link #handleWorldUnload(Object, boolean)}。
     *
     * @param event 世界卸载事件
     */
    @SubscribeEvent
    public void onWorldUnload(WorldEvent.Unload event) {
        if (event.world == null) {
            return;
        }
        handleWorldUnload(event.world, event.world.isRemote);
    }

    /**
     * 连上服务器：以 handler 建 connection token；仅 transitioned 时调度主线程
     * 接管清理 + 连接初始化。重复 connect no-op。
     *
     * <p>生产 {@link #onClientConnected} 与纯 JVM 测试共用本入口。</p>
     *
     * @param handler 连接 identity（生产为 {@code event.handler}）
     */
    void handleConnected(Object handler) {
        final ClientConnectionLifecycle.TransitionResult result =
                ClientConnectionLifecycle.connect(handler);
        if (!shouldScheduleConnectionInit(result)) {
            return;
        }
        final ClientConnectionLifecycle.Token token = result.token();
        dispatcher.run(new Runnable() {
            @Override
            public void run() {
                runConnectionTakeoverAndInit(token);
            }
        });
    }

    /** 合法配置 S2C 证明服务端 endpoint 已登记；排队后按 connection generation 单次重放。 */
    public void handleServerReady(final ClientConnectionLifecycle.Token token) {
        if (!ClientConnectionLifecycle.markServerReady(token)) {
            return;
        }
        dispatcher.run(new Runnable() {
            @Override
            public void run() {
                runReadyReplay(token);
            }
        });
    }

    /** REGISTER 只恢复发送能力，不能抢占合法 S2C 的 endpoint-ready 证据。 */
    public void handleBusinessChannelAvailable(final ClientConnectionLifecycle.Token token) {
        if (!ClientConnectionLifecycle.isServerReady(token)) {
            return;
        }
        dispatcher.run(new Runnable() {
            @Override
            public void run() {
                runReadyReplay(token);
            }
        });
    }

    /**
     * 断线：仅 handler 为当前连接且 active 时转 inactive 并排队 cleanup。
     * 迟到/重复 disconnect no-op，不调度新清理。
     *
     * <p>生产 {@link #onClientDisconnected} 与纯 JVM 测试共用本入口。</p>
     *
     * @param handler 断线事件的 handler
     */
    void handleDisconnected(Object handler) {
        ClientConnectionLifecycle.DisconnectResult result =
                ClientConnectionLifecycle.disconnect(handler);
        if (!result.transitioned()) {
            return;
        }
        final ClientConnectionLifecycle.Token cleanupToken = result.token();
        dispatcher.run(new Runnable() {
            @Override
            public void run() {
                ClientConnectionLifecycle.runIfInactiveDisconnectCurrent(cleanupToken, new Runnable() {
                    @Override
                    public void run() {
                        // 受控主线程 callback（lifecycle monitor 内）：禁阻塞、禁反向 lifecycle 入口
                        clearTargetRulesSyncIsolated();
                        cleanupLifecycleResources("client-disconnect");
                    }
                });
            }
        });
    }

    /**
     * 客户端远端世界加载：绑定 world identity；仅 transitioned 且 replaced 时调度接管清理。
     * 首次 bind 不调度清理；重复 load no-op。
     *
     * <p>生产 {@link #onWorldLoad} 与纯 JVM 测试共用本入口。</p>
     *
     * @param world 世界 identity
     * @param remote 是否客户端远端世界（{@code world.isRemote}）
     */
    void handleWorldLoad(Object world, boolean remote) {
        if (world == null || !remote) {
            return;
        }
        final ClientConnectionLifecycle.TransitionResult result =
                ClientConnectionLifecycle.bindWorld(world);
        if (!shouldScheduleWorldTakeoverCleanup(result)) {
            return;
        }
        final ClientConnectionLifecycle.Token token = result.token();
        dispatcher.run(new Runnable() {
            @Override
            public void run() {
                runWorldTakeoverCleanup(token);
            }
        });
    }

    /**
     * 客户端世界卸载：仅当前 world identity 且连接仍 current 时解绑并清理。
     * 旧 world / 重复 unload / disconnect 后 unload no-op。
     *
     * <p>生产 {@link #onWorldUnload} 与纯 JVM 测试共用本入口。</p>
     *
     * @param world 卸载的 world
     * @param remote 是否客户端远端世界
     */
    void handleWorldUnload(Object world, boolean remote) {
        if (world == null || !remote) {
            return;
        }
        ClientConnectionLifecycle.WorldUnbindResult result =
                ClientConnectionLifecycle.unbindWorld(world);
        if (!result.transitioned()) {
            return;
        }
        final ClientConnectionLifecycle.Token cleanupToken = result.token();
        dispatcher.run(new Runnable() {
            @Override
            public void run() {
                ClientConnectionLifecycle.runIfWorldUnbindCurrent(cleanupToken, new Runnable() {
                    @Override
                    public void run() {
                        // 受控主线程 callback（lifecycle monitor 内）：禁阻塞、禁反向 lifecycle 入口
                        cleanupLifecycleResources("client-world-unload");
                    }
                });
            }
        });
    }

    /**
     * 是否应调度连接初始化：仅 transitioned=true。
     *
     * @param result connect 转移结果
     * @return 应调度时为 true
     */
    static boolean shouldScheduleConnectionInit(ClientConnectionLifecycle.TransitionResult result) {
        return result != null && result.transitioned();
    }

    /**
     * 是否应调度 world 接管清理：transitioned 且替换了先前 active world。
     *
     * <p>仅 active world 被替换时清理世界资源，首次绑定保留连接初始化结果。</p>
     *
     * @param result bindWorld 转移结果
     * @return 应调度时为 true
     */
    static boolean shouldScheduleWorldTakeoverCleanup(ClientConnectionLifecycle.TransitionResult result) {
        return result != null && result.transitioned() && result.replacedPreviousLifecycle();
    }

    /**
     * 在 connection current+active gate 内执行统一接管清理 + 连接初始化。
     *
     * <p>受控主线程 callback 在 lifecycle monitor 内：先 takeover cleanup（停预览/释 GPU/
     * 清 phase/pending），再 reset 投影并发 C2S；任一清理子项失败仍继续其余清理与初始化。
     * 禁阻塞、禁反向 lifecycle 入口。
     * 不清订阅关系。</p>
     *
     * @param token connect 返回的 active token
     * @return gate 放行并执行时为 true
     */
    boolean runConnectionTakeoverAndInit(ClientConnectionLifecycle.Token token) {
        return ClientConnectionLifecycle.runIfConnectionCurrentAndActive(token, new Runnable() {
            @Override
            public void run() {
                // 受控主线程 callback（lifecycle monitor 内）：禁阻塞、禁反向 lifecycle 入口
                clearTargetRulesSyncIsolated();
                cleanupLifecycleResources("connection-takeover");
                initializeConnectionState(token);
                ClientConnectionLifecycle.markConnectionInitComplete(token);
                replayIfReady(token);
            }
        });
    }

    /** ready 回调排队后再次复核连接，防止旧连接在断开或接管后发送。 */
    boolean runReadyReplay(final ClientConnectionLifecycle.Token token) {
        return ClientConnectionLifecycle.runIfConnectionCurrentAndActive(token, new Runnable() {
            @Override
            public void run() {
                replayIfReady(token);
            }
        });
    }

    private void replayIfReady(ClientConnectionLifecycle.Token token) {
        // 通道未开放时不消耗回放资格，后续真实 REGISTER 事件会再次触发。
        if (replayHookForTests == null && !MyMod.proxy.isBusinessNetworkReady()) {
            return;
        }
        if (!ClientConnectionLifecycle.claimReadyReplay(token)) {
            return;
        }
        if (replayHookForTests != null) {
            replayHookForTests.run();
            return;
        }
        CommittedSnapshot committed = ConfigBootstrap.currentCommittedSnapshot();
        sendCurrentConnectionMirror(token, committed, "endpoint-ready");
    }

    /**
     * 在 world current+active gate 内执行统一接管清理。
     *
     * <p>不发送连接级 C2S、不重置无关连接投影。受控主线程 callback 在 lifecycle monitor 内。</p>
     *
     * @param token bindWorld 返回的 active world token
     * @return gate 放行并执行时为 true
     */
    boolean runWorldTakeoverCleanup(ClientConnectionLifecycle.Token token) {
        return ClientConnectionLifecycle.runIfWorldCurrentAndActive(token, new Runnable() {
            @Override
            public void run() {
                // 受控主线程 callback（lifecycle monitor 内）：禁阻塞、禁反向 lifecycle 入口
                cleanupLifecycleResources("world-takeover");
            }
        });
    }

    /**
     * 连接初始化：requested 取本地 validated snapshot；server 投影回落 snapshot 且 matchedCount=0，
     * 防止新服务器首包前沿用旧值。非单人发 C2S。
     *
     * <p>须在 connection-active gate 内调用。网络发送仍在本路径（P2：monitor 内 I/O）。</p>
     */
    void initializeConnectionState(ClientConnectionLifecycle.Token connectionToken) {
        // 连接 fallback 投影重置同时失效确认；换世界不触碰连接级已确认事实。
        club.heiqi.qz_miner.client.settings.ClientServerConfigFacts.clear();
        if (initHookForTests != null) {
            initHookForTests.run();
            return;
        }
        if (MyMod.chainStateService == null) {
            return;
        }
        // 一个连接初始化只捕获一次，规则正文与 revision 来自同一提交包装。
        final CommittedSnapshot committed = ConfigBootstrap.currentCommittedSnapshot();
        final ValidatedSnapshot snapshot = committed.snapshot;
        MyMod.chainStateService.getClientState().beginTargetRulesSync(
                connectionToken.connectionGeneration());
        MyMod.chainStateService.setClientRequestedChainConfig(snapshot.chainRadius, snapshot.chainMaxBlocks);
        // 只改必要客户端投影：server radius/maxBlocks 回落本地 snapshot，matchedCount 清零
        MyMod.chainStateService.getClientState().setServerChainRadius(snapshot.chainRadius);
        MyMod.chainStateService.getClientState().setServerChainMaxBlocks(snapshot.chainMaxBlocks);
        MyMod.chainStateService.getClientState().setServerMatchedTargetCount(0);
        MyMod.chainStateService.getClientState().resetAcceptedTunnelDirectionSource();
        MyMod.chainStateService.getClientState().resetAcceptedMiningToolPolicy();

        sendCurrentConnectionMirror(connectionToken, committed, "connection-init");
    }

    /** 连接事件完整镜像必须强制发送；此前 best-effort 上传可能早于服务端 endpoint 登记。 */
    private void sendCurrentConnectionMirror(ClientConnectionLifecycle.Token connectionToken,
            CommittedSnapshot committed, String reason) {
        if (MyMod.chainStateService == null || MyMod.networkMain == null || committed == null) {
            return;
        }
        if (!MyMod.proxy.isBusinessNetworkReady()) {
            return;
        }
        final ValidatedSnapshot snapshot = committed.snapshot;
        MyMod.networkMain.network.sendToServer(new PacketChainModeSwitch(
                MyMod.chainStateService.getClientState().getSelectedMode()));
        MyMod.networkMain.network.sendToServer(new PacketChainSubModeSwitch(
                MyMod.chainStateService.getClientState().getSelectedSubMode()));
        MyMod.chainStateService.getClientState().registerMiningToolPolicyRequest(committed.epoch);
        MyMod.networkMain.network.sendToServer(new PacketChainConfigRequest(
                snapshot.chainRadius, snapshot.chainMaxBlocks, snapshot.tunnelDirectionSource,
                snapshot.miningToolPolicy, committed.epoch));
        ClientConfigChangeListener.syncClientTargetRules(committed, true);
        MyMod.LOG.debug("[TargetRules] 已发送连接规则镜像 connection={} revision={} reason={}",
                Long.valueOf(connectionToken.connectionGeneration()), Long.valueOf(committed.epoch), reason);
    }

    /**
     * 统一清理：reset 无网络点击的工具换位、停预览、释放 GPU、清 phase、清 client event bus pending。
     *
     * <p>在对应 lifecycle gate 内调用，沿单向入口收口。
     * disconnect、unload 与接管共用此实现，event-bus 订阅保留供后续生命周期复用。</p>
     *
     * @param reason 清理原因
     */
    void cleanupLifecycleResources(String reason) {
        if (MyMod.chainStateService != null) {
            MyMod.chainStateService.getClientState().clearTargetRoundBindings();
        }
        if (cleanupHookForTests != null) {
            runCleanupStep("test-hook", new Runnable() { @Override public void run() {
                cleanupHookForTests.accept(reason);
            }});
            return;
        }
        MyMod.LOG.debug("[ChainPreview] Cleaning preview lifecycle resources, reason={}", reason);
        runCleanupStep("miner-hud", () -> {
            if (ClientProxy.minerHudController != null) ClientProxy.minerHudController.clear();
        });
        runCleanupStep("tunnel-direction", new Runnable() { @Override public void run() {
            if (MyMod.chainStateService != null) {
                MyMod.chainStateService.getClientState().resetAcceptedTunnelDirectionSource();
            }
        }});
        runCleanupStep("cuboid-selection", new Runnable() { @Override public void run() {
            if (ClientProxy.clientCuboidSelectionState != null) {
                ClientProxy.clientCuboidSelectionState.clear();
            }
        }});
        runCleanupStep("auto-tool-swap", new Runnable() { @Override public void run() {
            if (cleanupActions != null) cleanupActions.resetToolSwap();
            else if (ClientProxy.autoToolSwapAdapter != null) ClientProxy.autoToolSwapAdapter.resetForLifecycle();
        }});
        runCleanupStep("preview-task", new Runnable() { @Override public void run() {
            if (cleanupActions != null) cleanupActions.stopPreviewTask();
            else if (ClientProxy.chainPreviewController != null) ClientProxy.chainPreviewController.stopPreviewForLifecycle();
        }});
        runCleanupStep("gpu-renderer", new Runnable() { @Override public void run() {
            if (cleanupActions != null) cleanupActions.disposeRenderer();
            else if (ClientProxy.chainPreviewRenderer != null) ClientProxy.chainPreviewRenderer.disposeForLifecycle();
        }});
        runCleanupStep("phase", new Runnable() { @Override public void run() {
            if (cleanupActions != null) cleanupActions.clearPhase();
            else if (ClientProxy.clientPhaseProjection != null) ClientProxy.clientPhaseProjection.clear();
        }});
        // 清当前 header 并递增生命周期 epoch，保留实例供重连后恢复采样。
        runCleanupStep("preview-presentation", new Runnable() { @Override public void run() {
            ChainPreviewPresentationTicker.bumpLifecycleEpoch();
            ChainPreviewPresentationProjection installedProjection =
                ChainPreviewPresentationProjection.installed();
            if (installedProjection != null) {
                installedProjection.clear();
            }
        }});
        // 防旧 phase 在 cleanup 后仍 drain 回写投影；不清订阅
        runCleanupStep("event-pending", new Runnable() { @Override public void run() {
            if (cleanupActions != null) cleanupActions.clearEventPending();
            else if (MyMod.clientChainEventBus != null) MyMod.clientChainEventBus.clearPending();
        }});
    }

    /** 独立执行清理子项，记录运行及链接异常后继续其余清理。 */
    static void runCleanupStep(String step, Runnable cleanup) {
        try {
            cleanup.run();
        } catch (RuntimeException exception) {
            MyMod.LOG.warn("[Lifecycle] Cleanup step {} failed; continuing", step, exception);
        } catch (LinkageError error) {
            MyMod.LOG.warn("[Lifecycle] Cleanup step {} linkage failed; continuing", step, error);
        }
    }

    /** 连接接管或断开时清掉旧连接的对象组请求记录。 */
    private void clearTargetRulesSyncIsolated() {
        runCleanupStep("mining-tool-policy", new Runnable() {
            @Override
            public void run() {
                if (MyMod.chainStateService != null) {
                    MyMod.chainStateService.getClientState().resetAcceptedMiningToolPolicy();
                }
            }
        });
        runCleanupStep("target-rules-pending", new Runnable() { @Override public void run() {
            if (cleanupActions != null) cleanupActions.clearTargetRulesPending();
            else if (MyMod.chainStateService != null) MyMod.chainStateService.getClientState().clearTargetRulesSync();
        }});
    }
}
