package club.heiqi.qz_miner.chain.executor;

import java.util.function.BooleanSupplier;

import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.chain.state.ChainPlayerDropBuffer;
import club.heiqi.qz_miner.chain.state.ChainPlayerDropBuffer.Delivery;
import club.heiqi.qz_miner.chain.state.ChainPlayerDropBuffer.FallbackTarget;
import cpw.mods.fml.common.FMLCommonHandler;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ChunkCoordinates;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.IChunkProvider;

/**
 * 玩家级掉落缓冲释放助手。
 */
public final class ChainDropReleaseHelper {

    /** 登出、停服和显式领取没有可依赖的后续 tick，立即尝试完整交付。 */
    public static final ChainDropReleaseHelper IMMEDIATE = new ChainDropReleaseHelper(() -> true);

    private final BooleanSupplier hasTimeLeft;

    ChainDropReleaseHelper(BooleanSupplier hasTimeLeft) {
        this.hasTimeLeft = hasTimeLeft;
    }

    boolean hasTimeLeft() {
        return hasTimeLeft.getAsBoolean();
    }

    /** 仅在真正拒绝交付时换位置。预算用完仍由原玩家下次领取。 */
    public Delivery releasePending(EntityPlayer player, ChainPlayerDropBuffer buffer, String playerIdentity, String reason) {
        if (player instanceof EntityPlayerMP) {
            Delivery result = releaseAtPlayer((EntityPlayerMP) player, buffer, reason);
            if (result != Delivery.REJECTED) {
                return result;
            }
            // 查床和切换投放地点也是新的主线程操作，不能越过当前窗口。
            if (!hasTimeLeft()) {
                return Delivery.DEFERRED;
            }
        }
        if (player != null) {
            WorldServer world = rememberRespawnOrWorldSpawn(player, buffer);
            if (world != null) {
                return releaseAtTarget(world, buffer, buffer.getFallbackTarget(), playerIdentity,
                    reason + "-respawn-fallback");
            }
        }
        FallbackTarget target = buffer.getFallbackTarget();
        if (target == null) {
            return Delivery.REJECTED;
        }
        MinecraftServer server = FMLCommonHandler.instance().getMinecraftServerInstance();
        if (server == null) {
            return Delivery.REJECTED;
        }
        return releaseAtTarget(server.worldServerForDimension(target.getDimension()), buffer, target, playerIdentity,
            reason + "-remembered-fallback");
    }

    public Delivery releaseAtPlayer(EntityPlayerMP player, ChainPlayerDropBuffer buffer, String reason) {
        return releaseAtCoordinates(player.worldObj, player.posX, player.posY, player.posZ, buffer,
            player.getUniqueID().toString(), reason);
    }

    /** 缓存玩家离线后可用的重生点。找不到新位置时保留之前的有效坐标。 */
    static WorldServer rememberRespawnOrWorldSpawn(EntityPlayer player, ChainPlayerDropBuffer buffer) {
        WorldServer world = resolveRespawnWorld(player);
        if (world == null) {
            world = resolveFallbackWorld(player);
        }
        if (world == null) {
            return null;
        }
        ChunkCoordinates spawn = resolveRespawnCoordinates(player, world);
        if (spawn == null) {
            spawn = world.getSpawnPoint();
        }
        if (spawn == null) {
            return null;
        }
        buffer.rememberFallbackTarget(world.provider.dimensionId, spawn.posX + 0.5D, spawn.posY + 0.1D, spawn.posZ + 0.5D);
        return world;
    }

    private Delivery releaseAtTarget(World world, ChainPlayerDropBuffer buffer, FallbackTarget target,
            String playerIdentity, String reason) {
        return releaseAtCoordinates(world, target.getX(), target.getY(), target.getZ(), buffer, playerIdentity, reason);
    }

    private Delivery releaseAtCoordinates(World world, double x, double y, double z, ChainPlayerDropBuffer buffer,
            String playerIdentity, String reason) {
        if (world == null || world.isRemote || world.restoringBlockSnapshots || buffer.isEmpty()) {
            return Delivery.REJECTED;
        }
        try {
            if (!prepareDropChunk(world, x, z)) {
                return Delivery.REJECTED;
            }
            Delivery result = buffer.releaseTo(stack -> spawnAt(world, x, y, z, stack), hasTimeLeft);
            if (result == Delivery.REJECTED) {
                MyMod.LOG.debug("[ChainDropCollector] 玩家 {} 的掉落尚未交付，原因={} 剩余组数={} 位置=({}, {}, {})",
                    playerIdentity, reason, buffer.size(), x, y, z);
            }
            return result;
        } catch (RuntimeException | LinkageError failure) {
            MyMod.LOG.warn("[ChainDropCollector] 玩家 {} 的掉落生成异常，原因={} 剩余组数={}",
                playerIdentity, reason, buffer.size(), failure);
            return Delivery.REJECTED;
        }
    }

    private static boolean prepareDropChunk(World world, double x, double z) {
        // Forge 在原实体入区块前就可能创建替代实体。替代实体不继承 forceSpawn，必须先确保区块可接收。
        int chunkX = MathHelper.floor_double(x) >> 4;
        int chunkZ = MathHelper.floor_double(z) >> 4;
        IChunkProvider provider = world.getChunkProvider();
        if (provider.chunkExists(chunkX, chunkZ)) {
            return true;
        }
        world.getChunkFromChunkCoords(chunkX, chunkZ);
        return provider.chunkExists(chunkX, chunkZ);
    }

    private static boolean spawnAt(World world, double x, double y, double z, ItemStack stack) {
        EntityItem entity = new EntityItem(world, x, y, z, stack);
        // Forge 成功替换自定义物品时会取消原实体，不能把这次取消误作拒收再投。
        entity.forceSpawn = true;
        try {
            return world.spawnEntityInWorld(entity);
        } catch (RuntimeException | LinkageError failure) {
            // Forge 1.7.10 在实体入表后才通知监听器。通知抛错时，已由世界接管的那一栈不能重投。
            if (!entity.addedToChunk || !world.loadedEntityList.contains(entity)) {
                throw failure;
            }
            MyMod.LOG.warn("[ChainDropCollector] 掉落实体已加入世界，后续通知异常", failure);
            return true;
        }
    }

    private static WorldServer resolveRespawnWorld(EntityPlayer player) {
        MinecraftServer server = FMLCommonHandler.instance().getMinecraftServerInstance();
        if (server == null || player == null) {
            return null;
        }

        int dimension = player.dimension;
        WorldServer world = server.worldServerForDimension(dimension);
        if (world == null) {
            return null;
        }

        if (!world.provider.canRespawnHere()) {
            int respawnDimension = player instanceof EntityPlayerMP
                ? world.provider.getRespawnDimension((EntityPlayerMP) player)
                : 0;
            world = server.worldServerForDimension(respawnDimension);
        }
        return world;
    }

    private static WorldServer resolveFallbackWorld(EntityPlayer player) {
        MinecraftServer server = FMLCommonHandler.instance().getMinecraftServerInstance();
        if (server == null) {
            return null;
        }

        if (player != null && player.worldObj instanceof WorldServer) {
            return (WorldServer) player.worldObj;
        }
        return server.worldServerForDimension(0);
    }

    private static ChunkCoordinates resolveRespawnCoordinates(EntityPlayer player, WorldServer world) {
        if (player == null || world == null) {
            return null;
        }

        ChunkCoordinates bedLocation = player.getBedLocation(world.provider.dimensionId);
        boolean forced = player.isSpawnForced(world.provider.dimensionId);
        if (bedLocation == null) {
            return null;
        }
        return EntityPlayer.verifyRespawnCoordinates(world, bedLocation, forced);
    }
}
