package club.heiqi.qz_miner.network;

import java.lang.reflect.Field;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

/** 已发布的 wire 编号保持原值；允许新增编号，所有编号必须唯一。 */
public class NetworkDiscriminatorRegressionTest {

    @Test
    public void publishedDiscriminatorsKeepTheirNumbersAndAllNumbersAreUnique() throws Exception {
        Map<String, Integer> constants = discriminatorConstants();
        Assert.assertEquals(Integer.valueOf(0), constants.get("DISCRIMINATOR_KEY_STATE"));
        Assert.assertEquals(Integer.valueOf(1), constants.get("DISCRIMINATOR_CHAIN_MODE_SWITCH"));
        Assert.assertEquals(Integer.valueOf(2), constants.get("DISCRIMINATOR_CHAIN_SUB_MODE_SWITCH"));
        Assert.assertEquals(Integer.valueOf(3), constants.get("DISCRIMINATOR_CHAIN_CONFIG_REQUEST"));
        Assert.assertEquals(Integer.valueOf(4), constants.get("DISCRIMINATOR_OBJECT_GROUP_CONFIG_REQUEST"));
        Assert.assertEquals(Integer.valueOf(5), constants.get("DISCRIMINATOR_LOOTGAMES_PREVIEW_REQUEST"));
        Assert.assertEquals(Integer.valueOf(6), constants.get("DISCRIMINATOR_LOOTGAMES_PREVIEW_RESPONSE"));
        Assert.assertEquals(Integer.valueOf(7), constants.get("DISCRIMINATOR_CHAIN_PHASE_SNAPSHOT"));
        Assert.assertEquals(Integer.valueOf(8), constants.get("DISCRIMINATOR_CHAIN_CONFIG_SYNC"));
        Assert.assertEquals(Integer.valueOf(9), constants.get("DISCRIMINATOR_OBJECT_GROUP_CONFIG_SYNC"));
        Assert.assertEquals(Integer.valueOf(10), constants.get("DISCRIMINATOR_AUTO_TOOL_ROUND_START"));
        Assert.assertEquals(Integer.valueOf(11), constants.get("DISCRIMINATOR_AUTO_TOOL_INTENT"));
        Assert.assertEquals(Integer.valueOf(12), constants.get("DISCRIMINATOR_AUTO_TOOL_ROUND_RESULT"));
        Assert.assertEquals(Integer.valueOf(13), constants.get("DISCRIMINATOR_AUTO_TOOL_ACTION_RESULT"));
        Assert.assertEquals(Integer.valueOf(14), constants.get("DISCRIMINATOR_AUTO_TOOL_ROUND_PHASE"));
        Assert.assertEquals(Integer.valueOf(15), constants.get("DISCRIMINATOR_CUBOID_SELECTION_REQUEST"));
        Assert.assertEquals(Integer.valueOf(16), constants.get("DISCRIMINATOR_CUBOID_SELECTION_SYNC"));
        Set<Integer> ids = new HashSet<Integer>();
        for (Map.Entry<String, Integer> entry : constants.entrySet()) {
            Assert.assertTrue(entry.getKey() + " 的 wire 编号重复：" + entry.getValue(),
                    ids.add(entry.getValue()));
        }
    }

    private static Map<String, Integer> discriminatorConstants() throws Exception {
        Map<String, Integer> constants = new LinkedHashMap<String, Integer>();
        for (Field field : NetworkMain.class.getDeclaredFields()) {
            if (!field.getName().startsWith("DISCRIMINATOR_") || field.getType() != int.class) {
                continue;
            }
            field.setAccessible(true);
            constants.put(field.getName(), Integer.valueOf(field.getInt(null)));
        }
        return constants;
    }
}
