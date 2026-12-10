package club.heiqi.qz_miner.chain.executor;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.chain.mode.ChainMode;

/** 通用右键执行器的模式支持与空输入拒绝行为。 */
public class BlockInteractActionExecutorStructureTest {

    /** 空会话/空目标必须 fail-closed，且只声明服务 INTERACT 模式（这两条纯 JVM 可达）。 */
    @Test
    public void executorClaimsInteractModeOnlyAndRejectsEmptyInput() {
        BlockInteractActionExecutor executor = new BlockInteractActionExecutor();

        Assert.assertTrue(executor.supports(ChainMode.INTERACT));
        Assert.assertFalse(executor.supports(ChainMode.CHAIN));
        Assert.assertFalse("空玩家必须直接拒绝", executor.canExecute(null, null, null));
        Assert.assertFalse("空玩家必须直接拒绝", executor.execute(null, null, null));
    }
}
