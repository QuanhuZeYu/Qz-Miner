package club.heiqi.qz_miner.toolswap.server;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import club.heiqi.qz_miner.chain.planner.ChainHarvestRules;
import club.heiqi.qz_miner.chain.planner.ChainTarget;
import club.heiqi.qz_miner.toolswap.ToolCandidate;
import club.heiqi.qz_miner.toolswap.AutoToolUsabilityPolicy;
import club.heiqi.qz_miner.toolswap.MiningToolMode;
import club.heiqi.qz_miner.toolswap.MiningToolPolicy;
import club.heiqi.qz_miner.toolswap.ToolCandidateOrder;
import club.heiqi.qz_miner.toolswap.ToolHarvestEligibility;
import club.heiqi.qz_miner.toolswap.ToolSelector;
import club.heiqi.qz_miner.toolswap.protocol.AutoToolSwapProtocol;
import club.heiqi.qz_miner.toolswap.protocol.AutoToolSwapStackState;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;

/**
 * Minecraft 服务端主线程候选读取边界。
 *
 * <p>先读取当前手，适用时直接返回；只有显式池需要备选时才读取 0..35 inventory。
 * 返回值只含纯值，授权过滤完成后才按服务器 priority 排序。</p>
 */
public final class MinecraftAutoToolSwapCandidateSource
        implements AutoToolSwapServerBatchService.CandidateSource {

    @Override
    public AutoToolSwapServerBatchService.CandidateScan inspectHand(Object endpoint, ChainTarget target) {
        return inspect(endpoint, target, MiningToolPolicy.heldOnly(),
                Collections.<ToolSelector>emptyList(), false);
    }

    /** 补位接纳只读取当前手的授权身份，不扫描背包或读取目标。 */
    @Override
    public ToolCandidate inspectIdentity(Object endpoint, int slot) {
        if (!(endpoint instanceof EntityPlayerMP) || !AutoToolSwapProtocol.isInventorySlot(slot)) {
            return null;
        }
        EntityPlayerMP player = (EntityPlayerMP) endpoint;
        return player.inventory == null ? null
                : ToolHarvestEligibility.snapshotIdentity(slot, player.inventory.mainInventory[slot]);
    }

    @Override
    public AutoToolSwapServerBatchService.CandidateScan scan(Object endpoint, ChainTarget target,
            List<ToolSelector> selectors) {
        return inspect(endpoint, target, null, selectors, true);
    }

    @Override
    public AutoToolSwapServerBatchService.CandidateScan scan(Object endpoint, ChainTarget target,
            MiningToolPolicy policy, List<ToolSelector> priorities) {
        return inspect(endpoint, target, policy, priorities, true);
    }

    /** 原手耗尽后的空规划检查：单次读取主库存，首个授权且保留寿命的工具即可满足。 */
    @Override
    public boolean hasAuthorizedToolWithLifetime(Object endpoint, MiningToolPolicy policy) {
        if (!(endpoint instanceof EntityPlayerMP) || policy == null
                || policy.mode() != MiningToolMode.TOOL_POOL) {
            return false;
        }
        EntityPlayerMP player = (EntityPlayerMP) endpoint;
        if (player.inventory == null || player.inventory.mainInventory == null) {
            return false;
        }
        for (int slot = AutoToolSwapProtocol.INVENTORY_FIRST_SLOT;
                slot <= AutoToolSwapProtocol.INVENTORY_LAST_SLOT; slot++) {
            if (slot == player.inventory.currentItem) {
                continue;
            }
            ItemStack stack = player.inventory.mainInventory[slot];
            ToolCandidate identity = ToolHarvestEligibility.snapshotIdentity(slot, stack);
            if (policy.allowsInventoryTool(identity) && AutoToolUsabilityPolicy.hasDurabilityReserve(
                    ToolHarvestEligibility.remainingDurability(stack))) {
                return true;
            }
        }
        return false;
    }

    private AutoToolSwapServerBatchService.CandidateScan inspect(Object endpoint, ChainTarget target,
            MiningToolPolicy policy, List<ToolSelector> priorities, boolean inspectPool) {
        if (!(endpoint instanceof EntityPlayerMP)) {
            return null;
        }
        EntityPlayerMP player = (EntityPlayerMP) endpoint;
        Object world = player.worldObj;
        int anchorSlot = player.inventory == null ? -1 : player.inventory.currentItem;
        if (world == null || player.inventory == null || !AutoToolSwapProtocol.isHotbarSlot(anchorSlot)) {
            return classified(AutoToolSwapServerBatchService.ScanStatus.INVENTORY_UNSAFE, player, anchorSlot);
        }
        if (target == null) {
            return classified(AutoToolSwapServerBatchService.ScanStatus.TARGET_INVALID, player, anchorSlot);
        }
        MinecraftAutoToolSwapInventoryPort inventory = new MinecraftAutoToolSwapInventoryPort(player);
        try {
            if (!inventory.isPlayerAlive() || !inventory.hasPersonalInventoryWindow0()
                    || !inventory.isCursorEmpty()) {
                return classified(AutoToolSwapServerBatchService.ScanStatus.INVENTORY_UNSAFE, player, anchorSlot);
            }
            if (inventory.isCreativeMode()) {
                return classified(AutoToolSwapServerBatchService.ScanStatus.BYPASS, player, anchorSlot);
            }
            Block block = player.worldObj.getBlock(target.getX(), target.getY(), target.getZ());
            int metadata = player.worldObj.getBlockMetadata(target.getX(), target.getY(), target.getZ());
            int blockId = block == null ? 0 : Block.getIdFromBlock(block);
            if (block == null || block == Blocks.air || blockId <= 0 || metadata < 0) {
                return classified(AutoToolSwapServerBatchService.ScanStatus.TARGET_INVALID, player, anchorSlot);
            }
            ItemStack hand = player.inventory.mainInventory[anchorSlot];
            AutoToolSwapStackState handState = inventory.readInventorySlot(anchorSlot);
            boolean handEligible = hand == null
                    ? ToolHarvestEligibility.canHarvestWithEmptyHand(block, metadata)
                    : hand.stackSize > 0 && ToolHarvestEligibility.isEligible(hand, block, metadata);
            List<AutoToolSwapServerBatchService.CandidateSnapshot> candidates =
                    new ArrayList<AutoToolSwapServerBatchService.CandidateSnapshot>();
            boolean available = false;
            if (inspectPool) {
                for (int slot = AutoToolSwapProtocol.INVENTORY_FIRST_SLOT;
                        slot <= AutoToolSwapProtocol.INVENTORY_LAST_SLOT; slot++) {
                    if (slot == anchorSlot) {
                        continue;
                    }
                    ItemStack stack = player.inventory.mainInventory[slot];
                    if (stack == null || stack.stackSize <= 0) {
                        continue;
                    }
                    ToolCandidate identity = ToolHarvestEligibility.snapshotIdentity(slot, stack);
                    if (identity == null || (policy != null && !policy.allowsInventoryTool(identity))) {
                        continue;
                    }
                    if (!AutoToolUsabilityPolicy.hasDurabilityReserve(
                            ToolHarvestEligibility.remainingDurability(stack))) {
                        continue;
                    }
                    available = true;
                    ToolCandidate candidate = ToolHarvestEligibility.snapshotCandidate(slot, stack, block, metadata);
                    if (candidate == null || !candidate.isEligibleForSwap()) {
                        continue;
                    }
                    AutoToolSwapStackState state = inventory.readInventorySlot(slot);
                    if (state != null && !state.isEmpty()) {
                        candidates.add(new AutoToolSwapServerBatchService.CandidateSnapshot(candidate, state));
                    }
                }
            }
            return AutoToolSwapServerBatchService.CandidateScan.ready(world, player.dimension, anchorSlot,
                    new AutoToolSwapServerBatchService.TargetIdentity(blockId, metadata), handState,
                    handEligible, orderCandidates(candidates, priorities), available);
        } catch (RuntimeException | LinkageError failure) {
            return classified(AutoToolSwapServerBatchService.ScanStatus.TARGET_INVALID, player, anchorSlot);
        }
    }

    @Override
    public AutoToolSwapServerBatchService.CandidateSnapshot inspectSlot(Object endpoint, ChainTarget target,
            int slot) {
        if (!(endpoint instanceof EntityPlayerMP) || target == null
                || !AutoToolSwapProtocol.isInventorySlot(slot)) {
            return null;
        }
        EntityPlayerMP player = (EntityPlayerMP) endpoint;
        if (player.worldObj == null || player.inventory == null) {
            return null;
        }
        Block block = player.worldObj.getBlock(target.getX(), target.getY(), target.getZ());
        int metadata = player.worldObj.getBlockMetadata(target.getX(), target.getY(), target.getZ());
        ItemStack stack = player.inventory.mainInventory[slot];
        if (stack == null || stack.stackSize <= 0 || block == null || block == Blocks.air) {
            return null;
        }
        ToolCandidate candidate = ToolHarvestEligibility.snapshotCandidate(slot, stack, block, metadata);
        AutoToolSwapStackState state = new MinecraftAutoToolSwapInventoryPort(player).readInventorySlot(slot);
        return candidate == null || state == null || state.isEmpty() ? null
                : new AutoToolSwapServerBatchService.CandidateSnapshot(candidate, state);
    }

    private static AutoToolSwapServerBatchService.CandidateScan classified(
            AutoToolSwapServerBatchService.ScanStatus status, EntityPlayerMP player, int anchorSlot) {
        return AutoToolSwapServerBatchService.CandidateScan.classified(status, player.worldObj,
                player.dimension, anchorSlot);
    }

    /** mutation 前再次读取 block/meta，阻止候选扫描后的目标漂移。 */
    @Override
    public boolean targetStillMatches(Object endpoint, ChainTarget target,
            AutoToolSwapServerBatchService.TargetIdentity identity) {
        if (!(endpoint instanceof EntityPlayerMP) || target == null || identity == null) return false;
        EntityPlayerMP player = (EntityPlayerMP) endpoint;
        if (player.worldObj == null) return false;
        Block block = player.worldObj.getBlock(target.getX(), target.getY(), target.getZ());
        int blockId = block == null ? 0 : Block.getIdFromBlock(block);
        int metadata = player.worldObj.getBlockMetadata(target.getX(), target.getY(), target.getZ());
        return blockId == identity.blockId() && metadata == identity.metadata();
    }

    /** mutation 后仍由既有执行期规则终裁当前真实主手。 */
    @Override
    public boolean canHarvest(Object endpoint, ChainTarget target) {
        return endpoint instanceof EntityPlayerMP
                && ChainHarvestRules.canHarvest((EntityPlayerMP) endpoint, target);
    }

    /** 纯值排序接缝：selector 优先，槽 0..35 稳定 tie-break。 */
    static List<AutoToolSwapServerBatchService.CandidateSnapshot> orderCandidates(
            List<AutoToolSwapServerBatchService.CandidateSnapshot> snapshots,
            List<ToolSelector> selectors) {
        if (snapshots == null || snapshots.isEmpty()) return Collections.emptyList();
        Map<Integer, AutoToolSwapServerBatchService.CandidateSnapshot> bySlot =
                new HashMap<Integer, AutoToolSwapServerBatchService.CandidateSnapshot>();
        List<ToolCandidate> values = new ArrayList<ToolCandidate>();
        for (AutoToolSwapServerBatchService.CandidateSnapshot snapshot : snapshots) {
            if (snapshot == null) continue;
            bySlot.put(Integer.valueOf(snapshot.slot()), snapshot);
            values.add(snapshot.candidate());
        }
        List<AutoToolSwapServerBatchService.CandidateSnapshot> result =
                new ArrayList<AutoToolSwapServerBatchService.CandidateSnapshot>();
        for (ToolCandidate candidate : ToolCandidateOrder.sort(values, selectors)) {
            AutoToolSwapServerBatchService.CandidateSnapshot snapshot =
                    bySlot.get(Integer.valueOf(candidate.slot()));
            if (snapshot != null) result.add(snapshot);
        }
        return Collections.unmodifiableList(result);
    }
}
