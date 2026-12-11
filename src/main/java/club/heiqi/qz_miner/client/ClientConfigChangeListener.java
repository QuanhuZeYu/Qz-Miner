package club.heiqi.qz_miner.client;

import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.ClientProxy;
import club.heiqi.qz_miner.config.CommittedSnapshot;
import club.heiqi.qz_miner.config.ConfigBootstrap;
import club.heiqi.qz_miner.config.ConfigSemanticValidator.ValidatedSnapshot;
import club.heiqi.qz_miner.config.ConfigSnapshotDispatch;
import club.heiqi.qz_miner.config.ConfigSnapshotDispatch.Mailbox;
import club.heiqi.qz_miner.config.ConfigValueBridge;
import club.heiqi.qz_miner.network.PacketChainConfigRequest;
import club.heiqi.qz_miner.network.TargetRulesNetwork;
import club.heiqi.qz_miner.chain.planner.TunnelDirectionSource;
import club.heiqi.qz_miner.toolswap.MiningToolPolicy;
import club.heiqi.qz_miner.thread.ServerMainThreadDispatcher;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;

/**
 * 接收 Miner 已成功提交的不可变令牌，分别派发到 client 与集成服主线程。
 * 远程多人客户端不写 general 字段；连接同步仍使用统一生命周期 token。
 */
@SideOnly(Side.CLIENT)
public class ClientConfigChangeListener implements ConfigBootstrap.CommitListener {

    private static final Object SUBSCRIPTION_LOCK = new Object();

    private static ClientConfigChangeListener subscribedListener;

    private final Mailbox clientMailbox;
    private final Mailbox serverMailbox;
    private ValidatedSnapshot lastRequestedSnapshot;

    public ClientConfigChangeListener() {
        this.clientMailbox = new Mailbox(
                "client",
                new ConfigSnapshotDispatch.Dispatcher() {
                    @Override
                    public boolean dispatch(Runnable task) {
                        return ClientMainThreadDispatcher.tryRun(task);
                    }
                },
                new ConfigSnapshotDispatch.CommittedPublication() {
                    @Override
                    public void publish(CommittedSnapshot committed) {
                        publishClientAndRequest(committed);
                    }
                });
        this.serverMailbox = new Mailbox(
                "server",
                new ConfigSnapshotDispatch.Dispatcher() {
                    @Override
                    public boolean dispatch(Runnable task) {
                        return ServerMainThreadDispatcher.tryRun(task);
                    }
                },
                new ConfigSnapshotDispatch.CommittedPublication() {
                    @Override
                    public void publish(CommittedSnapshot committed) {
                        if (MyMod.serverConfigHotApplyService != null) {
                            MyMod.serverConfigHotApplyService.apply(committed);
                        } else {
                            ConfigValueBridge.applyGeneralFromSnapshot(committed.snapshot);
                            TargetRulesNetwork.publishServerPolicy(committed);
                            if (MyMod.autoToolSwapServerBatchService != null) {
                                MyMod.autoToolSwapServerBatchService.publishPolicy(committed);
                            }
                        }
                        MyMod.LOG.debug("Applied general config on server main thread after config change notification");
                    }
                });
    }

    /** 替换时关闭旧 mailbox，使用已提交 current 补种，不额外生成提交令牌。 */
    public void register() {
        CommittedSnapshot seed;
        boolean replacing;
        synchronized (SUBSCRIPTION_LOCK) {
            if (subscribedListener == this) return;
            replacing = subscribedListener != null;
            if (subscribedListener != null) {
                subscribedListener.closeMailboxes();
                ConfigBootstrap.unsubscribe(subscribedListener);
            }
            subscribedListener = this;
            seed = ConfigBootstrap.subscribe(this);
        }
        if (replacing) dispatchCommitted(seed);
    }

    /** 生命周期退订；已排队的旧任务由 mailbox.close 丢弃。 */
    public void unregister() {
        synchronized (SUBSCRIPTION_LOCK) {
            closeMailboxes();
            ConfigBootstrap.unsubscribe(this);
            if (subscribedListener == this) subscribedListener = null;
        }
    }

    @Override
    public void onCommitted(CommittedSnapshot committed) {
        synchronized (SUBSCRIPTION_LOCK) {
            if (subscribedListener != this || !ConfigBootstrap.isCurrent(committed)) return;
        }
        dispatchCommitted(committed);
    }

    private void dispatchCommitted(CommittedSnapshot committed) {
        ConfigSnapshotDispatch.dispatch(
                committed,
                clientMailbox,
                isIntegratedServerRunning(),
                serverMailbox);
    }

    private void closeMailboxes() {
        clientMailbox.close();
        serverMailbox.close();
    }

    private void publishClientAndRequest(CommittedSnapshot committed) {
        ConfigValueBridge.applyClientFromSnapshot(committed.snapshot);
        ValidatedSnapshot snapshot = committed.snapshot;
        if (lastRequestedSnapshot == null || snapshot.chainRadius != lastRequestedSnapshot.chainRadius
                || snapshot.chainMaxBlocks != lastRequestedSnapshot.chainMaxBlocks
                || snapshot.tunnelDirectionSource != lastRequestedSnapshot.tunnelDirectionSource
                || !snapshot.miningToolPolicy.equals(lastRequestedSnapshot.miningToolPolicy)) {
            syncClientRequestedChainConfig(snapshot.chainRadius, snapshot.chainMaxBlocks,
                    snapshot.tunnelDirectionSource, snapshot.miningToolPolicy, committed.epoch);
        }
        lastRequestedSnapshot = snapshot;
        syncClientTargetRules(committed, false);
    }

    /**
     * 将客户端请求的连锁配置同步到本地状态与服务端。
     *
     * @param requestedRadius    已校验半径
     * @param requestedMaxBlocks 已校验上限
     */
    public static void syncClientRequestedChainConfig(int requestedRadius, int requestedMaxBlocks) {
        syncClientRequestedChainConfig(requestedRadius, requestedMaxBlocks,
                TunnelDirectionSource.legacyDefault());
    }

    /** 将客户端 requested 三字段发送给服务端终裁。 */
    public static void syncClientRequestedChainConfig(int requestedRadius, int requestedMaxBlocks,
            TunnelDirectionSource source) {
        syncClientRequestedChainConfig(requestedRadius, requestedMaxBlocks, source, MiningToolPolicy.heldOnly());
    }

    public static void syncClientRequestedChainConfig(int requestedRadius, int requestedMaxBlocks,
            TunnelDirectionSource source, MiningToolPolicy miningToolPolicy) {
        syncClientRequestedChainConfig(requestedRadius, requestedMaxBlocks, source, miningToolPolicy, 0L);
    }

    public static void syncClientRequestedChainConfig(int requestedRadius, int requestedMaxBlocks,
            TunnelDirectionSource source, MiningToolPolicy miningToolPolicy, long revision) {
        if (MyMod.chainStateService == null) {
            return;
        }

        MyMod.chainStateService.setClientRequestedChainConfig(requestedRadius, requestedMaxBlocks);
        if (MyMod.networkMain == null) {
            return;
        }
        ClientConnectionLifecycle.Token token = ClientConnectionLifecycle.capture();
        if (!token.isConnectionActive() || !MyMod.proxy.isBusinessNetworkReady()) {
            return;
        }
        MiningToolPolicy previousPolicy = MyMod.chainStateService.getClientState().getAcceptedMiningToolPolicy();
        MyMod.chainStateService.getClientState().registerMiningToolPolicyRequest(revision);
        if (!previousPolicy.equals(MyMod.chainStateService.getClientState().getAcceptedMiningToolPolicy())
                && ClientProxy.chainPreviewController != null) {
            ClientProxy.chainPreviewController.stopPreviewForLifecycle();
        }

        MyMod.networkMain.network.sendToServer(new PacketChainConfigRequest(
                requestedRadius, requestedMaxBlocks, source, miningToolPolicy, revision));
    }

    /**
     * 从当前已验证快照同步请求值（登录等路径）。
     */
    public static void syncClientRequestedChainConfig() {
        CommittedSnapshot committed = ConfigBootstrap.currentCommittedSnapshot();
        ValidatedSnapshot snapshot = committed.snapshot;
        syncClientRequestedChainConfig(snapshot.chainRadius, snapshot.chainMaxBlocks,
                snapshot.tunnelDirectionSource, snapshot.miningToolPolicy, committed.epoch);
    }

    /** 来源正文未变化则不发送，连接初次同步由生命周期强制种入。 */
    public static void syncClientTargetRules(CommittedSnapshot committed, boolean force) {
        if (committed == null || MyMod.networkMain == null || !MyMod.proxy.isBusinessNetworkReady()
                || MyMod.chainStateService == null) {
            return;
        }
        ClientConnectionLifecycle.Token token = ClientConnectionLifecycle.capture();
        if (token.isConnectionActive() && MyMod.chainStateService.getClientState().registerTargetRulesRequest(
                token.connectionGeneration(), committed, force)) {
            TargetRulesNetwork.sendPlayerRules(committed);
        }
    }

    private static boolean isIntegratedServerRunning() {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || !mc.isSingleplayer()) {
                return false;
            }
            MinecraftServer server = FMLCommonHandler.instance().getMinecraftServerInstance();
            return server != null;
        } catch (RuntimeException e) {
            return false;
        } catch (LinkageError e) {
            return false;
        }
    }

}
