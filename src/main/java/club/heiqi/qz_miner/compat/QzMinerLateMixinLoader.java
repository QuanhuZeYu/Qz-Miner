package club.heiqi.qz_miner.compat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.gtnewhorizon.gtnhmixins.ILateMixinLoader;
import com.gtnewhorizon.gtnhmixins.LateMixin;

/** 等 FML 加入普通模组 JAR 后，再按实际加载的模组接入掉落逻辑。 */
@LateMixin
public final class QzMinerLateMixinLoader implements ILateMixinLoader {
    @Override
    public String getMixinConfig() {
        return "mixins.qz_miner.late.json";
    }

    @Override
    public List<String> getMixins(Set<String> loadedMods) {
        List<String> mixins = new ArrayList<>();
        if (loadedMods.contains("gregtech")) {
            mixins.add("MixinGTSmallOreClassic");
        }
        if (loadedMods.contains("TConstruct")) {
            mixins.add("MixinTConstructAutoSmelt");
        }
        return mixins;
    }
}
