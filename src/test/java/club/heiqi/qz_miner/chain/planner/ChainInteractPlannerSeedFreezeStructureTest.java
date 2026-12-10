package club.heiqi.qz_miner.chain.planner;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.chain.eventbus.ChainEventBus;
import club.heiqi.qz_miner.chain.eventbus.event.ChainKeyPressed;
import club.heiqi.qz_miner.chain.eventbus.event.PlanStarted;
import club.heiqi.qz_miner.chain.eventbus.event.RightClickObserved;
import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import club.heiqi.qz_miner.chain.statemachine.ChainStateMachine;
import club.heiqi.qz_miner.compat.adapter.TileIdentityToken;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;

/** 右键目标路由与事件冻结身份的实际行为。 */
public class ChainInteractPlannerSeedFreezeStructureTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-0000000000B2");
    private static final long TICK = 7L;
    private static final long NANOS = 11L;
    private static final long SERVER_ROUND = 42L;

    /** BLOCK/AIR 与液体子模式按真实路由判定选择目标来源。 */
    @Test
    public void blockAndAirUseSeparateTargetSourcesWithLiquidFlag() {
        assertRoute(ChainSubMode.INTERACT_LIQUID_SOURCE, PlayerInteractEvent.Action.RIGHT_CLICK_BLOCK, true);
        assertRoute(ChainSubMode.INTERACT_LIQUID_SOURCE, PlayerInteractEvent.Action.RIGHT_CLICK_AIR, true);
        assertRoute(ChainSubMode.INTERACT_BASE, PlayerInteractEvent.Action.RIGHT_CLICK_AIR, true);
        assertRoute(ChainSubMode.INTERACT_BASE, PlayerInteractEvent.Action.RIGHT_CLICK_BLOCK, false);
        assertRoute(ChainSubMode.INTERACT_CROP, PlayerInteractEvent.Action.RIGHT_CLICK_BLOCK, false);
        assertRoute(ChainSubMode.INTERACT_FERTILIZE_IMMATURE_CROP,
                PlayerInteractEvent.Action.RIGHT_CLICK_BLOCK, false);

    }

    /** ARMED 右键观测产生的 PlanStarted 保留冻结身份与工具轮次。 */
    @Test
    public void stateMachinePreservesFrozenSeedAndToolRound() {
        ChainEventBus bus = new ChainEventBus();
        bus.bindMainThread(Thread.currentThread());
        new ChainStateMachine(bus);
        final List<PlanStarted> started = new ArrayList<PlanStarted>();
        bus.subscribe(PlanStarted.class, started::add);

        Block seedBlock = new TestBlock();
        TileIdentityToken seedIdentity = TileIdentityToken.present("qz-test", "qz.test.TileEntity", "identity");
        bus.publish(new ChainKeyPressed(PLAYER, 0, TICK, NANOS, true));
        bus.drain();
        bus.publish(new RightClickObserved(PLAYER, SERVER_ROUND, 0, TICK, NANOS, 1, 2, 3, 0, 1,
                0.5F, 0.5F, 0.5F, seedBlock, 7, seedIdentity));
        bus.drain();

        Assert.assertEquals("ARMED 右键观测必须广播一次 PlanStarted", 1, started.size());
        PlanStarted planStarted = started.get(0);
        Assert.assertSame("冻结 seed 方块必须原样传播", seedBlock, planStarted.getSeedBlock());
        Assert.assertEquals("冻结 seed metadata 必须原样传播", 7, planStarted.getSeedMeta());
        Assert.assertSame("冻结 seed 身份 token 必须原样传播", seedIdentity, planStarted.getSeedTileIdentity());
        Assert.assertEquals("工具轮次必须原样传播", SERVER_ROUND, planStarted.getServerRoundId());

    }

    private static void assertRoute(ChainSubMode subMode, PlayerInteractEvent.Action action, boolean byRay) {
        Assert.assertEquals(subMode + " x " + action + " 的路由判定",
                byRay, ChainInteractPlanner.resolvesBySharedRay(subMode, action));
    }

    /** 冻结 seed 用的最小方块（纯身份载体）。 */
    private static final class TestBlock extends Block {
        private TestBlock() {
            super(Material.wood);
        }
    }
}
