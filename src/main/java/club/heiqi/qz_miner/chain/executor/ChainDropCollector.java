package club.heiqi.qz_miner.chain.executor;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.chain.ChainPlayerOrder;
import club.heiqi.qz_miner.chain.eventbus.ChainTickSource;
import club.heiqi.qz_miner.chain.state.ChainExecutionStatus;
import club.heiqi.qz_miner.chain.state.ChainPlayerDropBuffer;
import club.heiqi.qz_miner.chain.state.ChainPlayerDropBuffer.Delivery;
import club.heiqi.qz_miner.chain.state.ChainPlayerState;
import club.heiqi.qz_miner.parallel.ParallelTickStage;
import club.heiqi.qz_miner.parallel.TickTimeBudget;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.BlockEvent;

/**
 * 连锁掉落聚合器。
 */
public class ChainDropCollector {

    /** 达阈值后延后重试并输出摘要，未交付资产继续保留。 */
    private static final int DROP_RELEASE_FAST_RETRIES = 100;
    private static final long DROP_RELEASE_RETRY_INTERVAL_TICKS = 100L;

    private UUID lastServedPlayer;
    private long deliveryTick;

    public ChainDropCollector() {
        MinecraftForge.EVENT_BUS.register(this);
        FMLCommonHandler.instance().bus().register(this);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onHarvestDrops(BlockEvent.HarvestDropsEvent event) {
        if (!(event.harvester instanceof EntityPlayerMP) || MyMod.chainStateService == null) {
            return;
        }

        ChainPlayerState playerState = MyMod.chainStateService.getPlayerState(event.harvester.getUniqueID());
        if (playerState == null) {
            return;
        }
        boolean executing = playerState.isExecuting();
        // 起点方块掉落捕获：原版 tryHarvestBlock 同 tick 同步触发 HarvestDropsEvent 早于 collector 执行窗口，
        // armed 一次后此处也收；consume 必须只调一次（一次性语义）。
        boolean seedArmed = playerState.consumeSeedDropCaptureIfArmed(ChainTickSource.currentServerTick());
        if (!executing && !seedArmed) {
            return;
        }
        // Forge 在此事件返回后才检查方块掉落规则。禁掉落和恢复快照时由原路径处理。
        if (event.drops.isEmpty() || event.world.isRemote || event.world.restoringBlockSnapshots
            || !event.world.getGameRules().getGameRuleBooleanValue("doTileDrops")) {
            return;
        }

        if (seedArmed) {
            // 起点先同步掉落，下一次 START 才处理破坏事件。提前发放会让空手玩家拾取后被判换手。
            playerState.deferDropReleaseUntil(deliveryTick + 1L);
        }
        ChainPlayerDropBuffer dropBuffer = playerState.getDropBuffer();
        // 验床会请求重生点附近的区块，每批首次收集时记录一次，实际降级时再查现场。
        if (dropBuffer.isEmpty()) {
            ChainDropReleaseHelper.rememberRespawnOrWorldSpawn(event.harvester, dropBuffer);
        }
        // 普通收获按原始栈逐次抽取，合并后才抽取会改变概率。精准采集由 Forge 直接发放。
        if (event.isSilkTouching || event.dropChance >= 1.0F) {
            dropBuffer.addAll(event.drops);
        } else {
            for (ItemStack drop : event.drops) {
                if (event.world.rand.nextFloat() <= event.dropChance) {
                    dropBuffer.add(drop);
                }
            }
        }
        event.drops.clear();
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            // 以事件队列处理前的 START 为交付周期边界。原版计数器在 START 回调结束后才自增。
            deliveryTick++;
            return;
        }
        if (MyMod.chainStateService == null || MyMod.playerManager == null) {
            return;
        }

        List<ChainPlayerState> ready = null;
        for (ChainPlayerState state : MyMod.chainStateService.getPlayerStates()) {
            if (state.getDropBuffer().isEmpty()) {
                MyMod.chainStateService.removeDeliveredDropOwner(state);
            } else if (readyToRelease(state, deliveryTick)) {
                if (ready == null) {
                    ready = new ArrayList<>();
                }
                ready.add(state);
            }
        }
        if (ready == null) {
            return;
        }

        ChainPlayerOrder.startAfter(ready, ChainPlayerState::getPlayerUUID, lastServedPlayer);
        ChainDropReleaseHelper helper = serverTickDelivery();
        for (ChainPlayerState state : ready) {
            // 前一名玩家的 Forge 回调可能让下一名玩家重连或重新开始挖掘。
            if (MyMod.chainStateService.getPlayerState(state.getPlayerUUID()) != state
                || state.getDropBuffer().isEmpty() || !readyToRelease(state, deliveryTick)) {
                continue;
            }
            releaseDrops(state, helper, deliveryTick);
            lastServedPlayer = state.getPlayerUUID();
            // 整个服务端窗口至少尝试一栈。预算耗尽后，下个 tick 从后继玩家开始。
            if (!helper.hasTimeLeft()) {
                break;
            }
        }
    }

    private static boolean readyToRelease(ChainPlayerState state, long serverTick) {
        return state.getExecutionStatus() == ChainExecutionStatus.IDLE && state.isDropReleaseReady(serverTick);
    }

    private static void releaseDrops(ChainPlayerState state, ChainDropReleaseHelper helper, long serverTick) {
        state.deferDropReleaseUntil(serverTick + 1L);
        UUID playerId = state.getPlayerUUID();
        Delivery result = Delivery.REJECTED;
        try {
            EntityPlayer player = MyMod.playerManager.getPlayer(playerId);
            result = helper.releasePending(player, state.getDropBuffer(), playerId.toString(), "server-tick");
        } catch (RuntimeException | LinkageError failure) {
            MyMod.LOG.debug("[ChainDropCollector] 玩家 {} 的掉落释放上下文异常，保留未交付部分", playerId, failure);
        }
        if (result != Delivery.REJECTED) {
            state.resetDropReleaseFailure();
            if (result == Delivery.DEFERRED) {
                state.deferDropReleaseUntil(serverTick + 1L);
            } else {
                MyMod.chainStateService.removeDeliveredDropOwner(state);
            }
            return;
        }

        int failures = state.incrementDropReleaseFailure();
        if (failures >= DROP_RELEASE_FAST_RETRIES) {
            state.deferDropReleaseUntil(serverTick + DROP_RELEASE_RETRY_INTERVAL_TICKS);
        }
        if (failures == 1 || failures >= DROP_RELEASE_FAST_RETRIES) {
            MyMod.LOG.warn("[ChainDropCollector] 玩家 {} 的掉落连续 {} 次交付失败，仍保留 {} 组",
                playerId, failures, state.getDropBuffer().size());
        }
    }

    private static ChainDropReleaseHelper serverTickDelivery() {
        TickTimeBudget budget = MyMod.parallelTickExecutor == null ? null
            : MyMod.parallelTickExecutor.currentTimeBudget(ParallelTickStage.SERVER_POST);
        return budget == null ? ChainDropReleaseHelper.IMMEDIATE : new ChainDropReleaseHelper(budget::hasTimeLeft);
    }
}
