package club.heiqi.qz_miner.network;

import club.heiqi.qz_miner.MyMod;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;

/** 全部业务消息使用同一新代通道，发送端统一保护无 Mod 和旧通道对端。 */
public final class BusinessNetworkWrapper extends SimpleNetworkWrapper {
    public BusinessNetworkWrapper() {
        super(BusinessNetworkGate.CHANNEL);
    }

    @Override
    public void sendToServer(IMessage message) {
        if (MyMod.proxy.isBusinessNetworkReady()) {
            super.sendToServer(message);
        }
    }

    @Override
    public void sendTo(IMessage message, EntityPlayerMP player) {
        if (player != null && BusinessNetworkGate.allows(player.playerNetServerHandler)) {
            super.sendTo(message, player);
        }
    }

    @Override
    public void sendToAll(IMessage message) {
        sendMatching(message, null, null);
    }

    @Override
    public void sendToDimension(IMessage message, int dimensionId) {
        sendMatching(message, Integer.valueOf(dimensionId), null);
    }

    @Override
    public void sendToAllAround(IMessage message, NetworkRegistry.TargetPoint point) {
        if (point != null) {
            sendMatching(message, Integer.valueOf(point.dimension), point);
        }
    }

    private void sendMatching(IMessage message, Integer dimension, NetworkRegistry.TargetPoint point) {
        if (MyMod.playerManager == null) {
            return;
        }
        for (EntityPlayer value : MyMod.playerManager.getPlayers().values()) {
            if (!(value instanceof EntityPlayerMP) || (dimension != null && value.dimension != dimension.intValue())) {
                continue;
            }
            if (point != null && value.getDistanceSq(point.x, point.y, point.z) > point.range * point.range) {
                continue;
            }
            sendTo(message, (EntityPlayerMP) value);
        }
    }
}
