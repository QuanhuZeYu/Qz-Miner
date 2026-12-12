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
    private final RuleReadContext reads;

    /**
     * 从冻结 seed 创建匹配器。
     *
     * @param seedBlock 冻结 seed 方块
     * @param seedMetadata 冻结完整 metadata
     */
    public LiquidSourceBlockMatcher(Block seedBlock, int seedMetadata) {
        seedFluidIdentity = ChainLiquidRules.fluidIdentity(seedBlock);
        seedSource = ChainLiquidRules.isSeedSource(seedBlock, seedMetadata, seedFluidIdentity);
        reads = null;
    }

    private LiquidSourceBlockMatcher(String seedFluidIdentity, boolean seedSource, RuleReadContext reads) {
        this.seedFluidIdentity = seedFluidIdentity;
        this.seedSource = seedSource;
        this.reads = reads;
    }

    @Override
    public ChainBlockMatcher withRuleReads(final RuleReadContext reads) {
        return new LiquidSourceBlockMatcher(seedFluidIdentity, seedSource, reads);
    }

    @Override
    public boolean matches(EntityPlayer player, ChainTarget target) {
        return matchesDomain(player, target) && matchesSimilarity(player, target);
    }

    @Override
    public boolean matchesDomain(EntityPlayer player, ChainTarget target) {
        if (!seedSource || player == null || target == null || player.worldObj == null) {
            return false;
        }

        try {
            return source(player).read(target).isLiquidSource();
        } catch (RuntimeException | LinkageError failure) {
            return false;
        }
    }

    @Override
    public boolean matchesSimilarity(EntityPlayer player, ChainTarget target) {
        return player != null && target != null
                && source(player).read(target).matchesLiquidSource(seedFluidIdentity);
    }

    private RuleReadContext source(EntityPlayer player) {
        return reads == null ? RuleReadContext.live(player.worldObj) : reads;
    }
}
