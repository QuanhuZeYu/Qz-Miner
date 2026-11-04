package club.heiqi.qz_miner.chain.planner;

import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayer;

/**
 * 与冻结 seed 同种的 live source 匹配器。
 *
 * <p>实例保存流体纯值身份与 seed 可用性，匹配时读取当前 source 状态。</p>
 */
public final class LiquidSourceBlockMatcher implements ChainBlockMatcher {

    private final String seedFluidIdentity;
    private final boolean seedSource;

    /**
     * 从冻结 seed 创建匹配器。
     *
     * @param seedBlock 冻结 seed 方块
     * @param seedMetadata 冻结完整 metadata
     */
    public LiquidSourceBlockMatcher(Block seedBlock, int seedMetadata) {
        this.seedFluidIdentity = ChainLiquidRules.fluidIdentity(seedBlock);
        this.seedSource = ChainLiquidRules.isSeedSource(seedBlock, seedMetadata, seedFluidIdentity);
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
        if (!seedSource || player == null || target == null || player.worldObj == null) {
            return false;
        }

        try {
            RuleReadContext.BlockRead read = reads.read(target);
            return read.matchesLiquidSource(seedFluidIdentity);
        } catch (RuntimeException | LinkageError failure) {
            return false;
        }
    }
}
