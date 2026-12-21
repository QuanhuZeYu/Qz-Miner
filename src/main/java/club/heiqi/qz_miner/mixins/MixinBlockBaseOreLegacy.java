package club.heiqi.qz_miner.mixins;

import club.heiqi.qz_miner.compat.FortuneCompatHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** 调整旧版 GT++ 普通矿时运上限。 */
@Pseudo
@Mixin(targets = "gtPlusPlus.core.block.base.BlockBaseOre", remap = false)
public abstract class MixinBlockBaseOreLegacy {
    @ModifyConstant(
        method = "getDrops(Lnet/minecraft/world/World;IIIII)Ljava/util/ArrayList;",
        constant = @Constant(intValue = 3, ordinal = 0),
        require = 1)
    private int qzMiner$fortuneLimit(int original) {
        return FortuneCompatHelper.fortuneLimit(original);
    }
}
