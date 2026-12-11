package club.heiqi.qz_miner;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import club.heiqi.qz_miner.chain.client.ChainPreviewController;
import club.heiqi.qz_miner.chain.client.ClientCuboidSelectionState;
import club.heiqi.qz_miner.chain.client.CuboidSelectionRenderer;
import club.heiqi.qz_miner.chain.client.ChainPreviewRenderer;
import club.heiqi.qz_miner.chain.client.projection.ChainPreviewPresentationProjection;
import club.heiqi.qz_miner.chain.client.projection.ChainPreviewPresentationTicker;
import club.heiqi.qz_miner.chain.client.projection.ClientPhaseProjection;
import club.heiqi.qz_miner.chain.client.projection.ClientPhaseProjectionSubscriber;
import club.heiqi.qz_miner.chain.eventbus.ChainEventBus;
import club.heiqi.qz_miner.chain.eventbus.ClientChainEventBusDrainer;
import club.heiqi.qz_miner.chain.eventbus.event.ChainPhaseChanged;
import club.heiqi.qz_miner.chain.planner.ChainTarget;
import club.heiqi.qz_miner.chain.planner.TunnelDirectionSource;
import club.heiqi.qz_miner.chain.statemachine.ChainPhase;
import club.heiqi.qz_miner.client.ClientChainConfigSyncDispatch;
import club.heiqi.qz_miner.client.ClientConfigChangeListener;
import club.heiqi.qz_miner.client.ClientConnectionLifecycle;
import club.heiqi.qz_miner.client.ClientConnectionListener;
import club.heiqi.qz_miner.client.ClientMainThreadDispatcher;
import club.heiqi.qz_miner.client.KeyListener;
import club.heiqi.qz_miner.client.RateLimitedRejectDiagnostics;
import club.heiqi.qz_miner.client.toolswap.AutoToolSwapClientAdapter;
import club.heiqi.qz_miner.client.toolswap.AutoToolSwapHooks;
import club.heiqi.qz_miner.client.toolswap.ClientAutoToolSwapPacketDispatch;
import club.heiqi.qz_miner.client.toolswap.QzAutoToolSwapClientTransport;
import club.heiqi.qz_miner.client.toolswap.ToolSwapMinecraftFacade;
import club.heiqi.qz_miner.toolswap.protocol.AutoToolSwapAction;
import club.heiqi.qz_miner.network.BusinessNetworkGate;
import club.heiqi.qz_miner.network.TargetRulesNetwork;
import club.heiqi.qz_miner.network.TargetRulesWireCodec;
import club.heiqi.qz_miner.network.PacketTargetRulesSync;
import club.heiqi.qz_miner.network.PacketTargetPolicyRoundBinding;
import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import club.heiqi.qz_miner.objectrule.TargetPolicy;
import net.minecraft.network.NetworkManager;
import net.minecraft.client.network.NetHandlerPlayClient;
import club.heiqi.qz_miner.network.PacketChainConfigSync;
import club.heiqi.qz_miner.network.MiningToolPolicyWireConfig;
import club.heiqi.qz_miner.toolswap.MiningToolPolicy;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import net.minecraft.network.INetHandler;

public class ClientProxy extends CommonProxy {

    private static final long CONFIG_SYNC_REJECT_DIAG_INTERVAL_NS = TimeUnit.SECONDS.toNanos(10L);
    private static final RateLimitedRejectDiagnostics CONFIG_SYNC_REJECT_DIAG =
            new RateLimitedRejectDiagnostics(CONFIG_SYNC_REJECT_DIAG_INTERVAL_NS);
    /** 事件订阅与合法配置下发后的 ready 回放必须共用同一监听器实例。 */
    private ClientConnectionListener connectionListener;

    private static final ClientChainConfigSyncDispatch.LifecycleGate LIFECYCLE_GATE =
            new ClientChainConfigSyncDispatch.LifecycleGate() {
                @Override
                public boolean isActive(Object token) {
                    return token instanceof ClientConnectionLifecycle.Token
                            && ((ClientConnectionLifecycle.Token) token).isConnectionActive();
                }

                @Override
                public boolean isCurrentAndActive(Object token) {
                    if (!(token instanceof ClientConnectionLifecycle.Token)) {
                        return false;
                    }
                    return ClientConnectionLifecycle.isConnectionCurrentAndActive(
                            (ClientConnectionLifecycle.Token) token);
                }

                @Override
                public boolean publishIfCurrentAndActive(Object token, Runnable publication) {
                    if (!(token instanceof ClientConnectionLifecycle.Token)) {
                        return false;
                    }
                    return ClientConnectionLifecycle.publishIfConnectionCurrentAndActive(
                            (ClientConnectionLifecycle.Token) token, publication);
                }
            };

    /** 自动工具 S2C 只允许在连接与世界均为当前时发布到 adapter。 */
    private static final ClientAutoToolSwapPacketDispatch.LifecycleGate AUTO_TOOL_SWAP_LIFECYCLE_GATE =
            new ClientAutoToolSwapPacketDispatch.LifecycleGate() {
                @Override
                public boolean isActive(Object token) {
                    return token instanceof ClientConnectionLifecycle.Token
                            && ((ClientConnectionLifecycle.Token) token).isWorldActive();
                }

                @Override
                public boolean publishIfCurrentAndActive(Object token, Runnable publication) {
                    return token instanceof ClientConnectionLifecycle.Token
                            && ClientConnectionLifecycle.runIfWorldCurrentAndActive(
                                    (ClientConnectionLifecycle.Token) token, publication);
                }
            };

    public static ChainPreviewController chainPreviewController;
    public static ChainPreviewRenderer chainPreviewRenderer;
    /** 本机玩家的服务端阶段投影。 */
    public static ClientPhaseProjection clientPhaseProjection;
    /** 预览表现投影单例，诊断经 ChainPreviewPresentationProjection.installed() 只读。 */
    public static ChainPreviewPresentationProjection chainPreviewPresentationProjection;
    /** 服务端 ACK 唯一写入的双点选区投影。 */
    public static ClientCuboidSelectionState clientCuboidSelectionState;
    public static CuboidSelectionRenderer cuboidSelectionRenderer;
    /** 客户端阶段投影订阅者。 */
    public static ClientPhaseProjectionSubscriber clientPhaseProjectionSubscriber;
    /** 新版自动工具换位唯一长寿命客户端 adapter。 */
    public static AutoToolSwapClientAdapter autoToolSwapAdapter;
    public static club.heiqi.qz_miner.client.hud.MinerHudController minerHudController;

    @Override
    public void init(FMLInitializationEvent event) {
        super.init(event);
        initializeClientProjections();
        registerWorldPreview();
        registerClientInteraction();
        minerHudController = new club.heiqi.qz_miner.client.hud.MinerHudController();
        minerHudController.register();
        MyMod.LOG.info("[ClientInit] stage=client-integrations-ready "
                + "components=auto-tool-swap,chain-preview,connection-lifecycle,config-listener,key-listener");
    }

    /** 客户端事件总线和服务端状态的本地投影，全部绑定客户端主线程。 */
    private void initializeClientProjections() {
        MyMod.clientChainEventBus = new ChainEventBus();
        MyMod.clientChainEventBus.bindMainThread(Thread.currentThread());
        new ClientChainEventBusDrainer(MyMod.clientChainEventBus).bootstrap();
        clientPhaseProjection = new ClientPhaseProjection();
        clientCuboidSelectionState = new ClientCuboidSelectionState();
        clientPhaseProjectionSubscriber = new ClientPhaseProjectionSubscriber(
                MyMod.clientChainEventBus, clientPhaseProjection);
    }

    /** 控制器、renderer 与表现投影共同承接世界预览，按独立生命周期注册。 */
    private void registerWorldPreview() {
        chainPreviewController = new ChainPreviewController();
        chainPreviewController.register();
        chainPreviewRenderer = new ChainPreviewRenderer(chainPreviewController.getPreviewState());
        chainPreviewRenderer.register();
        chainPreviewPresentationProjection = new ChainPreviewPresentationProjection();
        chainPreviewPresentationProjection.bindMainThread(Thread.currentThread());
        ChainPreviewPresentationProjection.install(chainPreviewPresentationProjection);
        new ChainPreviewPresentationTicker(chainPreviewPresentationProjection).register();
        cuboidSelectionRenderer = new CuboidSelectionRenderer();
        cuboidSelectionRenderer.register();
    }

    /** 输入、连接清理与配置热发布共用既有客户端生命周期入口。 */
    private void registerClientInteraction() {
        club.heiqi.qz_miner.client.settings.MinerRegistryChanges.register();
        autoToolSwapAdapter = new AutoToolSwapClientAdapter(
                true,
                new ToolSwapMinecraftFacade(),
                new QzAutoToolSwapClientTransport());
        AutoToolSwapHooks.install(autoToolSwapAdapter);
        connectionListener = new ClientConnectionListener();
        connectionListener.register();
        new ClientConfigChangeListener().register();
        new KeyListener(autoToolSwapAdapter).register();
    }

    @Override
    public void onModIdMapping(cpw.mods.fml.common.event.FMLModIdMappingEvent event) {
        super.onModIdMapping(event);
        club.heiqi.qz_miner.client.settings.MinerRegistryChanges.remapped();
    }

    /**
     * 处理客户端连锁配置同步下发。
     *
     * <p>本方法由 {@code PacketChainConfigSync.Handler} 在 Netty 线程调用。按
     * {@code netHandler} 对象 identity 捕获 connection token（非全局 capture），
     * 不匹配/inactive 直接丢弃。再经 {@link ClientMainThreadDispatcher} 投递。
     * 主线程任务内：先整包校验，再在 lifecycle 线性化边界内复核 connection 仍 current+active
     * 并写 ChainClientState 三字段。旧连接包在 B 已 connect 后即使全局 current=B 也丢弃。</p>
     *
     * <p>守跨线程只经事件总线：volatile 只提供可见性，不授予 Netty 线程客户端状态写主权。
     * publication 回调禁阻塞、禁反向调用 lifecycle 入口。</p>
     *
     * @param chainRadius        服务端连锁半径上限
     * @param chainMaxBlocks     服务端连锁目标数上限
     * @param matchedTargetCount 已匹配目标数
     * @param netHandler         入包连接 identity（ctx.netHandler）
     */
    @Override
    public void handleClientChainConfigSync(
            int chainRadius, int chainMaxBlocks, int matchedTargetCount, INetHandler netHandler) {
        handleClientChainConfigSync(chainRadius, chainMaxBlocks, matchedTargetCount,
                PacketChainConfigSync.LEGACY_PROTOCOL_VERSION,
                TunnelDirectionSource.legacyDefault().wireCode(), true, netHandler);
    }

    /** v2 S2C：raw 数据只在客户端主线程整包通过后发布 accepted 四字段。 */
    @Override
    public void handleClientChainConfigSync(
            int chainRadius, int chainMaxBlocks, int matchedTargetCount,
            int protocolVersion, int tunnelDirectionCode, boolean rawValid, INetHandler netHandler) {
        handleClientChainConfigSync(chainRadius, chainMaxBlocks, matchedTargetCount,
                protocolVersion, tunnelDirectionCode, rawValid,
                MiningToolPolicyWireConfig.fromPolicy(MiningToolPolicy.heldOnly()), netHandler);
    }

    @Override
    public void handleClientChainConfigSync(
            int chainRadius, int chainMaxBlocks, int matchedTargetCount,
            int protocolVersion, int tunnelDirectionCode, boolean rawValid,
            MiningToolPolicyWireConfig miningToolPolicy, INetHandler netHandler) {
        final ClientConnectionLifecycle.Token capturedToken =
                ClientConnectionLifecycle.captureForConnection(netHandler);
        // 缺少当前活跃连接时直接结束，诊断按有意丢弃处理。
        if (capturedToken == null) {
            return;
        }
        final int receivedRadius = chainRadius;
        final int receivedMaxBlocks = chainMaxBlocks;
        final int receivedMatchedTargetCount = matchedTargetCount;
        final int receivedProtocolVersion = protocolVersion;
        final int receivedTunnelDirectionCode = tunnelDirectionCode;
        final boolean receivedRawValid = rawValid;
        boolean accepted = ClientChainConfigSyncDispatch.dispatch(
                receivedRadius,
                receivedMaxBlocks,
                receivedMatchedTargetCount,
                receivedProtocolVersion,
                receivedTunnelDirectionCode,
                receivedRawValid,
                miningToolPolicy,
                capturedToken,
                LIFECYCLE_GATE,
                new ClientChainConfigSyncDispatch.Dispatcher() {
                    @Override
                    public boolean dispatch(Runnable task) {
                        return ClientMainThreadDispatcher.tryRun(task);
                    }
                },
                new ClientChainConfigSyncDispatch.MiningToolPublication() {
                    @Override
                    public void publish(int radius, int maxBlocks, int matchedCount,
                            TunnelDirectionSource source, MiningToolPolicy policy) {
                        if (MyMod.chainStateService == null) {
                            return;
                        }
                        // 初始 ACK 即使早于本机请求，也必须解开原有 server-ready 重放。
                        if (connectionListener != null) {
                            connectionListener.handleServerReady(capturedToken);
                        }
                        long revision = receivedProtocolVersion == PacketChainConfigSync.PROTOCOL_VERSION
                                ? miningToolPolicy.revision() : 0L;
                        if (!MyMod.chainStateService.getClientState().acceptsMiningToolPolicyRevision(revision)) {
                            return;
                        }
                        if (!policy.equals(MyMod.chainStateService.getClientState().getAcceptedMiningToolPolicy())
                                && chainPreviewController != null) {
                            chainPreviewController.stopPreviewForLifecycle();
                        }
                        MyMod.chainStateService.getClientState().setServerChainRadius(radius);
                        MyMod.chainStateService.getClientState().setServerChainMaxBlocks(maxBlocks);
                        MyMod.chainStateService.getClientState().setServerMatchedTargetCount(matchedCount);
                        MyMod.chainStateService.getClientState().setAcceptedTunnelDirectionSource(source);
                        MyMod.chainStateService.getClientState().setAcceptedMiningToolPolicy(policy, revision);
                        club.heiqi.qz_miner.client.settings.ClientServerConfigFacts.received(capturedToken);
                    }
                });
        if (!accepted) {
            noteConfigSyncDispatchRejected();
        }
    }

    /** 自动工具 round 回包：Netty 仅捕获字段，世界级 gate 内交给 adapter。 */
    @Override
    public void handleClientAutoToolSwapRoundResult(
            final int protocolVersion, final long clientNonce, final long serverRoundId,
            final int resultCode, final int roundState, final long nextActionSequence,
            final long serverTick, final boolean rawValid, INetHandler netHandler) {
        final ClientConnectionLifecycle.Token token = ClientConnectionLifecycle.captureForConnection(netHandler);
        ClientAutoToolSwapPacketDispatch.dispatch(token, AUTO_TOOL_SWAP_LIFECYCLE_GATE,
                new ClientAutoToolSwapPacketDispatch.Dispatcher() {
                    @Override
                    public boolean dispatch(Runnable task) {
                        return ClientMainThreadDispatcher.tryRun(task);
                    }
                }, new Runnable() {
                    @Override
                    public void run() {
                        if (autoToolSwapAdapter != null) {
                            autoToolSwapAdapter.onRoundResult(protocolVersion, clientNonce, serverRoundId,
                                    resultCode, roundState, nextActionSequence, serverTick, rawValid);
                        }
                    }
                });
    }

    /** 自动工具动作回包：仅精确 in-flight 结算会推进 controller。 */
    @Override
    public void handleClientAutoToolSwapActionResult(
            final int protocolVersion, final long serverRoundId, final long actionSequence,
            final int actionCode, final int resultCode, final int roundState, final int anchorSlot,
            final int candidateSlot, final long nextActionSequence, final long serverTick,
            final boolean rawValid, INetHandler netHandler) {
        final ClientConnectionLifecycle.Token token = ClientConnectionLifecycle.captureForConnection(netHandler);
        ClientAutoToolSwapPacketDispatch.dispatch(token, AUTO_TOOL_SWAP_LIFECYCLE_GATE,
                new ClientAutoToolSwapPacketDispatch.Dispatcher() {
                    @Override
                    public boolean dispatch(Runnable task) {
                        return ClientMainThreadDispatcher.tryRun(task);
                    }
                }, new Runnable() {
                    @Override
                    public void run() {
                        if (autoToolSwapAdapter != null) {
                            autoToolSwapAdapter.onActionResult(protocolVersion, serverRoundId, actionSequence,
                                    actionCode, resultCode, roundState, anchorSlot, candidateSlot,
                                    nextActionSequence, serverTick, rawValid);
                        }
                    }
                });
    }

    /** 自动工具专用 phase 回包：只接受协议层递增 phaseSequence。 */
    @Override
    public void handleClientAutoToolSwapRoundPhase(
            final int protocolVersion, final long serverRoundId, final long phaseSequence,
            final int phaseOrdinal, final int generation, final long serverTick,
            final boolean rawValid, INetHandler netHandler) {
        final ClientConnectionLifecycle.Token token = ClientConnectionLifecycle.captureForConnection(netHandler);
        ClientAutoToolSwapPacketDispatch.dispatch(token, AUTO_TOOL_SWAP_LIFECYCLE_GATE,
                new ClientAutoToolSwapPacketDispatch.Dispatcher() {
                    @Override
                    public boolean dispatch(Runnable task) {
                        return ClientMainThreadDispatcher.tryRun(task);
                    }
                }, new Runnable() {
                    @Override
                    public void run() {
                        if (autoToolSwapAdapter != null) {
                            autoToolSwapAdapter.onRoundPhase(protocolVersion, serverRoundId, phaseSequence,
                                    phaseOrdinal, generation, serverTick, rawValid);
                        }
                    }
                });
    }

    /** 框选 ACK 经 connection identity 和客户端主线程 gate 后发布。 */
    @Override
    public void handleClientCuboidSelectionSync(
            final int protocolVersion, final long revision, final int acceptedFlag, final int reasonCode,
            final int pointMask, final int point1Dimension, final int point1X, final int point1Y, final int point1Z,
            final int point2Dimension, final int point2X, final int point2Y, final int point2Z,
            final boolean rawValid, INetHandler netHandler) {
        final ClientConnectionLifecycle.Token token = ClientConnectionLifecycle.captureForConnection(netHandler);
        if (token == null) return;
        ClientMainThreadDispatcher.tryRun(new Runnable() {
            @Override
            public void run() {
                if (!ClientConnectionLifecycle.isWorldCurrentAndActive(token)
                        || clientCuboidSelectionState == null) return;
                boolean published = clientCuboidSelectionState.publish(
                        protocolVersion, revision, acceptedFlag, pointMask,
                        point1Dimension, point1X, point1Y, point1Z,
                        point2Dimension, point2X, point2Y, point2Z, rawValid);
                if (published && acceptedFlag == 0) {
                    MyMod.LOG.info("[CuboidSelection] Server rejected selection reasonCode={}",
                            Integer.valueOf(reasonCode));
                }
            }
        });
    }

    @Override
    public boolean isBusinessNetworkReady() {
        Object handler = ClientConnectionLifecycle.capture().connectionIdentity();
        return handler instanceof NetHandlerPlayClient
                && BusinessNetworkGate.allows(((NetHandlerPlayClient) handler).getNetworkManager());
    }

    @Override
    public void onBusinessChannelChanged(NetworkManager manager, final boolean available) {
        super.onBusinessChannelChanged(manager, available);
        final ClientConnectionLifecycle.Token token =
                ClientConnectionLifecycle.captureForConnection(manager.getNetHandler());
        if (token == null) {
            return;
        }
        ClientMainThreadDispatcher.tryRun(new Runnable() {
            @Override
            public void run() {
                ClientConnectionLifecycle.runIfConnectionCurrentAndActive(token, new Runnable() {
                    @Override
                    public void run() {
                        if (available && connectionListener != null) {
                            if (MyMod.chainStateService != null
                                    && MyMod.chainStateService.getClientState().getTargetRulesStatus()
                                        == club.heiqi.qz_miner.chain.state.TargetRulesStatus.UNAVAILABLE) {
                                MyMod.chainStateService.getClientState().beginTargetRulesSync(
                                        token.connectionGeneration());
                            }
                            connectionListener.handleBusinessChannelAvailable(token);
                        } else if (!available && MyMod.chainStateService != null) {
                            ClientConnectionLifecycle.invalidateReadyReplay(token);
                            MyMod.chainStateService.getClientState().clearTargetRulesSync();
                        }
                    }
                });
            }
        });
    }

    @Override
    public void handleClientTargetRulesSync(final PacketTargetRulesSync message, INetHandler handler) {
        final ClientConnectionLifecycle.Token token = ClientConnectionLifecycle.captureForConnection(handler);
        if (token == null || message == null || !message.valid) {
            return;
        }
        ClientMainThreadDispatcher.tryRun(new Runnable() {
            @Override
            public void run() {
                ClientConnectionLifecycle.runIfConnectionCurrentAndActive(token, new Runnable() {
                    @Override
                    public void run() {
                        if (MyMod.chainStateService == null || !isBusinessNetworkReady()) {
                            return;
                        }
                        try {
                            TargetPolicy policy = TargetPolicy.of(message.serverRevision, message.playerRevision,
                                    TargetRulesWireCodec.decodeRuleSection(message.serverRules, true),
                                    TargetRulesWireCodec.decodeRuleSection(message.playerRules, false));
                            if (message.kind == PacketTargetRulesSync.BOUND) {
                                if (ClientConnectionLifecycle.isWorldCurrentAndActive(token)) {
                                    MyMod.chainStateService.getClientState().applyBoundTargetPolicy(
                                            token.connectionGeneration(), message.generation, policy);
                                }
                            } else {
                                MyMod.chainStateService.getClientState().applyTargetRulesSync(
                                        token.connectionGeneration(), message.sequence, message.requestedRevision,
                                        message.accepted, message.hasAccepted, policy);
                            }
                        } catch (IllegalArgumentException failure) {
                            MyMod.LOG.warn("[TargetRules] 服务端规则正文非法，保留已确认快照", failure);
                        }
                    }
                });
            }
        });
    }

    @Override
    public void handleClientTargetPolicyRoundBinding(final PacketTargetPolicyRoundBinding message, INetHandler handler) {
        final ClientConnectionLifecycle.Token token = ClientConnectionLifecycle.captureForConnection(handler);
        if (token == null || message == null || !message.valid) {
            return;
        }
        ClientMainThreadDispatcher.tryRun(new Runnable() {
            @Override
            public void run() {
                ClientConnectionLifecycle.runIfWorldCurrentAndActive(token, new Runnable() {
                    @Override
                    public void run() {
                        if (MyMod.chainStateService == null || !isBusinessNetworkReady()) {
                            return;
                        }
                        ChainSubMode subMode = null;
                        for (ChainSubMode mode : ChainSubMode.values()) {
                            if (mode.getRuleId().equals(message.mode)) {
                                subMode = mode;
                                break;
                            }
                        }
                        if (subMode == null) {
                            return;
                        }
                        boolean known = MyMod.chainStateService.getClientState().bindTargetPolicy(
                                message.generation, message.serverRevision, message.playerRevision, subMode,
                                message.seedRegistry.isEmpty() ? null : message.seedRegistry, message.seedMetadata,
                                message.anchor);
                        if (!known && MyMod.chainStateService.getClientState()
                                .shouldRequestTargetPolicyResync(message.generation)) {
                            TargetRulesNetwork.requestResync(message.generation);
                        }
                    }
                });
            }
        });
    }

    /** 复用既有客户端 tick；仅缺失本轮绑定持续超时后补一次，不重发常态规则。 */
    public static void pollMissingTargetPolicyResync() {
        final ClientConnectionLifecycle.Token token = ClientConnectionLifecycle.capture();
        if (!token.isWorldActive() || MyMod.chainStateService == null || clientPhaseProjection == null
                || !MyMod.proxy.isBusinessNetworkReady()) {
            return;
        }
        ClientConnectionLifecycle.runIfWorldCurrentAndActive(token, new Runnable() {
            @Override
            public void run() {
                ChainPhase phase = clientPhaseProjection.getCurrentPhase();
                boolean active = phase == ChainPhase.PLANNING || phase == ChainPhase.RUNNING
                        || phase == ChainPhase.FINISHING;
                int generation = clientPhaseProjection.getCurrentGeneration();
                if (MyMod.chainStateService.getClientState().pollMissingTargetPolicyResync(
                        generation, active, System.nanoTime())) {
                    try {
                        TargetRulesNetwork.requestResync(generation);
                    } catch (RuntimeException failure) {
                        MyMod.LOG.warn("[TargetRules] 本轮缺失绑定补同步发送失败，不反复重试", failure);
                    } catch (LinkageError failure) {
                        MyMod.LOG.warn("[TargetRules] 本轮补同步传输不可用，不反复重试", failure);
                    }
                }
            }
        });
    }

    private static void noteConfigSyncDispatchRejected() {
        CONFIG_SYNC_REJECT_DIAG.note(System.nanoTime(), new RateLimitedRejectDiagnostics.BatchLogger() {
            @Override
            public void log(long batchCount) {
                MyMod.LOG.warn(
                        "[ChainConfigSync] Client dispatcher rejected {} packet(s); dropped without cross-lifecycle retry",
                        Long.valueOf(batchCount));
            }
        });
    }

    /**
     * 测试钩子：拒绝诊断聚合器。
     *
     * @return 配置同步拒绝诊断
     */
    static RateLimitedRejectDiagnostics configSyncRejectDiagnosticsForTests() {
        return CONFIG_SYNC_REJECT_DIAG;
    }

    /**
     * 处理 LootGames 扫雷预览响应。
     *
     * <p>Netty 线程按 netHandler 捕获 token；主线程在 world-active gate 内应用 preview。
     * 旧连接/旧世界包 no-op。</p>
     *
     * @param requestId  请求 id
     * @param origin     原点
     * @param targets    目标
     * @param netHandler 入包连接 identity
     */
    @Override
    public void handleClientLootGamesMinesweeperPreview(
            int requestId, ChainTarget origin, List<ChainTarget> targets, INetHandler netHandler) {
        final ClientConnectionLifecycle.Token capturedToken =
                ClientConnectionLifecycle.captureForConnection(netHandler);
        if (capturedToken == null || !capturedToken.isWorldActive()) {
            return;
        }
        final int capturedRequestId = requestId;
        final ChainTarget originSnapshot = origin;
        final List<ChainTarget> targetSnapshot =
                targets == null ? new ArrayList<ChainTarget>() : new ArrayList<ChainTarget>(targets);
        ClientMainThreadDispatcher.run(new Runnable() {
            @Override
            public void run() {
                ClientConnectionLifecycle.runIfWorldCurrentAndActive(capturedToken, new Runnable() {
                    @Override
                    public void run() {
                        if (chainPreviewController == null) {
                            return;
                        }
                        chainPreviewController.applyLootGamesMinesweeperPreview(
                                capturedRequestId, originSnapshot, targetSnapshot);
                    }
                });
            }
        });
    }

    /**
     * 处理连锁阶段快照下发。
     *
     * <p>Netty 按 netHandler 捕获 token 与包数据；主线程在 world-active gate 内发布到 clientChainEventBus。</p>
     *
     * @param phaseOrdinal 目标态 ordinal
     * @param generation   转移后的新代际
     * @param serverRoundId 服务端真实轮次身份，零值合法
     * @param serverTick   发布时服务端 tick（诊断）
     * @param netHandler   入包连接 identity
     */
    @Override
    public void handleClientChainPhaseSnapshot(
            int phaseOrdinal, int generation, long serverRoundId, long serverTick, INetHandler netHandler) {
        final ClientConnectionLifecycle.Token capturedToken =
                ClientConnectionLifecycle.captureForConnection(netHandler);
        if (capturedToken == null || !capturedToken.isWorldActive()) {
            return;
        }
        final int capturedPhaseOrdinal = phaseOrdinal;
        final int capturedGeneration = generation;
        final long capturedServerRoundId = serverRoundId;
        final long capturedServerTick = serverTick;
        ClientMainThreadDispatcher.run(new Runnable() {
            @Override
            public void run() {
                ClientConnectionLifecycle.runIfWorldCurrentAndActive(capturedToken, new Runnable() {
                    @Override
                    public void run() {
                        if (MyMod.clientChainEventBus == null) {
                            return;
                        }
                        ChainPhase[] phases = ChainPhase.values();
                        if (capturedPhaseOrdinal < 0 || capturedPhaseOrdinal >= phases.length
                                || capturedGeneration < 0 || capturedServerRoundId < 0L) {
                            return;
                        }
                        ChainPhase toPhase = phases[capturedPhaseOrdinal];
                        if (toPhase == ChainPhase.IDLE && MyMod.chainStateService != null) {
                            MyMod.chainStateService.getClientState().clearTargetRoundBinding(capturedGeneration);
                        }
                        // from 填 IDLE 占位，订阅者消费 toPhase；gate 内仅执行短小 offer。
                        MyMod.clientChainEventBus.publish(new ChainPhaseChanged(
                                null,
                                capturedServerRoundId,
                                capturedGeneration,
                                ChainPhase.IDLE,
                                toPhase,
                                capturedServerTick,
                                System.nanoTime()));
                    }
                });
            }
        });
    }
}
