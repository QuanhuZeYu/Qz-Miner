package club.heiqi.qz_miner.chain.planner;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_miner.Config;
import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import club.heiqi.qz_miner.chain.selection.CuboidBounds;
import club.heiqi.qz_miner.chain.state.ChainSession;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/** 任务拥有的已加载 chunk 视图；所有 provider/TE/Mod World 回调只在主线程准备阶段发生。 */
final class LoadedPlanningWorldView implements RuleReadContext {
    private static final int PREPARE_STEPS_PER_SLICE = 256;
    private volatile World world;
    private volatile Map<Long, Chunk> chunks;
    private final Map<Long, PreparedChunk> prepared = new ConcurrentHashMap<Long, PreparedChunk>();
    private final Set<Long> requested = Collections.newSetFromMap(new ConcurrentHashMap<Long, Boolean>());
    private final ConcurrentLinkedQueue<Long> requests = new ConcurrentLinkedQueue<Long>();
    private final ChainSubMode mode;
    private final boolean resolveOnMain;
    private final Set<Long> missing = Collections.newSetFromMap(new ConcurrentHashMap<Long, Boolean>());
    private final boolean needsCells;
    private final int minX, maxX, minY, maxY, minZ, maxZ;
    private volatile Preparation current;
    private volatile boolean closed;
    private volatile Throwable preparationFailure;
    private volatile long preparationRevision;

    @Override public long preparationRevision() { return preparationRevision; }

    private void checkFailure() {
        Throwable failure = preparationFailure;
        if (failure instanceof RuntimeException) throw (RuntimeException) failure;
        if (failure instanceof LinkageError) throw (LinkageError) failure;
    }

    LoadedPlanningWorldView(World world, ChainSession session, ChainSearchContext context) {
        this.world = world;
        mode = context.getSubMode();
        resolveOnMain = !(world instanceof WorldServer) && world.isRemote;
        needsCells = mode != null && mode.requiresLogMatch()
                || mode == ChainSubMode.INTERACT_FERTILIZE_IMMATURE_CROP
                || mode == ChainSubMode.INTERACT_LIQUID_SOURCE;
        ChainTarget origin = context.getOrigin();
        long radius = context.getMaxRadius() == Integer.MAX_VALUE
                ? (long) context.getMaxTargets() + 1L : Math.max(0, context.getMaxRadius());
        if (mode != null && mode.requiresLogMatch()) radius += Math.max(1, Config.chainLoggingShellLayers);
        CuboidBounds cuboid = session.getRequest().getCuboidBounds();
        if (mode == ChainSubMode.AREA_CUBOID_CLEAR && cuboid != null) {
            minX = cuboid.getMinX(); maxX = cuboid.getMaxX();
            minZ = cuboid.getMinZ(); maxZ = cuboid.getMaxZ();
            minY = Math.max(0, cuboid.getMinY()); maxY = Math.min(world.getHeight() - 1, cuboid.getMaxY());
        } else if (mode == ChainSubMode.AREA_SECTION_CLEAR) {
            minX = origin.getX() >> 4 << 4; maxX = minX + 15;
            minZ = origin.getZ() >> 4 << 4; maxZ = minZ + 15;
            minY = Math.max(0, origin.getY() >> 4 << 4); maxY = Math.min(world.getHeight() - 1, minY + 15);
        } else {
            minX = clamp((long) origin.getX() - radius); maxX = clamp((long) origin.getX() + radius);
            minZ = clamp((long) origin.getZ() - radius); maxZ = clamp((long) origin.getZ() + radius);
            minY = (int) Math.max(0L, (long) origin.getY() - radius);
            maxY = (int) Math.min(world.getHeight() - 1L, (long) origin.getY() + radius);
        }
        Map<Long, Chunk> loaded = new HashMap<Long, Chunk>();
        if (world instanceof WorldServer) {
            for (Chunk chunk : ((WorldServer) world).theChunkProviderServer.loadedChunks) {
                if (containsChunk(chunk.xPosition, chunk.zPosition)) loaded.put(key(chunk.xPosition, chunk.zPosition), chunk);
            }
        }
        chunks = resolveOnMain ? new ConcurrentHashMap<Long, Chunk>() : Collections.unmodifiableMap(loaded);
    }

    private static int clamp(long coordinate) { return (int) Math.max(-30000000L, Math.min(29999999L, coordinate)); }
    private static long key(int x, int z) { return (long) x << 32 ^ z & 0xffffffffL; }
    private boolean containsChunk(int x, int z) { return x >= minX >> 4 && x <= maxX >> 4 && z >= minZ >> 4 && z <= maxZ >> 4; }
    private boolean contains(ChainTarget target) {
        return target != null && target.getX() >= minX && target.getX() <= maxX
                && target.getY() >= minY && target.getY() <= maxY && target.getZ() >= minZ && target.getZ() <= maxZ;
    }

    @Override
    public int getMinY() {
        return minY;
    }

    @Override
    public int getMaxY() {
        return maxY;
    }

    @Override
    public boolean isSectionEmpty(int x, int y, int z) {
        checkFailure();
        if (closed || y < minY || y > maxY) {
            return false;
        }
        Chunk chunk = chunks.get(key(x >> 4, z >> 4));
        if (chunk == null) {
            return false;
        }
        ExtendedBlockStorage[] storage = chunk.getBlockStorageArray();
        int section = y >> 4;
        if (section < 0 || section >= storage.length) {
            return false;
        }
        // 每次读取当前 storage 与计数，区段填充、清空或替换后不会沿用旧的空状态。
        ExtendedBlockStorage currentStorage = storage[section];
        return currentStorage == null || currentStorage.isEmpty();
    }

    @Override public boolean isReady(ChainTarget target) {
        checkFailure();
        if (closed || !contains(target)) return true;
        Long key = key(target.getX() >> 4, target.getZ() >> 4);
        if (prepared.containsKey(key) || missing.contains(key) || !resolveOnMain && !chunks.containsKey(key)) return true;
        if (requested.add(key)) requests.add(key);
        return false;
    }

    @Override public BlockRead read(ChainTarget target) {
        checkFailure();
        if (closed || !contains(target)) return BlockRead.UNAVAILABLE;
        Long key = key(target.getX() >> 4, target.getZ() >> 4);
        PreparedChunk ready = prepared.get(key);
        if (ready == null) return BlockRead.UNAVAILABLE;
        Chunk chunk = ready.chunk;
        Map<ChainTarget, BlockRead> facts = ready.facts;
        // 同一 chunk 引用完成两项只读，不回 provider，也不触碰 Chunk 的懒建 TE 方法。
        Block block = chunk.getBlock(target.getX() & 15, target.getY(), target.getZ() & 15);
        int metadata = chunk.getBlockMetadata(target.getX() & 15, target.getY(), target.getZ() & 15);
        BlockRead fact = facts.get(target);
        if (needsCells && block != null && block != Blocks.air && fact == null) return BlockRead.UNAVAILABLE;
        return BlockRead.loaded(block, metadata, fact);
    }

    @Override public void prepare(BooleanSupplier hasBudget) {
        World owner = world;
        if (closed || owner == null) return;
        for (int steps = 0; steps < PREPARE_STEPS_PER_SLICE && !closed && hasBudget.getAsBoolean(); steps++) {
            if (current == null) {
                Long next = requests.poll();
                if (next == null) return;
                Chunk chunk = chunks.get(next);
                if (chunk == null && resolveOnMain) {
                    int chunkX = (int) (next >> 32);
                    int chunkZ = (int) next.longValue();
                    // 此分支仅 client preview 主线程使用：client provider 查已有表，EmptyChunk 表示缺失。
                    // server provider 只取启动时公开 loadedChunks，绝不走这里的按需 provide。
                    net.minecraft.world.chunk.IChunkProvider provider = owner.getChunkProvider();
                    if (provider.chunkExists(chunkX, chunkZ)) {
                        Chunk existing = provider.provideChunk(chunkX, chunkZ);
                        if (!(existing instanceof net.minecraft.world.chunk.EmptyChunk)) chunk = existing;
                    }
                    if (!closed && chunk != null) chunks.put(next, chunk);
                }
                if (chunk == null) {
                    if (!closed) { missing.add(next); preparationRevision++; }
                    continue;
                }
                current = new Preparation(next, chunk);
            }
            Preparation active = current;
            if (active == null || closed) { current = null; return; }
            try {
                boolean complete = active.step(owner);
                // 已保存的准备游标/事实也是协作活性；不改变 visited/confirmed 等业务计数。
                preparationRevision++;
                if (complete) {
                    if (!closed) prepared.put(active.key, new PreparedChunk(active.chunk, active.facts));
                    current = null;
                }
            } catch (RuntimeException | LinkageError failure) {
                preparationFailure = failure;
                current = null;
                return;
            }
            if (closed) { prepared.clear(); current = null; return; }
        }
    }

    @Override public void close() {
        closed = true;
        world = null;
        chunks = Collections.emptyMap();
        prepared.clear();
        requested.clear();
        missing.clear();
        requests.clear();
        current = null;
    }

    private static final class PreparedChunk {
        final Chunk chunk;
        final Map<ChainTarget, BlockRead> facts;
        PreparedChunk(Chunk chunk, Map<ChainTarget, BlockRead> facts) {
            this.chunk = chunk; this.facts = Collections.unmodifiableMap(facts);
        }
    }

    private final class Preparation {
        final Long key;
        final Chunk chunk;
        final Map<ChainTarget, BlockRead> facts = new HashMap<ChainTarget, BlockRead>();
        final Map<ChainTarget, TileEntity> tiles = new HashMap<ChainTarget, TileEntity>();
        final List<TileEntity> existingTiles;
        int tileIndex;
        int x, y, z;
        final int firstX, lastX, firstZ, lastZ;
        boolean scanning;

        Preparation(Long key, Chunk chunk) {
            this.key = key; this.chunk = chunk;
            // 直接复制公开现存项，不调用 getTileEntity/func_150806_e 的懒建入口。
            existingTiles = new ArrayList<TileEntity>(chunk.chunkTileEntityMap.values());
            firstX = Math.max(minX, chunk.xPosition << 4); lastX = Math.min(maxX, (chunk.xPosition << 4) + 15);
            firstZ = Math.max(minZ, chunk.zPosition << 4); lastZ = Math.min(maxZ, (chunk.zPosition << 4) + 15);
            x = firstX; y = minY; z = firstZ;
        }

        boolean step(World owner) {
            if (!scanning && tileIndex < existingTiles.size()) {
                TileEntity tile = existingTiles.get(tileIndex++);
                ChainTarget target = new ChainTarget(tile.xCoord, tile.yCoord, tile.zCoord);
                if (contains(target)) {
                    tiles.put(target, tile);
                    if (!needsCells) capture(owner, target, tile);
                }
                return false;
            }
            scanning = true;
            if (!needsCells || y > maxY) return true;
            ChainTarget target = new ChainTarget(x, y, z);
            capture(owner, target, tiles.get(target));
            if (++z > lastZ) { z = firstZ; if (++x > lastX) { x = firstX; y++; } }
            return y > maxY;
        }

        void capture(World owner, ChainTarget target, TileEntity tile) {
            Block block = chunk.getBlock(target.getX() & 15, target.getY(), target.getZ() & 15);
            int metadata = chunk.getBlockMetadata(target.getX() & 15, target.getY(), target.getZ() & 15);
            if (block != null && block != Blocks.air) {
                facts.put(target, BlockRead.capture(owner, target, block, metadata, tile, mode));
            }
        }
    }
}
