package club.heiqi.qz_miner.network;

import java.util.Map;
import java.util.WeakHashMap;

import club.heiqi.qz_miner.MyMod;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;
import net.minecraft.network.INetHandler;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.network.NetworkManager;

/** 只认真实对端 REGISTER；本机 channel 存在和 Mod 版本均不替代远端能力。 */
public final class BusinessNetworkGate {
    public static final String CHANNEL = "qz_miner_v2";
    private static final BusinessNetworkGate INSTANCE = new BusinessNetworkGate();
    private static final Map<NetworkManager, Boolean> PEERS = new WeakHashMap<NetworkManager, Boolean>();
    private static boolean registered;
    private int expiryTicks;

    private BusinessNetworkGate() {}

    public static synchronized void register() {
        if (!registered) {
            FMLCommonHandler.instance().bus().register(INSTANCE);
            registered = true;
        }
    }

    public static synchronized boolean allows(NetworkManager manager) {
        return manager != null && Boolean.TRUE.equals(PEERS.get(manager));
    }

    public static boolean allows(INetHandler handler) {
        return handler instanceof NetHandlerPlayServer
                && allows(((NetHandlerPlayServer) handler).netManager);
    }

    @SubscribeEvent
    public void onRegistration(FMLNetworkEvent.CustomPacketRegistrationEvent<?> event) {
        if (event == null || !event.registrations.contains(CHANNEL)) {
            return;
        }
        boolean available;
        if ("REGISTER".equals(event.operation)) {
            available = true;
        } else if ("UNREGISTER".equals(event.operation)) {
            available = false;
        } else {
            return;
        }
        synchronized (BusinessNetworkGate.class) {
            Boolean previous = PEERS.put(event.manager, Boolean.valueOf(available));
            if (previous != null && previous.booleanValue() == available) {
                return;
            }
        }
        MyMod.proxy.onBusinessChannelChanged(event.manager, available);
        if (!available) {
            TargetRulesRequestAssembler.remove(event.manager);
        }
    }

    @SubscribeEvent
    public void onClientDisconnected(FMLNetworkEvent.ClientDisconnectionFromServerEvent event) {
        forget(event.manager);
    }

    @SubscribeEvent
    public void onServerDisconnected(FMLNetworkEvent.ServerDisconnectionFromClientEvent event) {
        forget(event.manager);
    }

    private static void forget(NetworkManager manager) {
        synchronized (BusinessNetworkGate.class) {
            PEERS.remove(manager);
        }
        TargetRulesRequestAssembler.remove(manager);
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END && ++expiryTicks >= 20) {
            expiryTicks = 0;
            TargetRulesRequestAssembler.expire();
        }
    }
}
