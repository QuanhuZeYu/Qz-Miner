package club.heiqi.qz_miner.mixins.late;

import club.heiqi.qz_miner.MyMod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** 匠魂在 onBlockStartBreak 内直接生成熔炼产物，跳过了 Forge 的 HarvestDropsEvent。 */
@Pseudo
@Mixin(targets = "tconstruct.tools.TActiveOmniMod", remap = false)
public abstract class MixinTConstructAutoSmelt {

    @WrapOperation(
        method = "autoSmelt(Ltconstruct/library/tools/ToolCore;Lnet/minecraft/nbt/NBTTagCompound;"
            + "Lnet/minecraft/item/ItemStack;IIILnet/minecraft/entity/EntityLivingBase;)Z",
        // 仅包装物品生成，后续经验球仍由匠魂发放。其他版本缺少该调用时沿用原路径。
        at = @At(value = "INVOKE", ordinal = 0, remap = true,
            target = "Lnet/minecraft/world/World;spawnEntityInWorld(Lnet/minecraft/entity/Entity;)Z"),
        require = 0,
        remap = false)
    private boolean qzMiner$captureAutoSmeltDrop(World world, Entity entity, Operation<Boolean> original,
            @Local(argsOnly = true) EntityLivingBase harvester, @Local Block block,
            @Local(ordinal = 3) int metadata) {
        // 此时世界里已经是空气。匠魂的前三个 int 是坐标，第四个是移除前读到的 metadata。
        if (entity instanceof EntityItem && harvester instanceof EntityPlayerMP && MyMod.chainDropCollector != null
            && MyMod.chainDropCollector.collectDirectDrop((EntityPlayerMP) harvester, world, block, metadata,
                ((EntityItem) entity).getEntityItem())) {
            return true;
        }
        return original.call(world, entity);
    }
}
