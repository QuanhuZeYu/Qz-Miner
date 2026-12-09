package club.heiqi.qz_miner.chain.client;

import java.util.Arrays;

import club.heiqi.qz_miner.toolswap.AutoToolUsabilityPolicy;
import club.heiqi.qz_miner.toolswap.MiningToolMode;
import club.heiqi.qz_miner.toolswap.MiningToolPolicy;
import club.heiqi.qz_miner.toolswap.ToolHarvestEligibility;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

/** 客户端主线程维护的预览工具语义；库存通知只核对同步槽，完整 NBT 仅冻结授权栈。 */
final class PreviewMiningToolState {

    private static final int MAIN_INVENTORY_SIZE = 36;
    private static final long ALL_SLOTS = (1L << MAIN_INVENTORY_SIZE) - 1L;

    private final PoolSlotState[] poolSlots = new PoolSlotState[MAIN_INVENTORY_SIZE];
    private InventoryPlayer observedInventory;
    private MiningToolPolicy observedPolicy;
    private Container observedContainer;
    private boolean observedGuiOpen;
    private boolean observedCreative;
    private ItemStack heldReference;
    private int heldSlot = -1;
    private StackState heldState;
    private long synchronizedSlots;
    private ItemStack synchronizedHeldReference;
    private int synchronizedHeldSlot = -1;

    void onInventorySync(EntityPlayer player, long synchronizedMask) {
        synchronizedSlots |= synchronizedMask & ALL_SLOTS;
        int selectedSlot = player.inventory.currentItem;
        if ((synchronizedMask & slotMask(selectedSlot)) != 0L) {
            synchronizedHeldReference = player.inventory.getCurrentItem();
            synchronizedHeldSlot = selectedSlot;
        }
    }

    /** 新 generation 冻结能力时同步本地库存基线，覆盖尚未收到回包的乐观操作。 */
    void captureBaseline(EntityPlayer player, MiningToolPolicy policy, boolean guiOpen) {
        synchronizedSlots |= ALL_SLOTS;
        refresh(player, policy, guiOpen);
    }

    /** 返回值只表达规划能力或手持边界变化，等值包可承接新引用而不换 generation。 */
    boolean refresh(EntityPlayer player, MiningToolPolicy acceptedPolicy, boolean guiOpen) {
        MiningToolPolicy policy = acceptedPolicy == null ? MiningToolPolicy.heldOnly() : acceptedPolicy;
        long synchronizedMask = synchronizedSlots;
        long dirty = synchronizedMask;
        synchronizedSlots = 0L;
        boolean reset = observedInventory != player.inventory || observedPolicy != policy
                && (observedPolicy == null || !observedPolicy.equals(policy));
        boolean changed = reset || observedCreative != player.capabilities.isCreativeMode;
        if (reset) {
            Arrays.fill(poolSlots, null);
            dirty = ALL_SLOTS;
        }
        if (observedContainer != player.openContainer || observedGuiOpen && !guiOpen) {
            // GUI 的本地乐观操作可能早于回包；关闭或切换容器时补采样一次。
            dirty = ALL_SLOTS;
        }

        int selectedSlot = player.inventory.currentItem;
        ItemStack held = player.inventory.getCurrentItem();
        long selectedMask = slotMask(selectedSlot);
        boolean heldSemanticsChanged = !StackState.matches(heldState, held);
        // 只承接包实际安装的引用；同 tick 包之后的手动替换仍保留引用边界。
        boolean heldReferenceChanged = heldReference != held
                && (synchronizedHeldSlot != selectedSlot || synchronizedHeldReference != held);
        synchronizedHeldReference = null;
        synchronizedHeldSlot = -1;
        changed |= heldSlot != selectedSlot || heldReferenceChanged || heldSemanticsChanged;
        if (reset || heldSemanticsChanged) {
            heldState = StackState.capture(held);
        }
        if (heldSlot != selectedSlot) {
            dirty |= slotMask(heldSlot) | selectedMask;
        }
        if (policy.mode() == MiningToolMode.TOOL_POOL) {
            int limit = Math.min(MAIN_INVENTORY_SIZE, player.inventory.mainInventory.length);
            while (dirty != 0L) {
                int slot = Long.numberOfTrailingZeros(dirty);
                dirty &= dirty - 1L;
                if (slot >= limit) {
                    continue;
                }
                ItemStack stack = player.inventory.mainInventory[slot];
                if (slot == selectedSlot) {
                    PoolSlotState previous = poolSlots[slot];
                    changed |= previous != null && previous.tool != null;
                    poolSlots[slot] = null;
                } else {
                    changed |= refreshPoolSlot(slot, stack, policy);
                }
            }
        }
        observedInventory = player.inventory;
        observedPolicy = policy;
        observedContainer = player.openContainer;
        observedGuiOpen = guiOpen;
        observedCreative = player.capabilities.isCreativeMode;
        heldReference = held;
        heldSlot = selectedSlot;
        return changed;
    }

    private boolean refreshPoolSlot(int slot, ItemStack stack, MiningToolPolicy policy) {
        PoolSlotState previous = poolSlots[slot];
        StackState previousTool = previous == null ? null : previous.tool;
        if (!PoolSlotState.matchesIdentity(previous, stack)) {
            // selector 只依赖 item、subtype 与矿辞；NBT 充电不触发无关槽的授权重算。
            boolean authorized = policy.allowsInventoryTool(ToolHarvestEligibility.snapshotIdentity(slot, stack));
            StackState nextTool = null;
            if (authorized) {
                nextTool = StackState.matches(previousTool, stack) ? previousTool : StackState.capture(stack);
            }
            poolSlots[slot] = PoolSlotState.isPresent(stack) ? new PoolSlotState(stack, nextTool) : null;
            return previousTool != nextTool;
        }
        if (previousTool != null && !StackState.matches(previousTool, stack)) {
            previous.tool = StackState.capture(stack);
            return true;
        }
        return false;
    }

    void clear() {
        if (observedInventory != null) {
            Arrays.fill(poolSlots, null);
        }
        observedInventory = null;
        observedPolicy = null;
        observedContainer = null;
        observedGuiOpen = false;
        observedCreative = false;
        heldReference = null;
        heldSlot = -1;
        heldState = null;
        synchronizedSlots = 0L;
        synchronizedHeldReference = null;
        synchronizedHeldSlot = -1;
    }

    private static long slotMask(int slot) {
        return slot >= 0 && slot < MAIN_INVENTORY_SIZE ? 1L << slot : 0L;
    }

    /** 未授权槽只保留 selector 输入，不复制与能力无关的 NBT。 */
    private static final class PoolSlotState {

        private final Item item;
        private final int damage;
        private final int subtype;
        private StackState tool;

        private PoolSlotState(ItemStack stack, StackState tool) {
            item = stack.getItem();
            damage = stack.getItemDamage();
            subtype = ToolHarvestEligibility.stableSubtype(stack);
            this.tool = tool;
        }

        private static boolean matchesIdentity(PoolSlotState previous, ItemStack stack) {
            boolean present = isPresent(stack);
            if (previous == null || !present) {
                return previous == null && !present;
            }
            return previous.item == stack.getItem() && previous.damage == stack.getItemDamage()
                    && previous.subtype == ToolHarvestEligibility.stableSubtype(stack);
        }

        private static boolean isPresent(ItemStack stack) {
            return stack != null && stack.stackSize > 0 && stack.getItem() != null;
        }
    }

    /** 普通耐久只比较储备边界；未知 NBT 字段可能改变 Mod 采掘能力，完整保留比较。 */
    private static final class StackState {

        private final Item item;
        private final int count;
        private final int damage;
        private final boolean usable;
        private final NBTTagCompound tag;

        private StackState(ItemStack stack) {
            item = stack.getItem();
            count = stack.stackSize;
            damage = semanticDamage(stack);
            usable = isUsable(stack);
            NBTTagCompound currentTag = stack.getTagCompound();
            tag = currentTag == null ? null : (NBTTagCompound) currentTag.copy();
        }

        private static StackState capture(ItemStack stack) {
            return stack == null ? null : new StackState(stack);
        }

        private static boolean matches(StackState previous, ItemStack stack) {
            if (previous == null || stack == null) {
                return previous == null && stack == null;
            }
            if (previous.item != stack.getItem() || previous.count != stack.stackSize
                    || previous.damage != semanticDamage(stack) || previous.usable != isUsable(stack)) {
                return false;
            }
            NBTTagCompound currentTag = stack.getTagCompound();
            return previous.tag == null ? currentTag == null : previous.tag.equals(currentTag);
        }

        private static int semanticDamage(ItemStack stack) {
            return stack.isItemStackDamageable() && !stack.getHasSubtypes() ? 0 : stack.getItemDamage();
        }

        private static boolean isUsable(ItemStack stack) {
            return AutoToolUsabilityPolicy.hasDurabilityReserve(ToolHarvestEligibility.remainingDurability(stack));
        }
    }
}
