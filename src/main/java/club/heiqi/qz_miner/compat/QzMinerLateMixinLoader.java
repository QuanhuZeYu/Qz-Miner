package club.heiqi.qz_miner.compat;

import java.util.Collections;
import java.util.List;
import java.util.Set;

import com.gtnewhorizon.gtnhmixins.ILateMixinLoader;
import com.gtnewhorizon.gtnhmixins.LateMixin;

/** 早期 GT 是普通模组。等 FML 加入各模组 JAR 后，再由能力插件核对实际掉落入口。 */
@LateMixin
public final class QzMinerLateMixinLoader implements ILateMixinLoader {
    @Override
    public String getMixinConfig() {
        return "mixins.qz_miner.late.json";
    }

    @Override
    public List<String> getMixins(Set<String> loadedMods) {
        if (!loadedMods.contains("gregtech")) return Collections.emptyList();
        return Collections.singletonList("MixinGTSmallOreClassic");
    }
}
