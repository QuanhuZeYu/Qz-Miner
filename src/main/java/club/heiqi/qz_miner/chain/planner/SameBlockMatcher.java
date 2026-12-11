package club.heiqi.qz_miner.chain.planner;

import club.heiqi.qz_miner.compat.adapter.CompatAdapters;
import club.heiqi.qz_miner.compat.adapter.TileIdentityToken;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;

/**
 * 仅匹配与起点完全相同的方块。
 */
public class SameBlockMatcher implements ChainBlockMatcher {

    private final Block sampleBlock;
    private final int sampleMeta;
    private final TileIdentityToken sampleTileIdentity;
    private final RuleReadContext reads;

    /**
     * 创建同类方块匹配器。
     *
     * @param sampleBlock 起点方块
     * @param sampleMeta 起点元数据
     * @param sampleTileEntity 起点 TileEntity
     */
    public SameBlockMatcher(Block sampleBlock, int sampleMeta, TileEntity sampleTileEntity) {
        this(sampleBlock, sampleMeta, CompatAdapters.captureTileIdentity(sampleTileEntity));
    }

    /** 创建使用主线程冻结纯值身份的同类方块匹配器。 */
    public SameBlockMatcher(Block sampleBlock, int sampleMeta, TileIdentityToken sampleTileIdentity) {
        this(sampleBlock, sampleMeta, sampleTileIdentity, null);
    }

    private SameBlockMatcher(Block sampleBlock, int sampleMeta, TileIdentityToken sampleTileIdentity,
            RuleReadContext reads) {
        this.sampleBlock = sampleBlock;
        this.sampleMeta = sampleMeta;
        this.sampleTileIdentity = sampleTileIdentity == null ? TileIdentityToken.unresolved() : sampleTileIdentity;
        this.reads = reads;
    }

    @Override
    public ChainBlockMatcher withRuleReads(final RuleReadContext reads) {
        return new SameBlockMatcher(sampleBlock, sampleMeta, sampleTileIdentity, reads);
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
        return read.isAvailable() && read.block() != Blocks.air;
    }

    @Override
    public boolean matchesSimilarity(EntityPlayer player, ChainTarget target) {
        return player != null && target != null && ChainBlockIdentity.matchesRead(
                source(player).read(target), sampleBlock, sampleMeta, sampleTileIdentity, target);
    }

    private RuleReadContext source(EntityPlayer player) {
        return reads == null ? RuleReadContext.live(player.worldObj) : reads;
    }
}
