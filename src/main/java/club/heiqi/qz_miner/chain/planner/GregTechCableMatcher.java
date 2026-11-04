package club.heiqi.qz_miner.chain.planner;

import net.minecraft.entity.player.EntityPlayer;

/**
 * GT 线缆目标匹配器。
 */
public class GregTechCableMatcher implements ChainBlockMatcher {

    private final int sampleMetaTileId;

    public GregTechCableMatcher(int sampleMetaTileId) {
        this.sampleMetaTileId = sampleMetaTileId;
    }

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

        int cableId = reads.read(target).cableId();
        return cableId >= 0 && cableId == sampleMetaTileId;
    }
}
