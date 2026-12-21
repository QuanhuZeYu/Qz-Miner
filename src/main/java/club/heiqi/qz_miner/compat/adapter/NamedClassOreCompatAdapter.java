package club.heiqi.qz_miner.compat.adapter;

import club.heiqi.qz_miner.MyMod;
import net.minecraft.block.Block;
import net.minecraft.tileentity.TileEntity;

/**
 * 通过可选类名判定矿石的适配器。
 */
public final class NamedClassOreCompatAdapter implements OreCompatAdapter {

    private final Class<?> blockType;
    private final Class<?> tileEntityType;

    /**
     * 创建按类名判定的矿石适配器。
     *
     * @param blockClassName 矿石方块类名
     * @param tileEntityClassName 矿石 TileEntity 类名
     */
    public NamedClassOreCompatAdapter(String blockClassName, String tileEntityClassName) {
        this.blockType = ClassNameCompatSupport.resolveClass(blockClassName, NamedClassOreCompatAdapter::unavailable);
        this.tileEntityType = ClassNameCompatSupport.resolveClass(tileEntityClassName, NamedClassOreCompatAdapter::unavailable);
    }

    private static void unavailable(String className, Throwable cause) {
        MyMod.LOG.warn("[Compat][Ore] 无法加载矿石类型 " + className, cause);
    }

    @Override
    public boolean isAvailable() {
        return blockType != null || tileEntityType != null;
    }

    @Override
    public boolean isOreBlock(Block block, TileEntity tileEntity) {
        return ClassNameCompatSupport.isInstance(blockType, block)
            || ClassNameCompatSupport.isInstance(tileEntityType, tileEntity);
    }
}
