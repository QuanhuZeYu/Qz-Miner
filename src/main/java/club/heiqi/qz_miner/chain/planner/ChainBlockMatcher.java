package club.heiqi.qz_miner.chain.planner;

import net.minecraft.entity.player.EntityPlayer;

/**
 * 方块可挖掘匹配器。
 */
public interface ChainBlockMatcher {

    boolean matches(EntityPlayer player, ChainTarget target);

    /** 生产规划装配时绑定任务读取源；纯值 matcher 保持原实现。 */
    default ChainBlockMatcher withRuleReads(RuleReadContext reads) { return this; }
}
