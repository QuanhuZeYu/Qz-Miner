package club.heiqi.qz_miner.mixins;

import club.heiqi.qz_miner.compat.FortuneCompatHelper;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.lib.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * 调整 GT 普通矿时运限制。
 */
@Pseudo
@Mixin(targets = "gregtech.common.ores.GTOreAdapter", remap = false)
public abstract class MixinGTOreAdapter {

    /**
     * 允许放置的 GT 矿也参与时运判断。
     *
     * @param original 上游自然矿标记
     * @return 是否视为自然矿
     */
    @ModifyExpressionValue(
        method = "getOreDrops(Ljava/util/Random;Lgregtech/common/ores/OreInfo;ZI)Ljava/util/ArrayList;",
        at = @At(value = "FIELD", opcode = Opcodes.GETFIELD, target = "Lgregtech/common/ores/OreInfo;isNatural:Z"),
        require = 1)
    private boolean qzMiner$allowPlacedOreFortune(boolean original) {
        return FortuneCompatHelper.shouldTreatOreAsNatural(original);
    }

    @ModifyConstant(
        method = "getBigOreDrops(Ljava/util/Random;Lgregtech/common/GTProxy$OreDropSystem;Lgregtech/common/ores/OreInfo;I)Ljava/util/ArrayList;",
        constant = @Constant(intValue = 3, ordinal = 0),
        require = 1)
    private int qzMiner$fortuneLimit(int original) {
        return FortuneCompatHelper.fortuneLimit(original);
    }
}
