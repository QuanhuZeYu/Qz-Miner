package club.heiqi.qz_miner.chain.planner;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_miner.Config;
import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import club.heiqi.qz_miner.chain.selection.CuboidBounds;
import club.heiqi.qz_miner.chain.state.ChainSession;
import net.minecraft.block.Block;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.EmptyChunk;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/** 任务拥有的小窗事实视图；provider、现存 TE 与依赖世界的 Mod 规则只在主线程准备。 */
final class LoadedPlanningWorldView implements RuleReadContext {
    private static final int PREPARE_STEPS_PER_SLICE = 256;
    private static final int MAX_FACTS = 1024;
    private static final int MAX_CLIENT_CHUNKS = 64;
    private static final int MAX_EMPTY_SECTIONS = 256;
    private final Object factsLock = new Object();
    private final LinkedHashMap<ChainTarget, Fact> facts = new LinkedHashMap<ChainTarget, Fact>(128, 0.75F, true);
    private final ArrayDeque<Fact> requests = new ArrayDeque<Fact>();
    private final LinkedHashMap<ChainTarget, Boolean> emptySections = new LinkedHashMap<ChainTarget, Boolean>();
    private volatile Map<Long, Chunk> serverChunks;
    private final LinkedHashMap<Long, Chunk> clientChunks = new LinkedHashMap<Long, Chunk>(16, 0.75F, true);
    private final ChainSubMode mode;
    private final boolean resolveOnMain;
    private final int minX;
    private final int maxX;
    private final int minY;
    private final int maxY;
    private final int minZ;
    private final int maxZ;
    private volatile World world;
    private volatile boolean closed;
    private volatile Throwable preparationFailure;
    private volatile long preparationRevision;

    LoadedPlanningWorldView(World world, ChainSession session, ChainSearchContext context) {
        this.world = world;
        mode = context.getSubMode();
        resolveOnMain = !(world instanceof WorldServer) && world.isRemote;
        ChainTarget origin = context.getOrigin();
        long radius = context.getMaxRadius() == Integer.MAX_VALUE
                ? (long) context.getMaxTargets() + 1L : Math.max(0, context.getMaxRadius());
        if (mode != null && mode.requiresLogMatch()) {
            radius += Math.max(1, Config.chainLoggingShellLayers);
        }
        CuboidBounds cuboid = session.getRequest().getCuboidBounds();
        if (mode == ChainSubMode.AREA_CUBOID_CLEAR && cuboid != null) {
            minX = cuboid.getMinX();
            maxX = cuboid.getMaxX();
            minZ = cuboid.getMinZ();
            maxZ = cuboid.getMaxZ();
            minY = Math.max(0, cuboid.getMinY());
            maxY = Math.min(world.getHeight() - 1, cuboid.getMaxY());
        } else if (mode == ChainSubMode.AREA_SECTION_CLEAR) {
            minX = origin.getX() >> 4 << 4;
            maxX = minX + 15;
            minZ = origin.getZ() >> 4 << 4;
            maxZ = minZ + 15;
            minY = Math.max(0, origin.getY() >> 4 << 4);
            maxY = Math.min(world.getHeight() - 1, minY + 15);
        } else {
            minX = clamp((long) origin.getX() - radius);
            maxX = clamp((long) origin.getX() + radius);
            minZ = clamp((long) origin.getZ() - radius);
            maxZ = clamp((long) origin.getZ() + radius);
            minY = (int) Math.max(0L, (long) origin.getY() - radius);
            maxY = (int) Math.min(world.getHeight() - 1L, (long) origin.getY() + radius);
        }
        Map<Long, Chunk> loaded = new HashMap<Long, Chunk>();
        if (world instanceof WorldServer) {
            for (Chunk chunk : ((WorldServer) world).theChunkProviderServer.loadedChunks) {
                if (containsChunk(chunk.xPosition, chunk.zPosition)) {
                    loaded.put(key(chunk.xPosition, chunk.zPosition), chunk);
                }
            }
        }
        serverChunks = Collections.unmodifiableMap(loaded);
    }

    private static int clamp(long coordinate) {
        return (int) Math.max(-30000000L, Math.min(29999999L, coordinate));
    }

    private static long key(int x, int z) {
        return (long) x << 32 ^ z & 0xffffffffL;
    }

    private boolean containsChunk(int x, int z) {
        return x >= minX >> 4 && x <= maxX >> 4 && z >= minZ >> 4 && z <= maxZ >> 4;
    }

    private boolean contains(ChainTarget target) {
        return target != null && target.getX() >= minX && target.getX() <= maxX
                && target.getY() >= minY && target.getY() <= maxY
                && target.getZ() >= minZ && target.getZ() <= maxZ;
    }

    private void checkFailure() {
        Throwable failure = preparationFailure;
        if (failure instanceof RuntimeException) {
            throw (RuntimeException) failure;
        }
        if (failure instanceof LinkageError) {
            throw (LinkageError) failure;
        }
    }

    @Override public int getMinY() { return minY; }
    @Override public int getMaxY() { return maxY; }
    @Override public long preparationRevision() { return preparationRevision; }

    @Override
    public boolean isSectionEmpty(int x, int y, int z) {
        checkFailure();
        synchronized (factsLock) {
            return !closed && Boolean.TRUE.equals(emptySections.get(sectionAt(x, y, z)));
        }
    }

    private static ChainTarget sectionAt(int x, int y, int z) {
        return new ChainTarget(x >> 4, y >> 4, z >> 4);
    }

    @Override
    public void request(ChainTarget target) {
        checkFailure();
        synchronized (factsLock) {
            requestLocked(target);
        }
    }

    private Fact requestLocked(ChainTarget target) {
        if (closed || !contains(target)) {
            return null;
        }
        Fact existing = facts.get(target);
        if (existing != null) {
            return existing;
        }
        if (facts.size() >= MAX_FACTS) {
            Iterator<Fact> iterator = facts.values().iterator();
            boolean evicted = false;
            while (iterator.hasNext()) {
                Fact candidate = iterator.next();
                if (candidate.pins == 0 && candidate.read != null) {
                    iterator.remove();
                    evicted = true;
                    break;
                }
            }
            if (!evicted) {
                return null;
            }
        }
        Fact requested = new Fact(target);
        facts.put(target, requested);
        if (!resolveOnMain && !serverChunks.containsKey(key(target.getX() >> 4, target.getZ() >> 4))) {
            // 服务端启动时的已加载表已能证明缺失，不为 missing 候选额外等待主线程。
            requested.read = BlockRead.UNAVAILABLE;
        } else {
            requests.add(requested);
        }
        return requested;
    }

    @Override
    public boolean pin(ChainTarget target) {
        checkFailure();
        synchronized (factsLock) {
            if (closed || !contains(target)) {
                return true;
            }
            Fact fact = requestLocked(target);
            if (fact == null) {
                return false;
            }
            fact.pins++;
            return true;
        }
    }

    @Override
    public void release(ChainTarget target) {
        synchronized (factsLock) {
            Fact fact = facts.get(target);
            if (fact != null && fact.pins > 0) {
                fact.pins--;
            }
        }
    }

    @Override
    public boolean isReady(ChainTarget target) {
        checkFailure();
        synchronized (factsLock) {
            if (closed || !contains(target)) {
                return true;
            }
            Fact fact = requestLocked(target);
            return fact != null && fact.read != null;
        }
    }

    @Override
    public BlockRead read(ChainTarget target) {
        checkFailure();
        synchronized (factsLock) {
            if (closed || !contains(target)) {
                return BlockRead.UNAVAILABLE;
            }
            Fact fact = facts.get(target);
            return fact == null || fact.read == null ? BlockRead.NOT_PREPARED : fact.read;
        }
    }

    @Override
    public void prepare(BooleanSupplier hasBudget) {
        World owner = world;
        if (closed || owner == null) {
            return;
        }
        // 空区段结论只属于最近一次主线程准备窗口，不由 worker 回读 storage 或 Mod。
        synchronized (factsLock) {
            emptySections.clear();
        }
        for (int steps = 0; steps < PREPARE_STEPS_PER_SLICE && !closed && hasBudget.getAsBoolean(); steps++) {
            Fact next;
            synchronized (factsLock) {
                next = requests.poll();
            }
            if (next == null) {
                return;
            }
            try {
                BlockRead read = capture(owner, next.target);
                synchronized (factsLock) {
                    if (!closed && facts.get(next.target) == next) {
                        next.read = read;
                        preparationRevision++;
                    }
                }
            } catch (RuntimeException | LinkageError failure) {
                preparationFailure = failure;
                // 失败也是可观察的终局进展，让等待中的 worker 回到既有异常收口。
                preparationRevision++;
                return;
            }
        }
    }

    private Chunk loadedChunk(World owner, ChainTarget target) {
        Long chunkKey = key(target.getX() >> 4, target.getZ() >> 4);
        if (!resolveOnMain) {
            return serverChunks.get(chunkKey);
        }
        synchronized (clientChunks) {
            if (closed) {
                return null;
            }
            Chunk chunk = clientChunks.get(chunkKey);
            if (chunk == null) {
                int chunkX = target.getX() >> 4;
                int chunkZ = target.getZ() >> 4;
                // client provider 只查已有表；server 始终使用启动时的 loadedChunks，绝不按需加载。
                IChunkProvider provider = owner.getChunkProvider();
                if (provider.chunkExists(chunkX, chunkZ)) {
                    Chunk existing = provider.provideChunk(chunkX, chunkZ);
                    if (!(existing instanceof EmptyChunk)) {
                        chunk = existing;
                    }
                }
                if (chunk != null) {
                    clientChunks.put(chunkKey, chunk);
                    if (clientChunks.size() > MAX_CLIENT_CHUNKS) {
                        Iterator<Long> iterator = clientChunks.keySet().iterator();
                        iterator.next();
                        iterator.remove();
                    }
                }
            }
            return chunk;
        }
    }

    private BlockRead capture(World owner, ChainTarget target) {
        Chunk chunk = loadedChunk(owner, target);
        if (chunk == null) {
            return BlockRead.UNAVAILABLE;
        }
        int localX = target.getX() & 15;
        int localZ = target.getZ() & 15;
        Block block = chunk.getBlock(localX, target.getY(), localZ);
        int metadata = chunk.getBlockMetadata(localX, target.getY(), localZ);
        // 按坐标取公开现存 TE，不复制整张表，也不走 Chunk 的懒建 TE 入口。
        TileEntity tile = (TileEntity) chunk.chunkTileEntityMap.get(new ChunkPosition(localX, target.getY(), localZ));
        ExtendedBlockStorage[] storage = chunk.getBlockStorageArray();
        int section = target.getY() >> 4;
        boolean empty = section >= 0 && section < storage.length
                && (storage[section] == null || storage[section].isEmpty());
        synchronized (factsLock) {
            if (!closed && emptySections.size() < MAX_EMPTY_SECTIONS) {
                emptySections.put(sectionAt(target.getX(), target.getY(), target.getZ()), empty);
            }
        }
        return BlockRead.capture(owner, target, block, metadata, tile, mode);
    }

    @Override
    public void close() {
        synchronized (factsLock) {
            closed = true;
            world = null;
            serverChunks = Collections.emptyMap();
            facts.clear();
            requests.clear();
            emptySections.clear();
        }
        synchronized (clientChunks) {
            clientChunks.clear();
        }
    }

    private static final class Fact {
        final ChainTarget target;
        BlockRead read;
        int pins;

        Fact(ChainTarget target) {
            this.target = target;
        }
    }
}
