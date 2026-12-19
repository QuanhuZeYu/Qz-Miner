package club.heiqi.qz_miner.chain.state;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import net.minecraft.item.ItemStack;

/**
 * 玩家级掉落缓冲。
 *
 * 独立持有待交付资产，单次会话清理后继续保留。
 */
public final class ChainPlayerDropBuffer {

    public enum Delivery {
        COMPLETE,
        DEFERRED,
        REJECTED
    }

    private List<ItemStack> pendingDrops = new ArrayList<>();
    private int releasingStacks;
    private Integer fallbackDimension;
    private double fallbackX;
    private double fallbackY;
    private double fallbackZ;

    /**
     * 合并一组掉落到缓冲区。
     *
     * @param drops 掉落列表
     */
    public synchronized void addAll(List<ItemStack> drops) {
        if (drops == null || drops.isEmpty()) {
            return;
        }

        for (ItemStack drop : drops) {
            add(drop);
        }
    }

    /**
     * 合并单个掉落到缓冲区。
     *
     * @param drop 掉落物
     */
    public synchronized void add(ItemStack drop) {
        if (drop == null || drop.stackSize <= 0) {
            return;
        }

        for (ItemStack existing : pendingDrops) {
            if (existing.stackSize <= Integer.MAX_VALUE - drop.stackSize
                && existing.isItemEqual(drop)
                && ItemStack.areItemStackTagsEqual(existing, drop)) {
                existing.stackSize += drop.stackSize;
                return;
            }
        }

        pendingDrops.add(drop.copy());
    }

    /**
     * 逐栈交付当前批次。宿主回调可同步触发其他收获或玩家清理，期间保留资产归属并隔离新掉落。
     *
     * @param spawn 接受本次实体持有的独立物品栈，返回 true 表示已交付
     * @param hasTimeLeft 一栈入世后再检查本刻预算，已开始的实体生成不可中断
     * @return 当前批次完成、预算延期或宿主拒绝
     */
    public Delivery releaseTo(Predicate<ItemStack> spawn, BooleanSupplier hasTimeLeft) {
        List<ItemStack> batch;
        synchronized (this) {
            if (releasingStacks != 0 || pendingDrops.isEmpty()) {
                return Delivery.REJECTED;
            }
            batch = drain();
            releasingStacks = batch.size();
        }

        int index = 0;
        boolean progressed = false;
        try {
            for (; index < batch.size(); index++) {
                ItemStack remaining = batch.get(index);
                int limit = stackLimit(remaining);
                while (remaining.stackSize > 0) {
                    // 首栈由服务端调度器放行，后续每栈在生成前核对共享预算。
                    if (progressed && !hasTimeLeft.getAsBoolean()) {
                        return Delivery.DEFERRED;
                    }
                    int amount = Math.min(remaining.stackSize, limit);
                    ItemStack part = remaining.copy();
                    part.stackSize = amount;
                    // Forge 回调可以修改实体中的物品栈。只按交付前的数量扣减。
                    if (!spawn.test(part)) {
                        return Delivery.REJECTED;
                    }
                    remaining.stackSize -= amount;
                    progressed = true;
                }
            }
            return Delivery.COMPLETE;
        } finally {
            finishBatch(batch, index);
        }
    }

    private synchronized void finishBatch(List<ItemStack> batch, int index) {
        releasingStacks = 0;
        if (index == batch.size()) {
            return;
        }
        // 同步回调刚收集的掉落排在未交付的旧批次之后。
        if (index > 0) {
            batch.subList(0, index).clear();
        }
        if (!pendingDrops.isEmpty()) {
            batch.addAll(pendingDrops);
        }
        pendingDrops = batch;
    }

    private static int stackLimit(ItemStack stack) {
        // 1.7.10 的物品 NBT 用有符号 byte 写 Count，模组放宽堆叠上限也不能超出该范围。
        return stack.stackSize == 1 || !stack.isStackable()
            ? 1 : Math.max(1, Math.min(Byte.MAX_VALUE, stack.getMaxStackSize()));
    }

    /**
     * 取出当前所有待释放掉落并清空缓冲区。
     *
     * @return 掉落快照
     */
    public synchronized List<ItemStack> drain() {
        List<ItemStack> batch = pendingDrops;
        pendingDrops = new ArrayList<>();
        return batch;
    }

    /**
     * 返回当前缓冲区中的掉落数量。
     *
     * @return 掉落栈数量
     */
    public synchronized int size() {
        return releasingStacks + pendingDrops.size();
    }

    /**
     * 记录玩家不可用时的兜底释放坐标。
     *
     * @param dimension 维度 ID
     * @param x X 坐标
     * @param y Y 坐标
     * @param z Z 坐标
     */
    public synchronized void rememberFallbackTarget(int dimension, double x, double y, double z) {
        this.fallbackDimension = Integer.valueOf(dimension);
        this.fallbackX = x;
        this.fallbackY = y;
        this.fallbackZ = z;
    }

    /**
     * 获取当前记录的兜底释放坐标。
     *
     * @return 兜底释放坐标，如果不存在则返回 null
     */
    public synchronized FallbackTarget getFallbackTarget() {
        if (fallbackDimension == null) {
            return null;
        }
        return new FallbackTarget(fallbackDimension.intValue(), fallbackX, fallbackY, fallbackZ);
    }

    /**
     * 判断缓冲区是否为空。
     *
     * @return 是否为空
     */
    public synchronized boolean isEmpty() {
        return releasingStacks == 0 && pendingDrops.isEmpty();
    }

    /**
     * 清空缓冲区。
     */
    public synchronized void clear() {
        pendingDrops.clear();
    }

    /**
     * 玩家掉落兜底释放坐标快照。
     */
    public static final class FallbackTarget {
        private final int dimension;
        private final double x;
        private final double y;
        private final double z;

        private FallbackTarget(int dimension, double x, double y, double z) {
            this.dimension = dimension;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        public int getDimension() {
            return dimension;
        }

        public double getX() {
            return x;
        }

        public double getY() {
            return y;
        }

        public double getZ() {
            return z;
        }
    }
}
