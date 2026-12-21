package club.heiqi.qz_miner.mixins.late;

import club.heiqi.qz_miner.compat.FortuneCompatHelper;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.lib.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** 早期 GT 只对小矿执行自然矿判定，保留其原有掉落算法。 */
@Pseudo
@Mixin(targets = "gregtech.common.blocks.GT_TileEntity_Ores", remap = false)
public abstract class MixinGTSmallOreClassic {
    @ModifyExpressionValue(
        method = "getDrops(Lnet/minecraft/block/Block;I)Ljava/util/ArrayList;",
        at = @At(value = "FIELD", opcode = Opcodes.GETFIELD, target = "Lgregtech/common/blocks/GT_TileEntity_Ores;mNatural:Z"),
        require = 1)
    private boolean qzMiner$treatPlacedOreAsNatural(boolean natural) {
        return FortuneCompatHelper.shouldTreatOreAsNatural(natural);
    }
}
