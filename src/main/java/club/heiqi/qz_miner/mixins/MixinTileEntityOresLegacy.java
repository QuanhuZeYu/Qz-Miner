package club.heiqi.qz_miner.mixins;

import club.heiqi.qz_miner.compat.FortuneCompatHelper;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.lib.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** 调整旧版 GT 普通矿时运上限。 */
@Pseudo
@Mixin(targets = "gregtech.common.blocks.TileEntityOres", remap = false)
public abstract class MixinTileEntityOresLegacy {
    @ModifyExpressionValue(
        method = "getDrops(Lnet/minecraft/block/Block;I)Ljava/util/ArrayList;",
        at = @At(value = "FIELD", opcode = Opcodes.GETFIELD, target = "Lgregtech/common/blocks/TileEntityOres;mNatural:Z"),
        require = 1)
    private boolean qzMiner$treatPlacedOreAsNatural(boolean natural) {
        return FortuneCompatHelper.shouldTreatOreAsNatural(natural);
    }

    @ModifyConstant(
        method = "getDrops(Lnet/minecraft/block/Block;I)Ljava/util/ArrayList;",
        constant = @Constant(intValue = 3, ordinal = 0),
        require = 1)
    private int qzMiner$fortuneLimit(int original) {
        return FortuneCompatHelper.fortuneLimit(original);
    }
}
