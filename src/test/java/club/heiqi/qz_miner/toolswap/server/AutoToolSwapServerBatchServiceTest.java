package club.heiqi.qz_miner.toolswap.server;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.chain.eventbus.ChainEventBus;
import club.heiqi.qz_miner.chain.eventbus.event.LifecycleCleanup;
import club.heiqi.qz_miner.chain.eventbus.event.PlanCancelled;
import club.heiqi.qz_miner.chain.eventbus.event.WatchdogTimeout;
import club.heiqi.qz_miner.chain.planner.ChainTarget;
import club.heiqi.qz_miner.toolswap.AutoToolUsabilityPolicy;
import club.heiqi.qz_miner.toolswap.MiningToolMode;
import club.heiqi.qz_miner.toolswap.MiningToolPolicy;
import club.heiqi.qz_miner.toolswap.ToolCandidate;
import club.heiqi.qz_miner.toolswap.ToolSelector;
import club.heiqi.qz_miner.toolswap.ToolSelectorParser;
import club.heiqi.qz_miner.toolswap.protocol.AutoToolSwapContentFingerprint;
import club.heiqi.qz_miner.toolswap.protocol.AutoToolSwapProtocol;
import club.heiqi.qz_miner.toolswap.protocol.AutoToolSwapStackState;
import club.heiqi.qz_miner.toolswap.server.AutoToolSwapServerBatchService.BatchContext;
import club.heiqi.qz_miner.toolswap.server.AutoToolSwapServerBatchService.BatchOutcome;
import club.heiqi.qz_miner.toolswap.server.AutoToolSwapServerBatchService.BatchToken;
import club.heiqi.qz_miner.toolswap.server.AutoToolSwapServerBatchService.CandidateScan;
import club.heiqi.qz_miner.toolswap.server.AutoToolSwapServerBatchService.CandidateSnapshot;
import club.heiqi.qz_miner.toolswap.server.AutoToolSwapServerBatchService.CloseCause;
import club.heiqi.qz_miner.toolswap.server.AutoToolSwapServerBatchService.FinalizationStatus;
import club.heiqi.qz_miner.toolswap.server.AutoToolSwapServerBatchService.PrepareResult;
import club.heiqi.qz_miner.toolswap.server.AutoToolSwapServerBatchService.ScanStatus;
import club.heiqi.qz_miner.toolswap.server.AutoToolSwapServerBatchService.TargetIdentity;

/** 服务端 ordinary batch 唯一 physical owner 的纯 JVM 合同。 */
public class AutoToolSwapServerBatchServiceTest {

    private static final AutoToolSwapStackState ORIGINAL = stack("mod:anchor", "a", 90);
    private static final AutoToolSwapStackState TOOL_B = stack("mod:tool-b", "b", 50);
    private static final AutoToolSwapStackState TOOL_C = stack("mod:tool-c", "c", 60);
    private static final AutoToolSwapStackState FOREIGN = stack("mod:foreign", "x", 20);

    @Test
    public void roundZeroIsValidAndStaleTokenStopsBeforeScanOrInventoryFactory() {
        Fixture fixture = new Fixture();
        BatchToken first = fixture.beginHeldOnly(0L, 7, 10L);
        Assert.assertNotNull(first);
        Assert.assertEquals(0L, fixture.service.snapshot(fixture.playerId).serverRoundId());

        BatchToken replacement = fixture.beginHeldOnly(0L, 7, 10L);
        Assert.assertNotNull(replacement);
        int beforeStalePrepare = fixture.factoryCreates;
        Assert.assertEquals(PrepareResult.STOP,
                fixture.service.prepareTarget(first, target(1), 10L));
        Assert.assertEquals(0, fixture.source.scanCount);
        Assert.assertEquals(beforeStalePrepare, fixture.factoryCreates);
    }

    @Test
    public void activeOwnerRejectsDifferentRoundIdentityBeforeScanOrInventoryFactory() {
        Fixture fixture = new Fixture();
        Assert.assertNotNull(fixture.beginHeldOnly(0L, 7, 10L));
        int beforeRejectedBegin = fixture.factoryCreates;

        Assert.assertNull("同 generation 的不同 wire round 也不得复用 local owner",
                fixture.service.beginOrdinaryBatch(fixture.context(99L, 7), 11L, fixture.authorizationId));
        Assert.assertEquals(0, fixture.source.scanCount);
        Assert.assertEquals(beforeRejectedBegin, fixture.factoryCreates);
        Assert.assertEquals(0L, fixture.service.snapshot(fixture.playerId).serverRoundId());
    }

    @Test
    public void usableCurrentHandAllowsNormalDamageWithoutBorrowingAndStopsAfterConsumption() {
        Fixture fixture = new Fixture();
        fixture.source.harvestableRole = ORIGINAL.roleKey();
        fixture.inventory.put(9, TOOL_B);
        BatchToken token = fixture.beginHeldOnly(0L, 1, 1L);
        Object identity = fixture.inventory.readStackIdentity(0);

        Assert.assertEquals(PrepareResult.PROCEED,
                fixture.service.prepareTarget(token, target(1), 1L));
        fixture.inventory.damage(0, 89);
        Assert.assertSame(identity, fixture.inventory.readStackIdentity(0));
        Assert.assertEquals(PrepareResult.PROCEED,
                fixture.service.prepareTarget(token, target(2), 1L));
        fixture.inventory.consume(0);
        Assert.assertEquals(PrepareResult.STOP,
                fixture.service.prepareTarget(token, target(3), 1L));
        Assert.assertEquals(0, fixture.source.scanCount);
        Assert.assertEquals(0, fixture.inventory.swapCount);
        Assert.assertEquals(0, fixture.inventory.rotateCount);
        Assert.assertSame(TOOL_B, fixture.inventory.readInventorySlot(9));
    }

    @Test
    public void twoSlotThreeSlotSegmentAndFinalRestorePreserveRolesAndPublishOnce() {
        Fixture fixture = new Fixture();
        fixture.inventory.put(0, ORIGINAL);
        fixture.inventory.put(9, TOOL_B);
        fixture.inventory.put(10, TOOL_C);
        BatchToken token = fixture.beginPool(0L, 2, 20L);

        fixture.source.candidateSlot = 9;
        Assert.assertEquals(PrepareResult.PROCEED,
                fixture.service.prepareTarget(token, target(1), 20L));
        Assert.assertSame(TOOL_B, fixture.inventory.readInventorySlot(0));
        Assert.assertSame(ORIGINAL, fixture.inventory.readInventorySlot(9));

        fixture.source.candidateSlot = 10;
        fixture.source.harvestableRole = TOOL_C.roleKey();
        Assert.assertEquals(PrepareResult.PROCEED,
                fixture.service.prepareTarget(token, target(2), 20L));
        Assert.assertSame(TOOL_C, fixture.inventory.readInventorySlot(0));
        Assert.assertSame(TOOL_B, fixture.inventory.readInventorySlot(9));
        Assert.assertSame(ORIGINAL, fixture.inventory.readInventorySlot(10));

        fixture.source.candidateSlot = -1;
        fixture.source.harvestableRole = ORIGINAL.roleKey();
        fixture.source.authority = false;
        Assert.assertEquals(PrepareResult.SKIP_TARGET,
                fixture.service.prepareTarget(token, target(3), 20L));
        Assert.assertSame(ORIGINAL, fixture.inventory.readInventorySlot(0));
        Assert.assertSame(TOOL_C, fixture.inventory.readInventorySlot(10));

        fixture.source.authority = true;
        fixture.source.harvestableRole = TOOL_B.roleKey();
        fixture.source.candidateSlot = 9;
        Assert.assertEquals(PrepareResult.PROCEED,
                fixture.service.prepareTarget(token, target(4), 20L));
        Assert.assertTrue(fixture.service.snapshot(fixture.playerId).hasLedger());

        AutoToolSwapServerBatchService.BatchEndResult end = fixture.service.endOrdinaryBatch(
                token, BatchOutcome.FINISHED, 20L);
        Assert.assertTrue(end.accepted());
        Assert.assertTrue(end.completionReleased());
        Assert.assertEquals(FinalizationStatus.RESTORED, end.finalization().status());
        Assert.assertSame(ORIGINAL, fixture.inventory.readInventorySlot(0));
        Assert.assertSame(TOOL_B, fixture.inventory.readInventorySlot(9));
        Assert.assertSame(TOOL_C, fixture.inventory.readInventorySlot(10));
        Assert.assertEquals(4, fixture.inventory.swapCount);
        Assert.assertEquals(1, fixture.inventory.rotateCount);
        Assert.assertEquals("同一玩家同一 tick 只允许一次完整 window 0 publication",
                1, fixture.inventory.syncCount);
    }

    @Test
    public void candidateDriftSkipsWithoutMutationAndProtectedThirdLayoutStops() {
        Fixture fixture = new Fixture();
        fixture.inventory.put(0, ORIGINAL);
        fixture.inventory.put(9, TOOL_B);
        fixture.inventory.put(10, TOOL_C);
        BatchToken token = fixture.beginPool(0L, 1, 4L);

        fixture.source.candidateSlot = 9;
        fixture.source.reportedCandidate = stack("mod:tool-b", "stale-b", 49);
        Assert.assertEquals(PrepareResult.SKIP_TARGET,
                fixture.service.prepareTarget(token, target(1), 4L));
        Assert.assertEquals(0, fixture.inventory.swapCount);

        fixture.source.reportedCandidate = null;
        Assert.assertEquals(PrepareResult.PROCEED,
                fixture.service.prepareTarget(token, target(2), 4L));
        fixture.inventory.put(9, FOREIGN);
        fixture.source.candidateSlot = 10;
        Assert.assertEquals(PrepareResult.STOP,
                fixture.service.prepareTarget(token, target(3), 4L));
        Assert.assertTrue(fixture.service.snapshot(fixture.playerId).recoveryOnly());
        Assert.assertSame("未知第三布局不得被覆盖", FOREIGN, fixture.inventory.readInventorySlot(9));
        AutoToolSwapServerBatchService.BatchEndResult end = fixture.service.endOrdinaryBatch(
                token, BatchOutcome.STOPPED, 4L);
        Assert.assertTrue(end.accepted());
        Assert.assertEquals(FinalizationStatus.CONFLICT, end.finalization().status());
        Assert.assertSame(TOOL_B, fixture.inventory.readInventorySlot(0));
        Assert.assertSame(FOREIGN, fixture.inventory.readInventorySlot(9));
        Assert.assertSame(TOOL_C, fixture.inventory.readInventorySlot(10));
        Assert.assertEquals(1, fixture.inventory.swapCount);
        Assert.assertEquals(0, fixture.inventory.rotateCount);
    }

    @Test
    public void mutationExceptionClassifiesPrePostAndUnknownWithoutReplay() {
        assertMutationFailure(MutationMode.THROW_PRE, PrepareResult.SKIP_TARGET, false, false);
        assertMutationFailure(MutationMode.THROW_POST, PrepareResult.STOP, true, true);
        assertMutationFailure(MutationMode.THROW_UNKNOWN, PrepareResult.STOP, false, true);
    }

    @Test
    public void firstMutationUnknownFinalizesAsConflictWithoutBlindRestore() {
        Fixture fixture = new Fixture();
        fixture.inventory.put(0, ORIGINAL);
        fixture.inventory.put(9, TOOL_B);
        fixture.inventory.mode = MutationMode.THROW_UNKNOWN;
        fixture.source.candidateSlot = 9;
        BatchToken token = fixture.beginPool(0L, 1, 13L);

        Assert.assertEquals(PrepareResult.STOP,
                fixture.service.prepareTarget(token, target(1), 13L));
        AutoToolSwapServerBatchService.BatchEndResult end = fixture.service.endOrdinaryBatch(
                token, BatchOutcome.STOPPED, 13L);

        Assert.assertEquals(FinalizationStatus.CONFLICT, end.finalization().status());
        Assert.assertSame("未知首 mutation 不得被伪报为无账本或盲目恢复", FOREIGN,
                fixture.inventory.readInventorySlot(0));
        Assert.assertEquals(1, fixture.inventory.swapCount);
    }

    @Test
    public void segmentRestorePreImageFailureSkipsTargetInsteadOfUsingBorrowedTool() {
        Fixture fixture = new Fixture();
        fixture.inventory.put(0, ORIGINAL);
        fixture.inventory.put(9, TOOL_B);
        fixture.source.candidateSlot = 9;
        BatchToken token = fixture.beginPool(0L, 1, 14L);
        Assert.assertEquals(PrepareResult.PROCEED,
                fixture.service.prepareTarget(token, target(1), 14L));

        fixture.source.candidateSlot = -1;
        fixture.source.harvestableRole = ORIGINAL.roleKey();
        fixture.source.authority = true;
        fixture.inventory.mode = MutationMode.THROW_PRE;
        Assert.assertEquals(PrepareResult.SKIP_TARGET,
                fixture.service.prepareTarget(token, target(2), 14L));
        Assert.assertSame(TOOL_B, fixture.inventory.readInventorySlot(0));
        Assert.assertTrue(fixture.service.snapshot(fixture.playerId).hasLedger());
        Assert.assertEquals(2, fixture.inventory.swapCount);
    }

    @Test
    public void continuationThenSameTickKeyReleaseMergesIntoOneFinalPublication() {
        Fixture fixture = swappedFixture(30L);
        BatchToken token = fixture.activeToken;
        Assert.assertTrue(fixture.service.endOrdinaryBatch(token, BatchOutcome.CONTINUE, 30L).accepted());
        fixture.inventory.consume(0);

        AutoToolSwapServerBatchService.FinalizationResult result = fixture.service.finalizePlayer(
                fixture.playerId, fixture.endpoint, null, CloseCause.KEY_RELEASE, 30L);
        Assert.assertEquals(FinalizationStatus.RESTORED, result.status());
        Assert.assertEquals(1, fixture.inventory.syncCount);
        Assert.assertSame(ORIGINAL, fixture.inventory.readInventorySlot(0));
        Assert.assertTrue("已耗尽借用工具不能在归还时重建", fixture.inventory.readInventorySlot(9).isEmpty());
        Assert.assertNull(fixture.service.snapshot(fixture.playerId));
    }

    @Test
    public void syncFailureRetriesOnlyPublicationOnNextTick() {
        Fixture fixture = swappedFixture(40L);
        fixture.inventory.failSync = true;
        int mutations = fixture.inventory.swapCount;

        AutoToolSwapServerBatchService.FinalizationResult result = fixture.service.finalizePlayer(
                fixture.playerId, fixture.endpoint, null, CloseCause.NATURAL_FINISH, 40L);
        Assert.assertEquals(FinalizationStatus.RESTORED, result.status());
        Assert.assertTrue(result.publicationAttempted());
        Assert.assertFalse(result.publicationSucceeded());
        Assert.assertEquals(mutations + 1, fixture.inventory.swapCount);
        Assert.assertTrue(fixture.service.snapshot(fixture.playerId).visibilityDirty());

        fixture.inventory.failSync = false;
        Assert.assertEquals(0, fixture.service.flushPublications(40L).attempted());
        Assert.assertEquals(1, fixture.service.flushPublications(41L).succeeded());
        Assert.assertEquals("publication retry 绝不重放 mutation", mutations + 1,
                fixture.inventory.swapCount);
        Assert.assertEquals(2, fixture.inventory.syncCount);
    }

    @Test
    public void allLifecycleFinalizersAreIdempotentAndNeverMutateTwice() {
        for (CloseCause cause : CloseCause.values()) {
            Fixture fixture = swappedFixture(50L);
            int before = fixture.inventory.swapCount;
            AutoToolSwapServerBatchService.FinalizationResult first = fixture.service.finalizePlayer(
                    fixture.playerId, fixture.endpoint, null, cause, 50L);
            AutoToolSwapServerBatchService.FinalizationResult second = fixture.service.finalizePlayer(
                    fixture.playerId, fixture.endpoint, null, cause, 50L);
            Assert.assertEquals(cause.name(), FinalizationStatus.RESTORED, first.status());
            Assert.assertEquals(cause.name(), FinalizationStatus.ALREADY_RESTORED, second.status());
            Assert.assertEquals(cause.name(), before + 1, fixture.inventory.swapCount);
        }
    }

    @Test
    public void cloneCanRestoreThroughAlternateMatchingEndpoint() {
        Fixture fixture = swappedFixture(60L);
        Object newEndpoint = new Object();
        FakeInventory cloneInventory = fixture.inventory.copy();
        fixture.inventory.put(0, FOREIGN);
        fixture.inventories.put(newEndpoint, cloneInventory);

        AutoToolSwapServerBatchService.FinalizationResult result = fixture.service.finalizePlayer(
                fixture.playerId, fixture.endpoint, newEndpoint, CloseCause.CLONE, 60L);
        Assert.assertEquals(FinalizationStatus.RESTORED, result.status());
        Assert.assertSame(ORIGINAL, cloneInventory.readInventorySlot(0));
        Assert.assertEquals(1, cloneInventory.syncCount);
        Assert.assertSame(FOREIGN, fixture.inventory.readInventorySlot(0));
    }

    @Test
    public void lifecycleSubscriptionRejectsStaleIdentityButForcedCleanupRestoresCurrentOwner() {
        Fixture fixture = new Fixture();
        fixture.inventory.put(0, ORIGINAL);
        fixture.inventory.put(9, TOOL_B);
        fixture.source.candidateSlot = 9;
        BatchToken token = fixture.beginPool(7L, 3, 70L);
        Assert.assertEquals(PrepareResult.PROCEED,
                fixture.service.prepareTarget(token, target(1), 70L));
        ChainEventBus bus = new ChainEventBus();
        fixture.service.subscribeLifecycle(bus);

        bus.publish(new PlanCancelled(fixture.playerId, 6L, 3, 70L, 0L, "stale-round"));
        bus.publish(new WatchdogTimeout(fixture.playerId, 7L, 2, 70L, 0L, 1L));
        bus.drain();
        Assert.assertTrue("旧 round/generation 事件不得清当前 owner",
                fixture.service.snapshot(fixture.playerId).hasLedger());
        Assert.assertEquals(1, fixture.inventory.swapCount);

        bus.publish(new LifecycleCleanup(fixture.playerId, 0L, 0, 70L, 0L,
                "forced-lifecycle", true, false));
        bus.drain();
        Assert.assertNull(fixture.service.snapshot(fixture.playerId));
        Assert.assertSame(ORIGINAL, fixture.inventory.readInventorySlot(0));
        Assert.assertEquals(2, fixture.inventory.swapCount);
    }

    private static void assertMutationFailure(MutationMode mode, PrepareResult expected,
            boolean ledger, boolean dirty) {
        Fixture fixture = new Fixture();
        fixture.inventory.put(0, ORIGINAL);
        fixture.inventory.put(9, TOOL_B);
        fixture.inventory.mode = mode;
        fixture.source.candidateSlot = 9;
        BatchToken token = fixture.beginPool(0L, 1, 12L);
        PrepareResult result = fixture.service.prepareTarget(token, target(1), 12L);

        Assert.assertEquals(mode.name(), expected, result);
        Assert.assertEquals(mode.name(), 1, fixture.inventory.swapCount);
        Assert.assertEquals(mode.name(), ledger, fixture.service.snapshot(fixture.playerId).hasLedger());
        Assert.assertEquals(mode.name(), dirty, fixture.service.snapshot(fixture.playerId).visibilityDirty());
        if (mode == MutationMode.THROW_POST) {
            Assert.assertSame(TOOL_B, fixture.inventory.readInventorySlot(0));
            Assert.assertSame(ORIGINAL, fixture.inventory.readInventorySlot(9));
        } else {
            AutoToolSwapStackState expectedHand = mode == MutationMode.THROW_PRE ? ORIGINAL : FOREIGN;
            Assert.assertSame(expectedHand, fixture.inventory.readInventorySlot(0));
            Assert.assertSame(TOOL_B, fixture.inventory.readInventorySlot(9));
        }
    }

    private static Fixture swappedFixture(long tick) {
        Fixture fixture = new Fixture();
        fixture.inventory.put(0, ORIGINAL);
        fixture.inventory.put(9, TOOL_B);
        fixture.source.candidateSlot = 9;
        fixture.activeToken = fixture.beginPool(0L, 1, tick);
        Assert.assertEquals(PrepareResult.PROCEED,
                fixture.service.prepareTarget(fixture.activeToken, target(1), tick));
        return fixture;
    }

    private static ChainTarget target(int x) {
        return new ChainTarget(x, 64, 0);
    }

    private static AutoToolSwapStackState stack(String role, String content, int durability) {
        return AutoToolSwapStackState.occupied(role,
                AutoToolSwapContentFingerprint.fromContent(role, content), durability);
    }

    private enum MutationMode {
        NORMAL,
        THROW_PRE,
        THROW_POST,
        THROW_UNKNOWN
    }

    private static final class Fixture {
        private final UUID playerId = UUID.randomUUID();
        private final Object endpoint = new Object();
        private final Object world = new Object();
        private final Map<Object, FakeInventory> inventories = new HashMap<Object, FakeInventory>();
        private final FakeInventory inventory = new FakeInventory();
        private final FakeSource source = new FakeSource(world, inventory);
        private int factoryCreates;
        private long authorizationId;
        private BatchToken activeToken;
        private final AutoToolSwapServerBatchService service = new AutoToolSwapServerBatchService(source,
                new AutoToolSwapServerBatchService.InventoryFactory() {
                    @Override
                    public AutoToolSwapInventoryPort create(Object requestedEndpoint) {
                        factoryCreates++;
                        return inventories.get(requestedEndpoint);
                    }
                });

        private Fixture() {
            inventory.put(0, ORIGINAL);
            inventories.put(endpoint, inventory);
            service.publishPolicy(1L, true, Collections.<ToolSelector>emptyList());
        }

        private BatchContext context(long roundId, int generation) {
            return new BatchContext(playerId, endpoint, world, 0, generation, roundId, 0);
        }

        private BatchToken beginPool(long roundId, int generation, long tick) {
            MiningToolPolicy policy = MiningToolPolicy.of(MiningToolMode.TOOL_POOL, Arrays.asList(
                    ToolSelectorParser.parse("mod:tool-b@*"), ToolSelectorParser.parse("mod:tool-c@*")));
            BatchToken token = begin(roundId, generation, tick, policy);
            Assert.assertNotNull("工具池场景必须实际进入已授权批次", token);
            return token;
        }

        private BatchToken beginHeldOnly(long roundId, int generation, long tick) {
            BatchToken token = begin(roundId, generation, tick, MiningToolPolicy.heldOnly());
            Assert.assertNotNull("手持场景必须实际进入已授权批次", token);
            return token;
        }

        private BatchToken begin(long roundId, int generation, long tick, MiningToolPolicy policy) {
            BatchContext context = context(roundId, generation);
            if (authorizationId == 0L) {
                authorizationId = service.captureAuthorization(context, policy, tick);
                Assert.assertTrue("动作窗口必须签发正数授权 id", authorizationId > 0L);
            }
            return service.beginOrdinaryBatch(context, tick, authorizationId);
        }
    }

    private static final class FakeSource implements AutoToolSwapServerBatchService.CandidateSource {
        private final Object world;
        private final FakeInventory inventory;
        private int candidateSlot = -1;
        private AutoToolSwapStackState reportedCandidate;
        private String harvestableRole = TOOL_B.roleKey();
        private boolean authority = true;
        private boolean targetMatches = true;
        private ScanStatus status = ScanStatus.READY;
        private int scanCount;

        private FakeSource(Object world, FakeInventory inventory) {
            this.world = world;
            this.inventory = inventory;
        }

        @Override
        public CandidateScan inspectHand(Object endpoint, ChainTarget target) {
            return facts(target, Collections.<CandidateSnapshot>emptyList());
        }

        @Override
        public CandidateScan scan(Object endpoint, ChainTarget target, List<ToolSelector> selectors) {
            scanCount++;
            List<CandidateSnapshot> candidates = new ArrayList<CandidateSnapshot>();
            if (candidateSlot >= 0) {
                CandidateSnapshot candidate = candidate(candidateSlot, reportedCandidate);
                if (candidate != null) {
                    candidates.add(candidate);
                }
            }
            return facts(target, candidates);
        }

        @Override
        public CandidateSnapshot inspectSlot(Object endpoint, ChainTarget target, int slot) {
            return candidate(slot, null);
        }

        private CandidateScan facts(ChainTarget target, List<CandidateSnapshot> candidates) {
            if (status != ScanStatus.READY) {
                return CandidateScan.classified(status, world, 0, 0);
            }
            AutoToolSwapStackState hand = inventory.readInventorySlot(0);
            return CandidateScan.ready(world, 0, 0, new TargetIdentity(1 + target.getX(), 0),
                    hand, harvestableRole.equals(hand.roleKey()), candidates);
        }

        private CandidateSnapshot candidate(int slot, AutoToolSwapStackState reported) {
            AutoToolSwapStackState state = reported == null ? inventory.readInventorySlot(slot) : reported;
            if (state.isEmpty()) {
                return null;
            }
            ToolCandidate candidate = new ToolCandidate(slot, state.roleKey(), 0,
                    Collections.<String>emptyList(), true, harvestableRole.equals(state.roleKey()),
                    state.remainingDurability());
            return new CandidateSnapshot(candidate, state);
        }

        @Override
        public boolean targetStillMatches(Object endpoint, ChainTarget target, TargetIdentity identity) {
            return targetMatches && identity.blockId() == 1 + target.getX();
        }

        @Override
        public boolean canHarvest(Object endpoint, ChainTarget target) {
            return authority && harvestableRole.equals(inventory.readInventorySlot(0).roleKey());
        }
    }

    /** 可变内容附着稳定实例；换槽只移动引用，耗尽与主动移走保持可区分。 */
    private static final class FakeStack {
        private AutoToolSwapStackState state;
        private boolean consumed;

        private FakeStack(AutoToolSwapStackState state) {
            this.state = state;
        }
    }

    private static final class FakeInventory implements AutoToolSwapInventoryPort {
        private final FakeStack[] slots = new FakeStack[AutoToolSwapProtocol.INVENTORY_SLOT_COUNT];
        private MutationMode mode = MutationMode.NORMAL;
        private boolean failSync;
        private int swapCount;
        private int rotateCount;
        private int syncCount;

        private void put(int slot, AutoToolSwapStackState state) {
            slots[slot] = state.isEmpty() ? null : new FakeStack(state);
        }

        private void damage(int slot, int durability) {
            FakeStack stack = slots[slot];
            stack.state = AutoToolSwapStackState.occupied(stack.state.roleKey(),
                    stack.state.contentFingerprint(), durability);
        }

        private void consume(int slot) {
            FakeStack stack = slots[slot];
            stack.consumed = true;
            stack.state = AutoToolSwapStackState.empty();
            slots[slot] = null;
        }

        private FakeInventory copy() {
            FakeInventory copy = new FakeInventory();
            System.arraycopy(slots, 0, copy.slots, 0, slots.length);
            return copy;
        }

        @Override
        public boolean isPlayerAlive() {
            return true;
        }

        @Override
        public boolean isCreativeMode() {
            return false;
        }

        @Override
        public boolean hasPersonalInventoryWindow0() {
            return true;
        }

        @Override
        public boolean isCursorEmpty() {
            return true;
        }

        @Override
        public int selectedHotbarSlot() {
            return 0;
        }

        @Override
        public AutoToolSwapStackState readInventorySlot(int slot) {
            return slots[slot] == null ? AutoToolSwapStackState.empty() : slots[slot].state;
        }

        @Override
        public Object readStackIdentity(int slot) {
            return slots[slot];
        }

        @Override
        public boolean isStackConsumed(Object stackIdentity) {
            return ((FakeStack) stackIdentity).consumed;
        }

        @Override
        public boolean isStackBelowDurabilityReserve(Object stackIdentity) {
            FakeStack stack = (FakeStack) stackIdentity;
            return stack.consumed || !AutoToolUsabilityPolicy.hasDurabilityReserve(stack.state.remainingDurability());
        }

        @Override
        public void swapInventorySlotsAtomically(int first, int second) {
            swapCount++;
            if (mode == MutationMode.THROW_PRE) {
                throw new IllegalStateException("pre");
            }
            if (mode == MutationMode.THROW_UNKNOWN) {
                put(first, FOREIGN);
                throw new IllegalStateException("unknown");
            }
            FakeStack value = slots[first];
            slots[first] = slots[second];
            slots[second] = value;
            if (mode == MutationMode.THROW_POST) {
                throw new IllegalStateException("post");
            }
        }

        @Override
        public void rotateInventorySlotsAtomically(int anchor, int oldCarrier, int nextCarrier) {
            rotateCount++;
            FakeStack anchorValue = slots[anchor];
            FakeStack oldValue = slots[oldCarrier];
            slots[anchor] = slots[nextCarrier];
            slots[oldCarrier] = anchorValue;
            slots[nextCarrier] = oldValue;
        }

        @Override
        public void syncInventoryDifference() {
            syncCount++;
            if (failSync) {
                throw new IllegalStateException("sync");
            }
        }
    }
}
