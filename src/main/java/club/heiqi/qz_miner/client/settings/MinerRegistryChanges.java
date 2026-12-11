package club.heiqi.qz_miner.client.settings;

import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.client.ClientMainThreadDispatcher;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.oredict.OreDictionary.OreRegisterEvent;

/** 客户端目录只消费真实注册变化；不轮询或修改注册表。 */
public final class MinerRegistryChanges {
    private static final MinerRegistryChanges INSTANCE = new MinerRegistryChanges();
    private static final AtomicLong REVISION = new AtomicLong();
    private static final CopyOnWriteArrayList<Runnable> LISTENERS = new CopyOnWriteArrayList<Runnable>();
    private static boolean registered;

    private MinerRegistryChanges() {
    }

    public static void register() {
        if (!registered) {
            registered = true;
            MinecraftForge.EVENT_BUS.register(INSTANCE);
        }
    }

    public static long revision() {
        return REVISION.get();
    }

    /** 订阅归选择器挂载；通知在客户端主线程读取当前订阅。 */
    public static AutoCloseable observe(Runnable listener) {
        Objects.requireNonNull(listener, "listener");
        LISTENERS.add(listener);
        return () -> LISTENERS.remove(listener);
    }

    /** FML 生命周期由 ClientProxy 正式转发，不注册进 Forge EventBus。 */
    public static void remapped() {
        changed();
    }

    @SubscribeEvent
    public void oreRegistered(OreRegisterEvent event) {
        changed();
    }

    private static void changed() {
        REVISION.incrementAndGet();
        if (!LISTENERS.isEmpty()) {
            ClientMainThreadDispatcher.run(() -> {
                for (Runnable listener : LISTENERS) {
                    try {
                        listener.run();
                    } catch (RuntimeException failure) {
                        // GUI 收尾失败不能中断真实注册动作或其他页面的换代通知。
                        MyMod.LOG.warn("注册表变化后无法结束对象选择会话", failure);
                    }
                }
            });
        }
    }
}
