package club.heiqi.qz_miner.chain.planner;

import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;

/**
 * 作物交互匹配器。
 */
public class CropBlockMatcher implements ChainBlockMatcher {

    private final RuleReadContext reads;

    public CropBlockMatcher() {
        this(null);
    }

    private CropBlockMatcher(RuleReadContext reads) {
        this.reads = reads;
    }

    @Override
    public ChainBlockMatcher withRuleReads(final RuleReadContext reads) {
        return new CropBlockMatcher(reads);
    }

    @Override
    public boolean matches(EntityPlayer player, ChainTarget target) {
        return matchesDomain(player, target) && matchesSimilarity(player, target);
    }

    @Override
    public boolean matchesDomain(EntityPlayer player, ChainTarget target) {
        if (player == null || player.worldObj == null || target == null) {
            return false;
        }

        RuleReadContext.BlockRead read = source(player).read(target);
        Block block = read.block();
        if (block == null || block == Blocks.air || block.getMaterial().isLiquid()) {
            return false;
        }

        return true;
    }

    @Override
    public boolean matchesSimilarity(EntityPlayer player, ChainTarget target) {
        return player != null && target != null && source(player).read(target).isCrop();
    }

    private RuleReadContext source(EntityPlayer player) {
        return reads == null ? RuleReadContext.live(player.worldObj) : reads;
    }
}
