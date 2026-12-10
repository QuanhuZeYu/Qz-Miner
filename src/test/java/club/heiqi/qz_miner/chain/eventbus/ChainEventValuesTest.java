package club.heiqi.qz_miner.chain.eventbus;

import java.util.UUID;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.chain.eventbus.event.ChainKeyPressed;
import club.heiqi.qz_miner.chain.eventbus.event.LifecycleCleanup;
import club.heiqi.qz_miner.chain.eventbus.event.ModeSwitched;
import club.heiqi.qz_miner.chain.mode.ChainMode;
import club.heiqi.qz_miner.chain.mode.ChainSubMode;

/** 事件构造后的轮次基础值与生命周期清理标记。 */
public class ChainEventValuesTest {

    /**
     * 构造 ChainKeyPressed，断言父类 4 字段 getter 返回构造入参。
     */
    @Test
    public void baseFieldsPreservedThroughSubclass() {
        UUID player = UUID.randomUUID();
        int generation = 7;
        long tick = 42L;
        long nanos = 123456789L;
        ChainKeyPressed e = new ChainKeyPressed(player, generation, tick, nanos, true);
        Assert.assertEquals(generation, e.getGeneration());
        Assert.assertEquals(tick, e.getServerTick());
        Assert.assertEquals(player, e.getPlayerUUID());
        Assert.assertEquals(nanos, e.getTimestampNanos());

        // 顺带验证一个非平凡子类（带自有字段）也保留父类字段
        ModeSwitched m = new ModeSwitched(player, generation, tick, nanos, ChainMode.CHAIN, ChainSubMode.CHAIN_BASE);
        Assert.assertEquals(generation, m.getGeneration());
        Assert.assertEquals(tick, m.getServerTick());
        Assert.assertEquals(player, m.getPlayerUUID());
        Assert.assertEquals(nanos, m.getTimestampNanos());
    }

    /** 清理事件保留明确标记，默认构造路径保持温和清理。 */
    @Test
    public void lifecycleCleanupForcedAndRemoveSlotPreserved() {
        UUID player = UUID.randomUUID();
        // 全参：forced=true + removeSlot=true
        LifecycleCleanup full = new LifecycleCleanup(player, 3, 42L, 999L, "test", true, true);
        Assert.assertTrue("forced 应原样返回", full.isForced());
        Assert.assertTrue("removeSlot 应原样返回", full.isRemoveSlot());
        Assert.assertEquals("test", full.getReason());

        // 兼容 5 参构造器：默认 forced=false + removeSlot=false
        LifecycleCleanup compat = new LifecycleCleanup(player, 3, 42L, 999L, "compat");
        Assert.assertFalse("兼容构造器 forced 默认 false", compat.isForced());
        Assert.assertFalse("兼容构造器 removeSlot 默认 false", compat.isRemoveSlot());
    }

}
