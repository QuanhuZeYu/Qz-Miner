package club.heiqi.qz_miner.chain.planner;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;

import club.heiqi.qz_miner.chain.executor.BlockHarvestActionExecutor;
import club.heiqi.qz_miner.chain.mode.ChainMode;
import club.heiqi.qz_miner.chain.mode.ChainModeBootstrap;
import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import club.heiqi.qz_miner.chain.mode.ChainSubModeBootstrap;
import club.heiqi.qz_miner.chain.state.ChainRequest;
import club.heiqi.qz_miner.chain.state.ChainSession;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;

/** CHAIN 冻结能力断链、AREA 宽进与主线程执行权威的分工合同。 */
public class ChainHarvestRulesTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-0000000000B2");
    /** 模式/子模式定义是 runtime 装配的前置：纯 JVM 引导，不触碰 FML。 */
    @BeforeClass
    public static void bootstrapDefinitions() {
        ChainSubModeBootstrap.bootstrap();
        ChainModeBootstrap.bootstrap();
    }

    @Test
    public void planningAdmissionUsesOnlyWorldValidityAndStandingSafety() {
        Assert.assertTrue(ChainHarvestRules.acceptsPlanningAdmission(true, false));
        Assert.assertFalse(ChainHarvestRules.acceptsPlanningAdmission(false, false));
        Assert.assertFalse(ChainHarvestRules.acceptsPlanningAdmission(true, true));
    }

    @Test
    public void executionKeepsTwoPointDurabilityReserve() {
        Assert.assertFalse(ChainHarvestRules.acceptsDurabilityForPhase(0, false));
        Assert.assertFalse(ChainHarvestRules.acceptsDurabilityForPhase(1, false));
        Assert.assertTrue(ChainHarvestRules.acceptsDurabilityForPhase(2, false));
        Assert.assertTrue(ChainHarvestRules.acceptsDurabilityForPhase(Integer.MAX_VALUE, false));
    }

    @Test
    public void topLevelModeSelectsFrozenChainEvaluatorAndWideAreaEvaluator() {
        PlanningToolCapabilitySnapshot snapshot = PlanningToolCapabilitySnapshot.fromOrderedStacks(
                null, Collections.emptyList(), false);

        Assert.assertTrue(ChainPlanningRuntimeFactory.usesFrozenToolCapabilities(ChainMode.CHAIN));
        Assert.assertFalse(ChainPlanningRuntimeFactory.usesFrozenToolCapabilities(ChainMode.AREA));
        Assert.assertFalse(ChainPlanningRuntimeFactory.usesFrozenToolCapabilities(ChainMode.INTERACT));
        Assert.assertFalse(ChainPlanningRuntimeFactory.usesFrozenToolCapabilities(ChainMode.SPECIAL));
        Assert.assertNotSame(ChainHarvestRules.DEFAULT_EVALUATOR,
                ChainPlanningRuntimeFactory.selectPlanningEvaluator(ChainMode.CHAIN, snapshot));
        Assert.assertSame(ChainHarvestRules.DEFAULT_EVALUATOR,
                ChainPlanningRuntimeFactory.selectPlanningEvaluator(ChainMode.AREA, snapshot));
        Assert.assertSame(ChainHarvestRules.DEFAULT_EVALUATOR,
                ChainPlanningRuntimeFactory.selectPlanningEvaluator(ChainMode.INTERACT, snapshot));
        Assert.assertSame(ChainHarvestRules.DEFAULT_EVALUATOR,
                ChainPlanningRuntimeFactory.selectPlanningEvaluator(ChainMode.SPECIAL, snapshot));
        Assert.assertNull("CHAIN 缺少冻结快照必须 fail-closed",
                ChainPlanningRuntimeFactory.selectPlanningEvaluator(ChainMode.CHAIN, null));
    }

    /** CHAIN 装配依赖冻结快照，AREA 保留实时执行权威。 */
    @Test
    public void runtimeAssemblyRequiresFrozenCapabilitiesOnlyForChain() throws Exception {
        ChainSession chainSession = session(ChainMode.CHAIN, ChainSubMode.CHAIN_BASE);
        ChainSession areaSession = session(ChainMode.AREA, ChainSubMode.AREA_SAME_BLOCK);

        Method capture = ChainPlanningRuntimeFactory.class.getDeclaredMethod(
                "captureToolCapabilitiesForMode", EntityPlayer.class, ChainSession.class);
        capture.setAccessible(true);
        Assert.assertNotNull("CHAIN 会话必须在装配期捕获冻结能力快照",
                capture.invoke(null, null, chainSession));
        Assert.assertNull("AREA 会话不得捕获冻结能力（保持实时权威）",
                capture.invoke(null, null, areaSession));

        Method createRuntime = ChainPlanningRuntimeFactory.class.getDeclaredMethod("createRuntime",
                EntityPlayer.class, ChainSession.class, ChainSearchContext.class, ChainMode.class,
                ChainPlanningRuntimeFactory.PlanningDiagnostics.class, PlanningToolCapabilitySnapshot.class);
        createRuntime.setAccessible(true);
        Assert.assertNull("CHAIN 缺冻结快照必须 fail-closed", createRuntime.invoke(null, null, chainSession,
                searchContext(ChainSubMode.CHAIN_BASE), ChainMode.CHAIN, null, null));

        PlanningToolCapabilitySnapshot snapshot = PlanningToolCapabilitySnapshot.fromOrderedStacks(
                null, Collections.<ItemStack>emptyList(), false);
        ChainPlanningRuntime chainRuntime = (ChainPlanningRuntime) createRuntime.invoke(null, null, chainSession,
                searchContext(ChainSubMode.CHAIN_BASE), ChainMode.CHAIN, null, snapshot);
        Assert.assertNotNull("CHAIN 持有冻结快照必须装配出 runtime", chainRuntime);
        Assert.assertNotNull("CHAIN runtime 必须绑定 matcher", chainRuntime.getMatcher());
        Assert.assertNotNull("AREA 不依赖冻结快照", createRuntime.invoke(null, null, areaSession,
                searchContext(ChainSubMode.AREA_SAME_BLOCK), ChainMode.AREA, null, null));

        Assert.assertFalse("null 玩家不得放行执行",
                new BlockHarvestActionExecutor().canExecute(null, null, new ChainTarget(1, 2, 3)));

    }

    private static ChainSession session(ChainMode mode, ChainSubMode subMode) {
        return new ChainSession(new ChainRequest(PLAYER, mode, subMode, new ChainTarget(0, 0, 0)));
    }

    private static ChainSearchContext searchContext(ChainSubMode subMode) {
        return new ChainSearchContext(null, new ChainTarget(0, 0, 0), null, 0, null, subMode, 4, 8,
                new ConcurrentLinkedQueue<ChainTarget>(), new ConcurrentLinkedQueue<ChainTarget>(),
                Collections.<ChainTarget>emptySet());
    }
}
