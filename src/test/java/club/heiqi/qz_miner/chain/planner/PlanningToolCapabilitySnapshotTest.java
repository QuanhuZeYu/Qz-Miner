package club.heiqi.qz_miner.chain.planner;

import java.util.Collections;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.toolswap.ToolHarvestEligibility;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

/** 冻结规划能力的候选顺序、空手语义与库存隔离合同。 */
public class PlanningToolCapabilitySnapshotTest {

    @Test
    public void currentHandThenInventoryThenEmptyHandAreDistinctPriorities() {
        Block harvestable = new TestBlock(Material.wood);
        Block toolRequired = new TestBlock(Material.rock);
        ItemStack heldTool = new ItemStack(new TestTool());
        ItemStack inventoryTool = new ItemStack(new TestTool());
        PlanningToolCapabilitySnapshot held = PlanningToolCapabilitySnapshot.fromOrderedStacks(
                heldTool, Collections.singletonList(inventoryTool), false);
        Assert.assertEquals(PlanningToolCapabilitySnapshot.MatchKind.CURRENT_HAND,
                held.select(harvestable, 0));

        PlanningToolCapabilitySnapshot backpack = PlanningToolCapabilitySnapshot.fromOrderedStacks(
                null, Collections.singletonList(inventoryTool), false);
        Assert.assertEquals(PlanningToolCapabilitySnapshot.MatchKind.INVENTORY_TOOL,
                backpack.select(harvestable, 0));
        PlanningToolCapabilitySnapshot empty = PlanningToolCapabilitySnapshot.fromOrderedStacks(
                null, Collections.<ItemStack>emptyList(), false);
        Assert.assertEquals(PlanningToolCapabilitySnapshot.MatchKind.EMPTY_HAND,
                empty.select(harvestable, 0));

        PlanningToolCapabilitySnapshot noInventory = PlanningToolCapabilitySnapshot.fromOrderedStacks(
                null, Collections.<ItemStack>emptyList(), false);
        Assert.assertEquals(PlanningToolCapabilitySnapshot.MatchKind.NONE,
                noInventory.select(toolRequired, 0));
    }

    @Test
    public void capturedStacksAreIsolatedFromLaterInventoryDamageAndReplacement() {
        ItemStack original = new ItemStack(new TestTool());
        PlanningToolCapabilitySnapshot snapshot = PlanningToolCapabilitySnapshot.fromOrderedStacks(
                null, Collections.singletonList(original), false);

        original.setItemDamage(original.getMaxDamage() - 1);

        Assert.assertEquals(1, snapshot.inventoryToolCount());
        Assert.assertEquals(PlanningToolCapabilitySnapshot.MatchKind.INVENTORY_TOOL,
                snapshot.select(new TestBlock(Material.wood), 0));
    }

    /** 冻结 CHAIN 规划与客户端候选共用未知 Item 的 null-harvestTool 资格入口。 */
    @Test
    public void unknownNullHarvestToolCapabilityIsFrozenThroughSharedEligibility() {
        PlanningToolCapabilitySnapshot snapshot = PlanningToolCapabilitySnapshot.fromOrderedStacks(
                null, Collections.<ItemStack>singletonList(new ItemStack(new GenericHarvestTool(false))), false);

        Assert.assertEquals(PlanningToolCapabilitySnapshot.MatchKind.INVENTORY_TOOL,
                snapshot.select(new NullHarvestToolBlock(), 2));
    }

    /** 效率采样异常不属于冻结能力硬门，不能否决 canHarvest=true 的工具。 */
    @Test
    public void digSpeedFailureDoesNotRemoveFrozenHarvestCapability() {
        PlanningToolCapabilitySnapshot snapshot = PlanningToolCapabilitySnapshot.fromOrderedStacks(
                null, Collections.<ItemStack>singletonList(new ItemStack(new GenericHarvestTool(true))), false);

        Assert.assertEquals(PlanningToolCapabilitySnapshot.MatchKind.INVENTORY_TOOL,
                snapshot.select(new NullHarvestToolBlock(), 2));
    }

    /** 同一工具和目标的冻结结果与共享收获资格一致。 */
    @Test
    public void frozenSelectionFollowsSharedHarvestEligibility() {
        assertSelectFollowsSharedEligibility(new NullHarvestToolBlock(), 2,
                new ItemStack(new GenericHarvestTool(false)));
        assertSelectFollowsSharedEligibility(new NullHarvestToolBlock(), 2, new ItemStack(new TestTool()));
        ItemStack nearlyBroken = new ItemStack(new GenericHarvestTool(false));
        nearlyBroken.setItemDamage(nearlyBroken.getMaxDamage() - 1);
        assertSelectFollowsSharedEligibility(new NullHarvestToolBlock(), 2, nearlyBroken);

    }

    private static void assertSelectFollowsSharedEligibility(Block target, int metadata, ItemStack currentHand) {
        PlanningToolCapabilitySnapshot snapshot = PlanningToolCapabilitySnapshot.fromOrderedStacks(
                currentHand, Collections.<ItemStack>emptyList(), false);
        boolean eligible = ToolHarvestEligibility.isEligible(currentHand, target, metadata);
        Assert.assertEquals("select 必须与共享资格规则同结论（hand=" + currentHand.getItem() + "）",
                eligible,
                snapshot.select(target, metadata) == PlanningToolCapabilitySnapshot.MatchKind.CURRENT_HAND);
    }

    private static final class TestBlock extends Block {
        private TestBlock(Material material) { super(material); }
    }

    private static final class TestTool extends Item {
        private TestTool() { setMaxDamage(100); }
        @Override public float getDigSpeed(ItemStack stack, Block block, int metadata) { return 4.0F; }
    }

    /** 未知工具仅通过 Minecraft Item 稳定虚调用声明收获能力。 */
    private static final class GenericHarvestTool extends Item {
        private final boolean throwOnSpeed;
        private GenericHarvestTool(boolean throwOnSpeed) {
            this.throwOnSpeed = throwOnSpeed;
            setMaxDamage(100);
        }
        @Override public float getDigSpeed(ItemStack stack, Block block, int metadata) {
            if (throwOnSpeed) throw new IllegalStateException("optional speed fact unavailable");
            return 1.0F;
        }
        @Override public boolean canHarvestBlock(Block block, ItemStack stack) { return true; }
    }

    /** 未声明 harvestTool、但材质需要工具的规划目标。 */
    private static final class NullHarvestToolBlock extends Block {
        private NullHarvestToolBlock() { super(Material.rock); }
        @Override public String getHarvestTool(int metadata) { return null; }
    }
}
