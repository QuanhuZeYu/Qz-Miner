package club.heiqi.qz_miner.client.settings;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

/** 只读 GT 已注册工具键；不调用扫描整个 short 空间的 getSubItems，也不注册矿辞或工具。 */
final class ReflectiveGtToolCatalogAdapter {

    private ReflectiveGtToolCatalogAdapter() {
    }

    /** 非 GT 工具返回 null；识别但能力不完整时返回空列表，由目录保留通配与手填。 */
    static List<ItemStack> snapshots(Item item) {
        Class<?> type = toolType(item.getClass());
        if (type == null) {
            return null;
        }
        try {
            Field toolStats = type.getField("mToolStats");
            Object value = toolStats.get(item);
            if (!(value instanceof Map<?, ?>)) {
                return Collections.emptyList();
            }
            TreeSet<Integer> subtypes = new TreeSet<Integer>();
            for (Object key : ((Map<?, ?>) value).keySet()) {
                if (key instanceof Number) {
                    int subtype = ((Number) key).intValue();
                    if (subtype >= 0) {
                        subtypes.add(Integer.valueOf(subtype));
                    }
                }
            }
            // 沿 GT 自身的只读样本工厂创建独立 NBT，材质只影响图像，不进入 selector 身份。
            Class<?> materials = Class.forName("gregtech.api.enums.Materials", false, type.getClassLoader());
            Object material = materials.getField("Neutronium").get(null);
            Method factory = type.getMethod("getToolWithStats", int.class, int.class, materials, materials,
                    long[].class);
            List<ItemStack> snapshots = new ArrayList<ItemStack>(subtypes.size());
            for (Integer subtype : subtypes) {
                Object stack = factory.invoke(item, subtype.intValue(), 1, material, material, null);
                if (stack instanceof ItemStack) {
                    snapshots.add((ItemStack) stack);
                }
            }
            return snapshots;
        } catch (ReflectiveOperationException failure) {
            return Collections.emptyList();
        } catch (RuntimeException failure) {
            return Collections.emptyList();
        } catch (LinkageError failure) {
            return Collections.emptyList();
        }
    }

    private static Class<?> toolType(Class<?> runtimeType) {
        for (Class<?> current = runtimeType; current != null; current = current.getSuperclass()) {
            String name = current.getName();
            if ("gregtech.api.items.MetaGeneratedTool".equals(name)
                    || "gregtech.api.items.GT_MetaGenerated_Tool".equals(name)) {
                return current;
            }
        }
        return null;
    }
}
