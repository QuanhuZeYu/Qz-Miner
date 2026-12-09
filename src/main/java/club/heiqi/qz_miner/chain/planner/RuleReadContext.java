package club.heiqi.qz_miner.chain.planner;

import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import club.heiqi.qz_miner.compat.adapter.CompatAdapters;
import club.heiqi.qz_miner.compat.adapter.CropGrowthState;
import club.heiqi.qz_miner.compat.adapter.TileIdentityToken;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

/** 规则共同读取边界；主线程使用 live，规划 worker 只使用任务拥有的已加载视图。
 * 世界与线程责任见 specs/mining-lifecycle.md。 */
public interface RuleReadContext extends AutoCloseable {
    BlockRead read(ChainTarget target);

    /** 此读取视图覆盖的 Y 闭区间；未声明时不额外裁剪。 */
    default int getMinY() {
        return Integer.MIN_VALUE;
    }

    default int getMaxY() {
        return Integer.MAX_VALUE;
    }

    /** 当前已加载的 16³ 区段是否精确为空；未知或不可用时保守返回 false。 */
    default boolean isSectionEmpty(int x, int y, int z) {
        return false;
    }

    default boolean isReady(ChainTarget target) { return true; }
    default void prepare(BooleanSupplier hasBudget) {}
    default long preparationRevision() { return 0L; }
    @Override default void close() {}

    static RuleReadContext live(World world) {
        return target -> world == null || target == null ? BlockRead.UNAVAILABLE
                : new BlockRead(world, target, world.getBlock(target.getX(), target.getY(), target.getZ()),
                        world.getBlockMetadata(target.getX(), target.getY(), target.getZ()), null, false);
    }

    /** 一次候选读取得到同一来源的 block/meta；规划结果不持有 World 或 live TileEntity。 */
    final class BlockRead {
        static final BlockRead UNAVAILABLE = new BlockRead(null, null, null, -1, null, true);
        private final World world;
        private final ChainTarget target;
        private final Block block;
        private final int metadata;
        private final TileEntity existingTile;
        private final boolean tileAlreadyRead;
        private TileIdentityToken identity;
        private boolean ore;
        private boolean crop;
        private boolean log;
        private boolean immature;
        private boolean liquidSource;
        private int cableId = -1;
        private List<ForgeDirection> connectedSides = Collections.emptyList();
        private List<ForgeDirection> reconnectSides = Collections.emptyList();

        private BlockRead(World world, ChainTarget target, Block block, int metadata,
                TileEntity existingTile, boolean tileAlreadyRead) {
            this.world = world;
            this.target = target;
            this.block = block;
            this.metadata = metadata;
            this.existingTile = existingTile;
            this.tileAlreadyRead = tileAlreadyRead;
        }

        static BlockRead loaded(Block block, int metadata, BlockRead facts) {
            if (facts != null) return facts.block == block && facts.metadata == metadata ? facts : UNAVAILABLE;
            BlockRead read = new BlockRead(null, null, block, metadata, null, true);
            read.identity = TileIdentityToken.absent();
            read.ore = ChainOreRules.isOreBlock(block, null);
            read.crop = ChainCropRules.isCropBlock(block, null);
            return read;
        }

        /** 仅在主线程按当前模式捕获需要 World/TE 的事实，不通过 Chunk 的懒建 TE 入口。 */
        static BlockRead capture(World world, ChainTarget target, Block block, int metadata,
                TileEntity existingTile, ChainSubMode mode) {
            BlockRead live = new BlockRead(world, target, block, metadata, existingTile, true);
            BlockRead frozen = new BlockRead(null, null, block, metadata, null, true);
            frozen.identity = live.tileIdentity();
            if (mode != null && mode.requiresOreMatch()) frozen.ore = live.isOre();
            if (mode == ChainSubMode.INTERACT_CROP || mode == ChainSubMode.INTERACT_FERTILIZE_IMMATURE_CROP) frozen.crop = live.isCrop();
            if (mode != null && mode.requiresLogMatch()) frozen.log = live.isLog();
            if (mode == ChainSubMode.INTERACT_FERTILIZE_IMMATURE_CROP) frozen.immature = live.isReliablyImmature();
            if (mode == ChainSubMode.INTERACT_LIQUID_SOURCE) frozen.liquidSource = live.isLiquidSource();
            if (mode == ChainSubMode.SPECIAL_GT_CABLE_REPLACE) {
                frozen.cableId = live.cableId();
                frozen.connectedSides = Collections.unmodifiableList(new java.util.ArrayList<ForgeDirection>(live.connectedSides()));
                frozen.reconnectSides = Collections.unmodifiableList(new java.util.ArrayList<ForgeDirection>(live.reconnectSides()));
            }
            return frozen;
        }

        public boolean isAvailable() { return block != null; }
        public Block block() { return block; }
        public int metadata() { return metadata; }
        public boolean isOriginalAir() { return isAvailable() && block == Blocks.air; }

        private TileEntity tile() {
            return tileAlreadyRead ? existingTile : world.getTileEntity(target.getX(), target.getY(), target.getZ());
        }

        public TileIdentityToken tileIdentity() {
            if (world == null) return identity == null ? TileIdentityToken.unresolved() : identity;
            try { return CompatAdapters.captureTileIdentity(tile()); }
            catch (RuntimeException | LinkageError failure) { return TileIdentityToken.unresolved(); }
        }

        public boolean isOre() { return world == null ? ore : ChainOreRules.isOreBlock(block, tile()); }
        public boolean isCrop() { return world == null ? crop : ChainCropRules.isCropBlock(block, tile()); }
        public boolean isLog() {
            return world == null ? log : ChainLogRules.isLogBlock(world, target.getX(), target.getY(), target.getZ(), block, metadata);
        }
        public boolean isReliablyImmature() {
            return world == null ? immature : ChainCropRules.growthState(world, target.getX(), target.getY(), target.getZ(),
                    block, metadata, tile()) == CropGrowthState.IMMATURE;
        }
        public boolean matchesLiquidSource(String seedIdentity) {
            return seedIdentity != null && seedIdentity.equals(ChainLiquidRules.fluidIdentity(block)) && isLiquidSource();
        }
        public boolean isLiquidSource() {
            return world == null ? liquidSource : ChainLiquidRules.matchesSource(ChainLiquidRules.fluidIdentity(block), world, target.getX(), target.getY(), target.getZ(),
                    block, metadata);
        }
        public int cableId() {
            if (world == null) return cableId;
            TileEntity tile = tile();
            return CompatAdapters.cable().isCable(tile) ? CompatAdapters.cable().getCableMetaTileId(tile) : -1;
        }
        public List<ForgeDirection> reconnectSides() {
            return world == null ? reconnectSides : CompatAdapters.cable().captureConnectedSides(tile());
        }
        public List<ForgeDirection> connectedSides() {
            if (world == null) return connectedSides;
            TileEntity tile = tile();
            return CompatAdapters.cable().isCable(tile) ? CompatAdapters.cable().getConnectedSides(tile) : Collections.emptyList();
        }
    }
}
