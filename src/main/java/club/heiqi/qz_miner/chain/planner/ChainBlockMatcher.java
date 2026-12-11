package club.heiqi.qz_miner.chain.planner;

import net.minecraft.entity.player.EntityPlayer;

/**
 * 方块可挖掘匹配器。
 */
public interface ChainBlockMatcher {

    boolean matches(EntityPlayer player, ChainTarget target);

    /** 硬目标域与能力门；未知实现沿用原判定，联动不能绕过它。 */
    default boolean matchesDomain(EntityPlayer player, ChainTarget target) {
        return matches(player, target);
    }

    /** 硬门之后的模式相似性；只有这一层可被联动扩展。 */
    default boolean matchesSimilarity(EntityPlayer player, ChainTarget target) {
        return true;
    }

    /** 生产规划装配时绑定任务读取源；纯值 matcher 保持原实现。 */
    default ChainBlockMatcher withRuleReads(RuleReadContext reads) { return this; }
}
