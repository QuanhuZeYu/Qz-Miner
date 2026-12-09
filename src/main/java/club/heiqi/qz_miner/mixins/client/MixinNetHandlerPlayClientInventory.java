package club.heiqi.qz_miner.mixins.client;

import club.heiqi.qz_miner.ClientProxy;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.gui.inventory.GuiContainerCreative;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.network.play.server.S2FPacketSetSlot;
import net.minecraft.network.play.server.S30PacketWindowItems;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 按实际同步的玩家主库存槽归并通知，工具身份与能力比较留在预览状态中。 */
@Mixin(NetHandlerPlayClient.class)
public abstract class MixinNetHandlerPlayClientInventory {

    @Inject(method = "handleSetSlot", at = @At("TAIL"))
    private void qzMiner$afterSetSlot(S2FPacketSetSlot packet, CallbackInfo callback) {
        EntityClientPlayerMP player = qzMiner$currentPlayer();
        if (player == null) {
            return;
        }
        int windowId = packet.func_149175_c();
        if (windowId == -1) {
            return;
        }
        int slotIndex = packet.func_149173_d();
        Container container;
        if (windowId == 0 && slotIndex >= 36 && slotIndex < 45) {
            // 原版即使打开其它容器，也接受 window=0 的快捷栏同步。
            container = player.inventoryContainer;
        } else if (windowId == player.openContainer.windowId) {
            Minecraft minecraft = Minecraft.getMinecraft();
            if (windowId == 0 && minecraft.currentScreen instanceof GuiContainerCreative
                    && ((GuiContainerCreative) minecraft.currentScreen).func_147056_g()
                    != CreativeTabs.tabInventory.getTabIndex()) {
                return;
            }
            container = player.openContainer;
        } else {
            return;
        }
        Slot slot = qzMiner$slot(container, slotIndex);
        long mask = qzMiner$mainInventoryMask(player, slot);
        if (mask != 0L) {
            ClientProxy.chainPreviewController.onToolInventoryChanged(player, mask);
        }
    }

    @Inject(method = "handleWindowItems", at = @At("TAIL"))
    private void qzMiner$afterWindowItems(S30PacketWindowItems packet, CallbackInfo callback) {
        EntityClientPlayerMP player = qzMiner$currentPlayer();
        if (player == null) {
            return;
        }
        int windowId = packet.func_148911_c();
        Container container;
        if (windowId == 0) {
            container = player.inventoryContainer;
        } else if (windowId == player.openContainer.windowId) {
            container = player.openContainer;
        } else {
            return;
        }
        long synchronizedSlots = 0L;
        int limit = Math.min(packet.func_148910_d().length, container.inventorySlots.size());
        for (int index = 0; index < limit; index++) {
            Slot slot = container.getSlot(index);
            synchronizedSlots |= qzMiner$mainInventoryMask(player, slot);
        }
        if (synchronizedSlots != 0L) {
            ClientProxy.chainPreviewController.onToolInventoryChanged(player, synchronizedSlots);
        }
    }

    private EntityClientPlayerMP qzMiner$currentPlayer() {
        EntityClientPlayerMP player = Minecraft.getMinecraft().thePlayer;
        return player != null && player.sendQueue == (Object) this
                && ClientProxy.chainPreviewController != null ? player : null;
    }

    private static Slot qzMiner$slot(Container container, int index) {
        return container != null && index >= 0 && index < container.inventorySlots.size()
                ? container.getSlot(index) : null;
    }

    private static long qzMiner$mainInventoryMask(EntityClientPlayerMP player, Slot slot) {
        if (slot == null || slot.inventory != player.inventory) {
            return 0L;
        }
        int index = slot.getSlotIndex();
        return index >= 0 && index < 36 && index < player.inventory.mainInventory.length ? 1L << index : 0L;
    }
}
