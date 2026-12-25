package club.heiqi.qz_miner.mixins.early;

import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.chain.executor.ChainDropCollector;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.server.management.ItemInWorldManager;
import net.minecraftforge.common.util.FakePlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Forge 允许工具在正常收获前自行处理首块，范围工具还会同步处理邻块。 */
@Mixin(ItemInWorldManager.class)
public abstract class MixinItemInWorldManager {

    @WrapOperation(
        method = "tryHarvestBlock(III)Z",
        at = @At(value = "INVOKE", remap = false,
            target = "Lnet/minecraft/item/Item;onBlockStartBreak(Lnet/minecraft/item/ItemStack;IIILnet/minecraft/entity/player/EntityPlayer;)Z"),
        require = 0)
    private boolean qzMiner$startSeedBreak(Item item, ItemStack stack, int x, int y, int z, EntityPlayer player,
            Operation<Boolean> original) {
        ChainDropCollector collector = MyMod.chainDropCollector;
        if (collector == null || MyMod.chainStateService == null || collector.isHarvesting(player)
            || !(player instanceof EntityPlayerMP) || player instanceof FakePlayer) {
            return original.call(item, stack, x, y, z, player);
        }
        return collector.startSeedBreak((EntityPlayerMP) player, () -> original.call(item, stack, x, y, z, player));
    }
}
