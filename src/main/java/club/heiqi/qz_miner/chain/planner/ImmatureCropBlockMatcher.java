package club.heiqi.qz_miner.chain.planner;

import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;

/**
 * 每次按 live world 重新确认“可靠未成熟”的作物匹配器。
 *
 * <p>实例不保存 World 或 TileEntity；成熟与未知状态均 fail-closed。</p>
 */
public final class ImmatureCropBlockMatcher implements ChainBlockMatcher {

    private final RuleReadContext reads;

    public ImmatureCropBlockMatcher() {
        this(null);
    }

    private ImmatureCropBlockMatcher(RuleReadContext reads) {
        this.reads = reads;
    }

    @Override
    public ChainBlockMatcher withRuleReads(final RuleReadContext reads) {
        return new ImmatureCropBlockMatcher(reads);
    }

    @Override
    public boolean matches(EntityPlayer player, ChainTarget target) {
        return matchesDomain(player, target);
    }

    @Override
    public boolean matchesDomain(EntityPlayer player, ChainTarget target) {
        if (player == null || target == null || player.worldObj == null) {
            return false;
        }

        try {
            RuleReadContext source = reads == null ? RuleReadContext.live(player.worldObj) : reads;
            RuleReadContext.BlockRead read = source.read(target);
            Block block = read.block();
            if (block == null || block == Blocks.air || block.getMaterial().isLiquid()) {
                return false;
            }
            return read.isReliablyImmature();
        } catch (RuntimeException | LinkageError failure) {
            return false;
        }
    }
}
