package club.heiqi.qz_miner.compat;

import java.lang.reflect.Field;

import club.heiqi.qz_miner.Config;
import club.heiqi.qz_miner.compat.adapter.ReflectiveMemberSupport;

/**
 * 矿石时运兼容逻辑工具。
 */
public final class FortuneCompatHelper {

    private FortuneCompatHelper() {}

    /**
     * 根据配置判断当前矿石是否应按自然矿处理。
     *
     * @param natural 原始自然矿标记
     * @return 是否允许参与自然矿限定逻辑
     */
    public static boolean shouldTreatOreAsNatural(boolean natural) {
        return natural || Config.enableFortuneForPlacedOre;
    }

    /**
     * 在不静态链接可选矿石类型的前提下读取自然矿标记。
     *
     * @param oreInfo 上游矿石信息对象
     * @return 是否视为自然矿
     */
    public static boolean shouldTreatOreAsNatural(Object oreInfo) {
        if (oreInfo == null) return Config.enableFortuneForPlacedOre;
        Field field = ReflectiveMemberSupport.findFieldInHierarchy(oreInfo.getClass(), "isNatural");
        if (field == null) {
            field = ReflectiveMemberSupport.findFieldInHierarchy(oreInfo.getClass(), "mNatural");
        }
        try {
            return shouldTreatOreAsNatural(field != null && field.getBoolean(oreInfo));
        } catch (IllegalAccessException | IllegalArgumentException | LinkageError ignored) {
            return Config.enableFortuneForPlacedOre;
        }
    }

    /** 仅改变时运比较阈值，保留上游的时运参数、写回值和掉落算法。 */
    public static int fortuneLimit(int original) {
        return Config.enableUnlimitedOreFortune ? Integer.MAX_VALUE : original;
    }
}
