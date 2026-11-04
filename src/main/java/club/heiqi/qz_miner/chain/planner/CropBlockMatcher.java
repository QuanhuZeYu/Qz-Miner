package club.heiqi.qz_miner.chain.planner;

import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;

/**
 * 作物交互匹配器。
 */
public class CropBlockMatcher implements ChainBlockMatcher {

    @Override
    public ChainBlockMatcher withRuleReads(final RuleReadContext reads) {
        return (player, target) -> matches(player, target, reads);
    }

    @Override
    public boolean matches(EntityPlayer player, ChainTarget target) {
        return matches(player, target, RuleReadContext.live(player == null ? null : player.worldObj));
    }

    private boolean matches(EntityPlayer player, ChainTarget target, RuleReadContext reads) {
        if (player == null || target == null) {
            return false;
        }

        RuleReadContext.BlockRead read = reads.read(target);
        Block block = read.block();
        if (block == null || block == Blocks.air || block.getMaterial().isLiquid()) {
            return false;
        }

        return read.isCrop();
    }
}
