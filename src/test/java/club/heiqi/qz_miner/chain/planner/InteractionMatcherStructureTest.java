package club.heiqi.qz_miner.chain.planner;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.testsupport.JavaSourceSlices;
import net.minecraft.block.Block;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

/** 验证交互 matcher 的纯值字段与世界资源边界，规则结果由行为用例覆盖。 */
public class InteractionMatcherStructureTest {

    private static final String LIQUID_PATH =
            "src/main/java/club/heiqi/qz_miner/chain/planner/LiquidSourceBlockMatcher.java";

    /** 未成熟作物 matcher 不持有 live 世界或 TileEntity。 */
    @Test
    public void immatureMatcherKeepsNoLiveState() {
        assertNoLiveStateFields(ImmatureCropBlockMatcher.class);
    }

    /** 液体 matcher 只冻结 fluid identity/source，保持世界资源与排液边界。 */
    @Test
    public void liquidMatcherStoresOnlyFrozenIdentity() {
        String source = JavaSourceSlices.stripped(LIQUID_PATH);

        // 冻结字段清单（反射，与字段名无关）：只允许「纯值身份 + seed 可用性」两类字段。
        Set<Class<?>> fieldTypes = new LinkedHashSet<Class<?>>();
        for (Field field : LiquidSourceBlockMatcher.class.getDeclaredFields()) {
            fieldTypes.add(field.getType());
        }
        Assert.assertEquals("matcher 只允许冻结纯值字段（String 身份 + boolean 可用性）",
                new LinkedHashSet<Class<?>>(Arrays.<Class<?>>asList(String.class, boolean.class)), fieldTypes);

        // 类级边界清单：液体 matcher 不得读 TileEntity、不得排液改世界（去注释后扫描，避免注释/字面量误命中）。
        JavaSourceSlices.assertAbsent(source, "getTileEntity(", "matcher 不得读 TileEntity");
        JavaSourceSlices.assertAbsent(source, ".drain(", "matcher 不得排液改世界");

        assertNoLiveStateFields(LiquidSourceBlockMatcher.class);

        for (Field field : LiquidSourceBlockMatcher.class.getDeclaredFields()) {
            Assert.assertFalse("matcher 不得保留 seed Block", Block.class.isAssignableFrom(field.getType()));
        }
        for (Constructor<?> constructor : LiquidSourceBlockMatcher.class.getDeclaredConstructors()) {
            for (Class<?> parameterType : constructor.getParameterTypes()) {
                Assert.assertFalse("matcher 构造器不得接收 live World",
                        World.class.isAssignableFrom(parameterType));
                Assert.assertFalse("matcher 构造器不得接收 live TileEntity",
                        TileEntity.class.isAssignableFrom(parameterType));
            }
        }
    }

    private static void assertNoLiveStateFields(Class<?> matcherType) {
        for (Field field : matcherType.getDeclaredFields()) {
            Class<?> fieldType = field.getType();
            Assert.assertFalse("matcher 不得持有 World", World.class.isAssignableFrom(fieldType));
            Assert.assertFalse("matcher 不得持有 TileEntity", TileEntity.class.isAssignableFrom(fieldType));
        }
    }
}
