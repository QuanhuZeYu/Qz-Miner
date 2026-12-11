package club.heiqi.qz_miner.chain.client;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.ClientProxy;
import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.chain.client.projection.ClientPhaseProjection;
import club.heiqi.qz_miner.chain.mode.ChainMode;
import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import club.heiqi.qz_miner.chain.planner.BlockSeedSnapshot;
import club.heiqi.qz_miner.chain.planner.ChainTarget;
import club.heiqi.qz_miner.chain.state.ChainClientState;
import club.heiqi.qz_miner.chain.state.ChainStateService;
import club.heiqi.qz_miner.chain.statemachine.ChainPhase;
import club.heiqi.qz_miner.compat.adapter.TileIdentityToken;
import club.heiqi.qz_miner.objectrule.TargetPolicy;

/**
 * 装配真实 controller、阶段投影与状态服务，验证 seed 租约及预览锁定行为。
 */
public class ChainPreviewControllerTest {

    private boolean contextInstalled;
    private ChainStateService savedChainStateService;
    private ClientPhaseProjection savedPhaseProjection;

    @After
    public void restoreRuntimeContext() {
        if (contextInstalled) {
            MyMod.chainStateService = savedChainStateService;
            ClientProxy.clientPhaseProjection = savedPhaseProjection;
        }
    }

    @Test
    public void localLeaseAndPhaseLockAreMergedAndOnlyFullResetClearsLease() throws Exception {
        ChainPreviewController controller = new ChainPreviewController();
        PreviewOriginLease lease = previewOriginLease(controller);
        ClientPhaseProjection projection = new ClientPhaseProjection();
        installRuntimeContext(projection);
        int generation = controller.getPreviewState().begin(new ChainTarget(5, 64, -3));
        setField(controller, "currentTarget", new ChainTarget(5, 64, -3));

        lease.acquire(ChainPhase.IDLE, generation);
        Assert.assertTrue("本地破坏租约必须单独锁定预览（此刻服务端阶段投影仍是 IDLE）",
                shouldLockCurrentPreview(controller));

        lease.reset();
        projection.update(ChainPhase.PLANNING, generation, 0L);
        Assert.assertTrue("active phase 必须锁定预览", shouldLockCurrentPreview(controller));

        projection.clear();
        Assert.assertFalse("既无本地租约又无 active phase 时不得锁定", shouldLockCurrentPreview(controller));

        lease.acquire(ChainPhase.RUNNING, generation);
        BlockSeedSnapshot seed = new BlockSeedSnapshot(
                new ChainTarget(5, 64, -3), null, 0, TileIdentityToken.unresolved());
        setField(controller, "previewSeedSnapshot", seed);
        resetPreview(controller, false);
        Assert.assertTrue("刷新（replaceSeedLease=false）不得释放 seed 租约", lease.isActive());
        Assert.assertSame("刷新不得丢弃 frozen seed", seed, fieldValue(controller, "previewSeedSnapshot"));

        resetPreview(controller, true);
        Assert.assertFalse("完整重置必须释放 seed 租约", lease.isActive());
        Assert.assertNull("完整重置必须丢弃 frozen seed", fieldValue(controller, "previewSeedSnapshot"));
    }

    @Test
    public void lifecycleStopClearsLeaseAndFrozenSeed() throws Exception {
        ChainPreviewController controller = new ChainPreviewController();
        PreviewOriginLease lease = previewOriginLease(controller);
        int generation = controller.getPreviewState().begin(new ChainTarget(0, 0, 0));
        lease.acquire(ChainPhase.RUNNING, generation);
        setField(controller, "previewSeedSnapshot",
                new BlockSeedSnapshot(new ChainTarget(0, 0, 0), null, 0, TileIdentityToken.unresolved()));

        controller.stopPreviewForLifecycle();

        Assert.assertFalse("生命周期停止必须释放 seed 租约", lease.isActive());
        Assert.assertNull("生命周期停止必须丢弃 frozen seed", fieldValue(controller, "previewSeedSnapshot"));
        Assert.assertFalse("生命周期停止后预览必须失活", controller.getPreviewState().isActive());
    }

    @Test
    public void worldFaceModeAndSubModeBelongToGenerationIdentity() {
        Object worldA = new Object();
        Object worldB = new Object();
        ChainTarget origin = new ChainTarget(1, 2, 3);
        ChainPreviewVisualSettings settings = ChainPreviewVisualSettings.current();
        PreviewInputSnapshot base = inputSnapshot(
            worldA, origin, 2, ChainMode.CHAIN, ChainSubMode.CHAIN_BASE, settings);

        Assert.assertFalse("同 world/face/mode/subMode 的等价快照不得重建",
            ChainPreviewController.shouldRestartPreview(base, inputSnapshot(
                worldA, new ChainTarget(1, 2, 3), 2, ChainMode.CHAIN, ChainSubMode.CHAIN_BASE, settings)));
        Assert.assertTrue("face 变化必须重建", ChainPreviewController.shouldRestartPreview(
            base, inputSnapshot(worldA, new ChainTarget(1, 2, 3), 3, ChainMode.CHAIN,
                ChainSubMode.CHAIN_BASE, settings)));
        Assert.assertTrue("world 变化必须重建", ChainPreviewController.shouldRestartPreview(
            base, inputSnapshot(worldB, new ChainTarget(1, 2, 3), 2, ChainMode.CHAIN,
                ChainSubMode.CHAIN_BASE, settings)));
        Assert.assertTrue("mode 变化必须重建", ChainPreviewController.shouldRestartPreview(
            base, inputSnapshot(worldA, new ChainTarget(1, 2, 3), 2, ChainMode.AREA,
                ChainSubMode.AREA_SAME_BLOCK, settings)));
        Assert.assertTrue("subMode 变化必须重建", ChainPreviewController.shouldRestartPreview(
            base, inputSnapshot(worldA, new ChainTarget(1, 2, 3), 2, ChainMode.CHAIN,
                ChainSubMode.CHAIN_ORE, settings)));
    }

    private static PreviewInputSnapshot inputSnapshot(
            Object world, ChainTarget target, int face, ChainMode mode, ChainSubMode subMode,
            ChainPreviewVisualSettings settings) {
        return new PreviewInputSnapshot(world, target, face, mode, subMode, 8, 4096, settings, 0L, TargetPolicy.EMPTY);
    }

    @Test
    public void gtTraverserOwnsOriginAndFrozenIdentityIgnoresLiveMode() throws Exception {
        Assert.assertFalse(ChainPreviewController.shouldProjectOriginBeforeTraversal(
                ChainSubMode.SPECIAL_GT_CABLE_REPLACE));
        Assert.assertTrue(ChainPreviewController.shouldProjectOriginBeforeTraversal(ChainSubMode.CHAIN_BASE));

        // 冻结身份判定：live 选择模式/子模式与冻结值故意不同，只有读冻结身份才能得到 true
        ChainPreviewController controller = new ChainPreviewController();
        ChainStateService service = installRuntimeContext(new ClientPhaseProjection());
        ChainClientState live = service.getClientState();
        live.setChainKeyPressed(true);
        live.setSelectedMode(ChainMode.AREA);
        live.setSelectedSubMode(ChainSubMode.AREA_CUBOID_CLEAR);
        ChainTarget target = new ChainTarget(5, 64, -3);
        int generation = controller.getPreviewState().begin(target);
        setField(controller, "currentTarget", target);
        setField(controller, "previewConcreteFace", Integer.valueOf(2));
        setField(controller, "previewMode", ChainMode.CHAIN);
        setField(controller, "previewSubMode", ChainSubMode.CHAIN_BASE);

        Assert.assertTrue("冻结身份全等必须有效（live 已切到 AREA 也不得影响）",
                isPreviewStillValid(controller, generation, target, 2, ChainMode.CHAIN, ChainSubMode.CHAIN_BASE));
        Assert.assertFalse("generation 变化必须失效", isPreviewStillValid(
                controller, generation + 1, target, 2, ChainMode.CHAIN, ChainSubMode.CHAIN_BASE));
        Assert.assertFalse("face 变化必须失效", isPreviewStillValid(
                controller, generation, target, 3, ChainMode.CHAIN, ChainSubMode.CHAIN_BASE));
        Assert.assertFalse("mode 变化必须失效", isPreviewStillValid(
                controller, generation, target, 2, ChainMode.AREA, ChainSubMode.CHAIN_BASE));
        Assert.assertFalse("subMode 变化必须失效", isPreviewStillValid(
                controller, generation, target, 2, ChainMode.CHAIN, ChainSubMode.CHAIN_ORE));
        Assert.assertFalse("目标变化必须失效", isPreviewStillValid(
                controller, generation, new ChainTarget(9, 9, 9), 2, ChainMode.CHAIN, ChainSubMode.CHAIN_BASE));
        live.setChainKeyPressed(false);
        Assert.assertFalse("按键释放必须失效", isPreviewStillValid(
                controller, generation, target, 2, ChainMode.CHAIN, ChainSubMode.CHAIN_BASE));
    }

    @Test
    public void previewLimitClampAndHardCapAttributionFollowFrozenRules() {
        Assert.assertEquals(4096, ChainPreviewController.clampPreviewMaxTargets(8192, 8192, 4096));
        Assert.assertEquals(1024, ChainPreviewController.clampPreviewMaxTargets(8192, 1024, 4096));
        Assert.assertEquals(512, ChainPreviewController.clampPreviewMaxTargets(512, 8192, 4096));
        Assert.assertEquals(1, ChainPreviewController.clampPreviewMaxTargets(0, 0, 0));
        Assert.assertTrue(ChainPreviewController.isPreviewLimitClampedByHardCap(8192, 8192, 4096));
        Assert.assertFalse(ChainPreviewController.isPreviewLimitClampedByHardCap(8192, 1024, 4096));
        Assert.assertFalse("恰好等于硬顶不算被硬顶收窄",
            ChainPreviewController.isPreviewLimitClampedByHardCap(8192, 4096, 4096));
    }

    @Test
    public void rejectedRemoteProviderCancelsPreviewWithReason() {
        ChainPreviewController controller = new ChainPreviewController();
        ChainPreviewState state = controller.getPreviewState();
        int generation = state.begin(new ChainTarget(1, 2, 3));

        controller.startRemotePreview(
            ChainMode.CHAIN, ChainSubMode.CHAIN_BASE, new ChainTarget(1, 2, 3), 8, 4096, generation);

        Assert.assertFalse("远端请求失败必须清 previewActive", state.isActive());
        Assert.assertEquals(
            ChainPreviewState.CancelReason.REMOTE_UNAVAILABLE, state.getCancelReason());
    }

    @Test
    public void cancelRemotePreviewIsGenerationScopedAndTimeoutCheckIsIdempotent() {
        ChainPreviewController controller = new ChainPreviewController();
        ChainPreviewState state = controller.getPreviewState();
        int generation = state.begin(new ChainTarget(0, 0, 0));

        Assert.assertTrue(controller.cancelRemotePreview(
            generation, ChainPreviewState.CancelReason.REMOTE_TIMEOUT));
        Assert.assertFalse(state.isActive());
        Assert.assertEquals(ChainPreviewState.CancelReason.REMOTE_TIMEOUT, state.getCancelReason());
        Assert.assertFalse("已取消的代不得重复取消", controller.cancelRemotePreview(
            generation, ChainPreviewState.CancelReason.REMOTE_UNAVAILABLE));
        Assert.assertEquals(ChainPreviewState.CancelReason.REMOTE_TIMEOUT, state.getCancelReason());
        Assert.assertFalse("无在途远端请求时超时检查不得误报",
            controller.checkRemotePreviewTimeout(Long.MAX_VALUE));
    }

    // ------------------------------------------------------------------ 夹具

    /** 装出控制器运行所需的全局上下文（状态服务 + 阶段投影），返回本次安装的状态服务。 */
    private ChainStateService installRuntimeContext(ClientPhaseProjection projection) {
        savedChainStateService = MyMod.chainStateService;
        savedPhaseProjection = ClientProxy.clientPhaseProjection;
        contextInstalled = true;
        ChainStateService service = new ChainStateService();
        MyMod.chainStateService = service;
        ClientProxy.clientPhaseProjection = projection;
        return service;
    }

    private static PreviewOriginLease previewOriginLease(ChainPreviewController controller) throws Exception {
        return (PreviewOriginLease) fieldValue(controller, "previewOriginLease");
    }

    private static boolean shouldLockCurrentPreview(ChainPreviewController controller) throws Exception {
        Method method = ChainPreviewController.class.getDeclaredMethod("shouldLockCurrentPreview");
        method.setAccessible(true);
        return ((Boolean) method.invoke(controller)).booleanValue();
    }

    private static void resetPreview(ChainPreviewController controller, boolean clearSeedLease) throws Exception {
        Method method = ChainPreviewController.class.getDeclaredMethod("resetPreview", boolean.class);
        method.setAccessible(true);
        method.invoke(controller, Boolean.valueOf(clearSeedLease));
    }

    private static boolean isPreviewStillValid(ChainPreviewController controller, int generation,
            ChainTarget target, int concreteFace, ChainMode mode, ChainSubMode subMode) throws Exception {
        Method method = ChainPreviewController.class.getDeclaredMethod("isPreviewStillValid",
                int.class, ChainTarget.class, int.class, ChainMode.class, ChainSubMode.class);
        method.setAccessible(true);
        return ((Boolean) method.invoke(controller, Integer.valueOf(generation), target,
                Integer.valueOf(concreteFace), mode, subMode)).booleanValue();
    }

    private static Object fieldValue(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
