package club.heiqi.qz_miner.chain.executor;

import java.lang.reflect.Method;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.chain.mode.ChainMode;
import club.heiqi.qz_miner.chain.mode.ChainModeBootstrap;
import club.heiqi.qz_miner.chain.mode.ChainModeDefinition;
import club.heiqi.qz_miner.chain.mode.ChainModeRegistry;
import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import club.heiqi.qz_miner.chain.mode.ChainSubModeBootstrap;
import club.heiqi.qz_miner.chain.planner.ChainTarget;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;

/** 液体右键执行器的模式归属、当前手持与精确目标判定。 */
public class LiquidSourceInteractActionExecutorStructureTest {

    /** 当前手持门：空引用与零数量一律不可用（反射调真实判定，而不是匹配表达式文本）。 */
    @Test
    public void currentHandGateRejectsNullAndEmptyStack() throws Exception {
        Method gate = LiquidSourceInteractActionExecutor.class
                .getDeclaredMethod("hasUsableCurrentStack", ItemStack.class);
        gate.setAccessible(true);
        ItemStack zeroStack = new ItemStack(Blocks.stone);
        zeroStack.stackSize = 0;

        Assert.assertFalse("空引用手持不可用", usable(gate, null));
        Assert.assertFalse("零数量手持不可用（上一目标已耗尽）", usable(gate, zeroStack));
        Assert.assertTrue("非空手持可用", usable(gate, new ItemStack(Blocks.stone)));
    }

    /** 精确命中判定必须同时要求 BLOCK 类型与三坐标全等（反射调真实判定）。 */
    @Test
    public void exactTargetHitRequiresBlockTypeAndMatchingCoordinates() throws Exception {
        Method exact = LiquidSourceInteractActionExecutor.class.getDeclaredMethod(
                "isExactTargetHit", MovingObjectPosition.class, ChainTarget.class);
        exact.setAccessible(true);
        ChainTarget target = new ChainTarget(4, 5, 6);

        Assert.assertFalse("没有命中不可算精确命中", exactHit(exact, null, target));
        Assert.assertFalse("坐标不符不可算精确命中", exactHit(exact, blockHit(4, 5, 7), target));
        Assert.assertFalse("非 BLOCK 命中类型不可算精确命中", exactHit(exact, missHit(4, 5, 6), target));
        Assert.assertTrue("BLOCK 且三坐标全等才算精确命中", exactHit(exact, blockHit(4, 5, 6), target));
    }

    /** 液体执行器支持 INTERACT，拒绝 CHAIN。 */
    @Test
    public void executorIsBoundToInteractMode() {
        LiquidSourceInteractActionExecutor executor = new LiquidSourceInteractActionExecutor();
        Assert.assertTrue(executor.supports(ChainMode.INTERACT));
        Assert.assertFalse(executor.supports(ChainMode.CHAIN));

    }

    /** 液体执行器只覆盖液体源子模式，不替换其它三种范围交互执行器。 */
    @Test
    public void executorIsRegisteredOnlyForLiquidSourceSubMode() {
        ChainModeBootstrap.bootstrap();
        ChainSubModeBootstrap.bootstrap();
        ChainModeDefinition definition = ChainModeRegistry.getDefinition(ChainMode.INTERACT);

        Assert.assertTrue(definition.resolveActionExecutor(ChainSubMode.INTERACT_LIQUID_SOURCE)
                instanceof LiquidSourceInteractActionExecutor);
        Assert.assertFalse(definition.getActionExecutor() instanceof LiquidSourceInteractActionExecutor);
        Assert.assertFalse(definition.resolveActionExecutor(ChainSubMode.INTERACT_BASE)
                instanceof LiquidSourceInteractActionExecutor);
        Assert.assertFalse(definition.resolveActionExecutor(ChainSubMode.INTERACT_CROP)
                instanceof LiquidSourceInteractActionExecutor);
        Assert.assertFalse(definition.resolveActionExecutor(
                ChainSubMode.INTERACT_FERTILIZE_IMMATURE_CROP)
                instanceof LiquidSourceInteractActionExecutor);
    }

    private static boolean usable(Method gate, ItemStack stack) throws Exception {
        return Boolean.TRUE.equals(gate.invoke(null, new Object[] {stack}));
    }

    private static boolean exactHit(Method exact, MovingObjectPosition hit, ChainTarget target)
            throws Exception {
        return Boolean.TRUE.equals(exact.invoke(null, new Object[] {hit, target}));
    }

    private static MovingObjectPosition blockHit(int x, int y, int z) {
        return new MovingObjectPosition(x, y, z, 1, Vec3.createVectorHelper(0.0D, 0.0D, 0.0D));
    }

    private static MovingObjectPosition missHit(int x, int y, int z) {
        MovingObjectPosition hit = blockHit(x, y, z);
        hit.typeOfHit = MovingObjectPosition.MovingObjectType.MISS;
        return hit;
    }
}
