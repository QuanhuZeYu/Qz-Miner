package club.heiqi.qz_miner.chain.eventbus.event;

import java.util.UUID;

import club.heiqi.qz_miner.chain.eventbus.ChainEvent;
import club.heiqi.qz_miner.chain.planner.MiningToolSnapshot;
import club.heiqi.qz_miner.compat.adapter.TileIdentityToken;
import net.minecraft.block.Block;

/**
 * 状态机进入 PLANNING 后发布的不可变规划上下文，供规划桥冻结配置并启动 worker。
 * 破坏路径的命中偏移取零，右键保留实际命中点；种子身份沿用原动作窗口的冻结值。
 */
public final class PlanStarted extends ChainEvent {

    /** 连锁起点坐标 X。 */
    private final int x;
    /** 连锁起点坐标 Y。 */
    private final int y;
    /** 连锁起点坐标 Z。 */
    private final int z;
    /** 所在维度 ID。 */
    private final int dimensionId;
    /** 命中方向（Forge side，0-5）。 */
    private final int sideHit;
    /** 命中方块内 X 偏移（0-1），破坏路径填 0。 */
    private final float hitX;
    /** 命中方块内 Y 偏移（0-1），破坏路径填 0。 */
    private final float hitY;
    /** 命中方块内 Z 偏移（0-1），破坏路径填 0。 */
    private final float hitZ;
    /** 种子方块：破坏与右键路径在各自最后存活窗口冻结并透传；左键兼容路径传 null，由主线程 resolver 解析。 */
    private final Block seedBlock;
    /** 种子 metadata：与 seedBlock 配对，破坏与右键路径透传完整冻结值；左键兼容路径传 0。 */
    private final int seedMeta;
    /** 破坏与右键路径在最后存活窗口捕获并传播的不可变种子 TileEntity 身份。 */
    private final TileIdentityToken seedTileIdentity;
    private final MiningToolSnapshot miningTools;

    /**
     * @param playerUUID     触发玩家 UUID
     * @param generation     所属连锁代际（状态机 T4 自增后的新代际）
     * @param serverTick     发布时服务端 tick
     * @param timestampNanos 发布时刻纳秒戳
     * @param x              起点坐标 X
     * @param y              起点坐标 Y
     * @param z              起点坐标 Z
     * @param dimensionId    维度 ID
     * @param sideHit        命中方向（0-5）
     * @param hitX           命中方块内 X 偏移（破坏路径填 0）
     * @param hitY           命中方块内 Y 偏移（破坏路径填 0）
     * @param hitZ           命中方块内 Z 偏移（破坏路径填 0）
     * @param seedBlock      种子方块：破坏与右键路径透传各自最后存活窗口的冻结值；左键兼容路径走 resolver 时传 null
     * @param seedMeta       种子 metadata：与 seedBlock 配对，破坏与右键路径透传完整冻结值；左键兼容路径传 0
     */
    public PlanStarted(UUID playerUUID, int generation, long serverTick, long timestampNanos,
                        int x, int y, int z, int dimensionId, int sideHit,
                        float hitX, float hitY, float hitZ,
                        Block seedBlock, int seedMeta) {
        this(playerUUID, ChainEvent.NO_SERVER_ROUND_ID, generation, serverTick, timestampNanos,
                x, y, z, dimensionId, sideHit, hitX, hitY, hitZ, seedBlock, seedMeta,
                TileIdentityToken.unresolved());
    }

    /** 构造带纯值种子身份的规划启动事件。 */
    public PlanStarted(UUID playerUUID, int generation, long serverTick, long timestampNanos,
                        int x, int y, int z, int dimensionId, int sideHit,
                        float hitX, float hitY, float hitZ,
                        Block seedBlock, int seedMeta, TileIdentityToken seedTileIdentity) {
        this(playerUUID, ChainEvent.NO_SERVER_ROUND_ID, generation, serverTick, timestampNanos,
                x, y, z, dimensionId, sideHit, hitX, hitY, hitZ, seedBlock, seedMeta, seedTileIdentity);
    }

    /** 构造带服务端轮次关联的规划启动事件。 */
    public PlanStarted(UUID playerUUID, long serverRoundId, int generation, long serverTick, long timestampNanos,
                       int x, int y, int z, int dimensionId, int sideHit,
                       float hitX, float hitY, float hitZ,
                       Block seedBlock, int seedMeta) {
        this(playerUUID, serverRoundId, generation, serverTick, timestampNanos,
                x, y, z, dimensionId, sideHit, hitX, hitY, hitZ, seedBlock, seedMeta,
                TileIdentityToken.unresolved());
    }

    /** 构造带服务端轮次和纯值种子身份的规划启动事件。 */
    public PlanStarted(UUID playerUUID, long serverRoundId, int generation, long serverTick, long timestampNanos,
                       int x, int y, int z, int dimensionId, int sideHit,
                       float hitX, float hitY, float hitZ,
                       Block seedBlock, int seedMeta, TileIdentityToken seedTileIdentity) {
        this(playerUUID, serverRoundId, generation, serverTick, timestampNanos,
                x, y, z, dimensionId, sideHit, hitX, hitY, hitZ, seedBlock, seedMeta, seedTileIdentity, null);
    }

    /** 规划沿用动作窗口的工具授权，不重新绑定已经变化的主手。 */
    public PlanStarted(UUID playerUUID, long serverRoundId, int generation, long serverTick, long timestampNanos,
            int x, int y, int z, int dimensionId, int sideHit, float hitX, float hitY, float hitZ,
            Block seedBlock, int seedMeta, TileIdentityToken seedTileIdentity, MiningToolSnapshot miningTools) {
        super(playerUUID, serverRoundId, generation, serverTick, timestampNanos);
        this.x = x;
        this.y = y;
        this.z = z;
        this.dimensionId = dimensionId;
        this.sideHit = sideHit;
        this.hitX = hitX;
        this.hitY = hitY;
        this.hitZ = hitZ;
        this.seedBlock = seedBlock;
        this.seedMeta = seedMeta;
        this.seedTileIdentity = seedTileIdentity == null ? TileIdentityToken.unresolved() : seedTileIdentity;
        this.miningTools = miningTools;
    }

    /** @return 起点坐标 X */
    public int getX() { return x; }
    /** @return 起点坐标 Y */
    public int getY() { return y; }
    /** @return 起点坐标 Z */
    public int getZ() { return z; }
    /** @return 维度 ID */
    public int getDimensionId() { return dimensionId; }
    /** @return 命中方向（0-5） */
    public int getSideHit() { return sideHit; }
    /** @return 命中方块内 X 偏移（破坏路径为 0） */
    public float getHitX() { return hitX; }
    /** @return 命中方块内 Y 偏移（破坏路径为 0） */
    public float getHitY() { return hitY; }
    /** @return 命中方块内 Z 偏移（破坏路径为 0） */
    public float getHitZ() { return hitZ; }
    /** @return 种子方块（破坏与右键路径为最后存活窗口冻结值；左键兼容路径可为 null） */
    public Block getSeedBlock() { return seedBlock; }
    /** @return 种子 metadata（与 getSeedBlock() 配对） */
    public int getSeedMeta() { return seedMeta; }
    /** @return 破坏与右键路径冻结的不可变 TileEntity 身份；旧构造器固定为 UNRESOLVED */
    public TileIdentityToken getSeedTileIdentity() { return seedTileIdentity; }

    public MiningToolSnapshot getMiningTools() {
        return miningTools;
    }
}
