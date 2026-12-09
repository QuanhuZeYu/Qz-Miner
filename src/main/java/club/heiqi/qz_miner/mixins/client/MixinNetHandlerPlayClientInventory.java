package club.heiqi.qz_miner.mixins.client;

import club.heiqi.qz_miner.ClientProxy;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.network.play.server.S2FPacketSetSlot;
import net.minecraft.network.play.server.S30PacketWindowItems;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 合并服务端库存变化信号，避免预览逐 tick 全量扫描工具池。 */
@Mixin(NetHandlerPlayClient.class)
public abstract class MixinNetHandlerPlayClientInventory {

    @Inject(method = "handleSetSlot", at = @At("TAIL"))
    private void qzMiner$afterSetSlot(S2FPacketSetSlot packet, CallbackInfo callback) {
        qzMiner$invalidateTools();
    }

    @Inject(method = "handleWindowItems", at = @At("TAIL"))
    private void qzMiner$afterWindowItems(S30PacketWindowItems packet, CallbackInfo callback) {
        qzMiner$invalidateTools();
    }

    private static void qzMiner$invalidateTools() {
        if (ClientProxy.chainPreviewController != null) {
            ClientProxy.chainPreviewController.onToolInventoryChanged();
        }
    }
}
