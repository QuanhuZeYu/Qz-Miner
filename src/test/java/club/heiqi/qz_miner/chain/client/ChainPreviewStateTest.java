package club.heiqi.qz_miner.chain.client;

import java.util.ArrayList;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.Config;
import club.heiqi.qz_miner.chain.client.ChainPreviewState.RenderChange;
import club.heiqi.qz_miner.chain.client.ChainPreviewState.TargetBatch;
import club.heiqi.qz_miner.chain.client.ChainPreviewState.TargetRecord;
import club.heiqi.qz_miner.chain.planner.ChainTarget;

public class ChainPreviewStateTest {

    @Test
    public void observerReceivesMonotonicHeadersAndTargetBatchStaysImmutable() {
        ChainPreviewState state = new ChainPreviewState();
        final List<RenderChange> changes = new ArrayList<RenderChange>();
        ChainPreviewState.ObserverSubscription subscription = state.observe(new ChainPreviewState.Observer() {
            @Override
            public void onPreviewChanged(RenderChange change) {
                changes.add(change);
            }
        });

        Assert.assertEquals(1, changes.size());
        Assert.assertFalse(changes.get(0).isActive());
        Assert.assertEquals(0, changes.get(0).getGeneration());
        Assert.assertEquals(0L, changes.get(0).getRevision());

        ChainTarget origin = new ChainTarget(1, 2, 3);
        ChainTarget second = new ChainTarget(4, 5, 6);
        int generation = state.begin(origin);
        state.addPreviewTarget(generation, origin);
        TargetBatch frozen = state.readTargets(generation, 0, ChainPreviewState.MAX_TARGETS_PER_BATCH);
        state.addPreviewTarget(generation, second);

        Assert.assertEquals(4, changes.size());
        for (int index = 1; index < changes.size(); index++) {
            Assert.assertTrue(changes.get(index).getRevision() > changes.get(index - 1).getRevision());
        }
        Assert.assertTrue(changes.get(1).isActive());
        Assert.assertEquals(1, changes.get(1).getGeneration());
        Assert.assertEquals(1, frozen.getHighWatermark());
        Assert.assertEquals(java.util.Collections.singletonList(origin), collect(frozen));

        TargetBatch current = state.readTargets(generation, 0, ChainPreviewState.MAX_TARGETS_PER_BATCH);
        Assert.assertEquals(2, current.getHighWatermark());
        Assert.assertEquals(java.util.Arrays.asList(origin, second), collect(current));
        Assert.assertEquals(0, current.getFromSequence());
        Assert.assertEquals(2, current.getToSequence());
        Assert.assertEquals(0, current.getRecords().get(0).getSequence());
        Assert.assertEquals(1, current.getRecords().get(1).getSequence());
        Assert.assertEquals(java.util.Collections.singletonList(second),
            collect(state.readTargets(generation, frozen.getToSequence(), 1)));
        Assert.assertEquals(java.util.Collections.singletonList(origin),
            collect(state.readTargets(generation, 0, 1)));
        try {
            frozen.getRecords().clear();
            Assert.fail("批次记录必须不可变");
        } catch (UnsupportedOperationException expected) {
            // 已读批次不随生产者追加或其他消费者读取改变。
        }
        Assert.assertTrue(state.containsPreviewTarget(origin));
        Assert.assertTrue(state.containsPreviewTarget(second));

        state.clear();
        TargetBatch cleared = state.readTargets(state.getGeneration(), 0, 1);
        Assert.assertFalse(cleared.isActive());
        Assert.assertEquals(2, cleared.getGeneration());
        Assert.assertEquals(0, cleared.getHighWatermark());
        Assert.assertTrue(collect(cleared).isEmpty());
        Assert.assertNull(state.readTargets(generation, 0, 1));

        int observedBeforeUnsubscribe = changes.size();
        subscription.unsubscribe();
        state.begin(origin);
        Assert.assertEquals(observedBeforeUnsubscribe, changes.size());
    }

    @Test
    public void duplicateTargetsKeepUpstreamCountButTargetLogKeepsFirstAcceptance() {
        ChainPreviewState state = new ChainPreviewState();
        ChainTarget target = new ChainTarget(7, 8, 9);
        int generation = state.begin(target);
        state.addPreviewTarget(generation, target);
        state.addPreviewTarget(generation, target);

        TargetBatch batch = state.readTargets(generation, 0, ChainPreviewState.MAX_TARGETS_PER_BATCH);
        Assert.assertEquals(2, state.getMatchedCount());
        Assert.assertEquals(1, batch.getHighWatermark());
        Assert.assertEquals(java.util.Collections.singletonList(target), collect(batch));
    }

    @Test
    public void staleGenerationCannotWriteTargetsProgressOrCompletion() {
        ChainPreviewState state = new ChainPreviewState();
        int staleGeneration = state.begin(new ChainTarget(0, 0, 0));
        state.clear();
        int currentGeneration = state.begin(new ChainTarget(1, 1, 1));

        Assert.assertFalse(state.addPreviewTarget(staleGeneration, new ChainTarget(2, 2, 2)));
        Assert.assertEquals(-1, state.incrementScannedCount(staleGeneration));
        Assert.assertFalse(state.setCompleted(staleGeneration, true));
        Assert.assertEquals(0, state.getMatchedCount());
        Assert.assertEquals(0, state.getScannedCount());
        Assert.assertFalse(state.isCompleted());

        Assert.assertTrue(state.addPreviewTarget(currentGeneration, new ChainTarget(3, 3, 3)));
        Assert.assertEquals(1, state.incrementScannedCount(currentGeneration));
        Assert.assertTrue(state.setCompleted(currentGeneration, true));
        Assert.assertEquals(1, state.getFinalSequence());
        Assert.assertFalse("末端水位发布后不能继续追加",
            state.addPreviewTarget(currentGeneration, new ChainTarget(4, 4, 4)));
        Assert.assertFalse("完成状态不能撤回", state.setCompleted(currentGeneration, false));
        Assert.assertFalse(state.recordSceneSubmitted(staleGeneration, 1, 1));
        Assert.assertTrue(state.recordSceneSubmitted(currentGeneration, 1, 1));
        Assert.assertEquals(1, state.getSceneSubmittedSequence());
        Assert.assertEquals(1, state.getSceneSubmittedTargetCount());
    }

    @Test
    public void coreStateFreezesEffectiveCapacityAndCountsOnlyUniqueCoordinatesAgainstIt() {
        ChainPreviewState state = new ChainPreviewState();
        int updates = Math.max(1, Math.min(Config.clientPreviewMaxTargetsHardCap,
            ChainPreviewMeshBuilder.MAX_RENDER_TARGETS));
        int generation = state.begin(new ChainTarget(0, 0, 0), ChainPreviewSemanticClass.CHAIN_LOCAL,
            ChainPreviewMeshBuilder.MAX_RENDER_TARGETS + 1);
        for (int index = 0; index < updates; index++) {
            Assert.assertTrue(state.addPreviewTarget(generation, new ChainTarget(index, 0, 0)));
        }

        Assert.assertTrue(state.addPreviewTarget(generation, new ChainTarget(0, 0, 0)));
        Assert.assertFalse(state.addPreviewTarget(generation, new ChainTarget(updates, 0, 0)));
        Assert.assertEquals(updates + 1, state.getMatchedCount());
        Assert.assertEquals(updates, state.getTargetSequence());
        Assert.assertEquals(updates, state.getTotalCount());
        int cursor = 0;
        while (cursor < updates) {
            TargetBatch batch = state.readTargets(generation, cursor, ChainPreviewState.MAX_TARGETS_PER_BATCH);
            Assert.assertTrue(batch.getRecords().size() <= ChainPreviewState.MAX_TARGETS_PER_BATCH);
            Assert.assertTrue(batch.getToSequence() > cursor);
            for (TargetRecord record : batch.getRecords()) {
                Assert.assertEquals(cursor, record.getSequence());
                Assert.assertEquals(new ChainTarget(cursor, 0, 0), record.getTarget());
                cursor++;
            }
            Assert.assertEquals(cursor, batch.getToSequence());
        }
        Assert.assertEquals(updates, cursor);

        int next = state.begin(new ChainTarget(0, 0, 0), ChainPreviewSemanticClass.CHAIN_LOCAL, 1);
        Assert.assertTrue(state.addPreviewTarget(next, new ChainTarget(0, 0, 0)));
        Assert.assertFalse("本代有效上限可以小于渲染硬顶",
            state.addPreviewTarget(next, new ChainTarget(1, 0, 0)));
    }

    @Test
    public void truncationReportExposesReasonCountsAndResetsWithGeneration() {
        ChainPreviewState state = new ChainPreviewState();
        int generation = state.begin(new ChainTarget(0, 0, 0));
        state.addPreviewTarget(generation, new ChainTarget(1, 0, 0));
        state.addPreviewTarget(generation, new ChainTarget(2, 0, 0));

        Assert.assertEquals(ChainPreviewState.TruncationReason.NONE, state.getTruncationReason());
        Assert.assertEquals(2, state.getTotalCount());
        Assert.assertEquals(0, state.getTruncatedCount());

        Assert.assertTrue(state.reportTruncation(
            generation, ChainPreviewState.TruncationReason.MAX_TARGETS, 0, 4096));
        Assert.assertEquals(ChainPreviewState.TruncationReason.MAX_TARGETS, state.getTruncationReason());
        Assert.assertEquals(0, state.getTruncatedCount());
        Assert.assertEquals(4096, state.getTotalCount());

        Assert.assertFalse("陈旧代不得写入截断", state.reportTruncation(
            generation - 1, ChainPreviewState.TruncationReason.HARD_CAP, 3, 5000));
        Assert.assertFalse("NONE 不是有效上报", state.reportTruncation(
            generation, ChainPreviewState.TruncationReason.NONE, 0, 1));
        Assert.assertEquals(4096, state.getTotalCount());

        state.clear();
        Assert.assertEquals(ChainPreviewState.TruncationReason.NONE, state.getTruncationReason());
        Assert.assertEquals(0, state.getTotalCount());
        Assert.assertEquals(0, state.getTruncatedCount());
    }

    @Test
    public void cancelPreviewDeactivatesGenerationNotifiesObserverAndKeepsReason() {
        ChainPreviewState state = new ChainPreviewState();
        final List<RenderChange> changes = new ArrayList<RenderChange>();
        ChainPreviewState.ObserverSubscription subscription = state.observe(new ChainPreviewState.Observer() {
            @Override
            public void onPreviewChanged(RenderChange change) {
                changes.add(change);
            }
        });
        int generation = state.begin(new ChainTarget(3, 3, 3));
        state.addPreviewTarget(generation, new ChainTarget(3, 3, 3));
        int observedBeforeCancel = changes.size();

        Assert.assertTrue(state.cancelPreview(
            generation, ChainPreviewState.CancelReason.REMOTE_TIMEOUT));
        Assert.assertFalse(state.isActive());
        Assert.assertEquals(ChainPreviewState.CancelReason.REMOTE_TIMEOUT, state.getCancelReason());
        Assert.assertEquals(1, changes.size() - observedBeforeCancel);
        Assert.assertFalse(changes.get(changes.size() - 1).isActive());
        Assert.assertTrue("取消是幂等的", !state.cancelPreview(
            generation, ChainPreviewState.CancelReason.REMOTE_UNAVAILABLE));
        Assert.assertEquals(ChainPreviewState.CancelReason.REMOTE_TIMEOUT, state.getCancelReason());

        int next = state.begin(new ChainTarget(4, 4, 4));
        Assert.assertTrue(state.isActive());
        Assert.assertEquals(ChainPreviewState.CancelReason.NONE, state.getCancelReason());
        Assert.assertEquals(ChainPreviewState.TruncationReason.NONE, state.getTruncationReason());
        Assert.assertFalse("新代开始后旧代取消不生效",
            state.cancelPreview(generation, ChainPreviewState.CancelReason.REMOTE_TIMEOUT));
        Assert.assertTrue(state.isActive());
        Assert.assertEquals(next, state.getGeneration());
        subscription.unsubscribe();
    }

    @Test
    public void semanticClassesFollowTargetOrderAppendSemanticsAndGenerationReset() {
        ChainPreviewState state = new ChainPreviewState();
        ChainTarget first = new ChainTarget(1, 1, 1);
        ChainTarget second = new ChainTarget(2, 2, 2);
        ChainTarget third = new ChainTarget(3, 3, 3);
        int generation = state.begin(first, ChainPreviewSemanticClass.CHAIN_LOCAL);
        state.addPreviewTarget(generation, first);
        state.addPreviewTarget(generation, second);

        TargetBatch batch = state.readTargets(generation, 0, ChainPreviewState.MAX_TARGETS_PER_BATCH);
        Assert.assertEquals(2, batch.getRecords().size());
        Assert.assertEquals(ChainPreviewSemanticClass.CHAIN_LOCAL, batch.getRecords().get(0).getSemanticClass());
        Assert.assertEquals(ChainPreviewSemanticClass.CHAIN_LOCAL, batch.getRecords().get(1).getSemanticClass());
        Assert.assertEquals(java.util.Arrays.asList(first, second), collect(batch));

        Assert.assertTrue("代内切换只影响后续追加目标",
            state.setSemanticClass(generation, ChainPreviewSemanticClass.REMOTE_PREDICTED));
        Assert.assertTrue(state.addPreviewTarget(generation, first));
        state.addPreviewTarget(generation, third);
        TargetBatch updated = state.readTargets(generation, 0, ChainPreviewState.MAX_TARGETS_PER_BATCH);
        Assert.assertEquals(3, updated.getRecords().size());
        Assert.assertEquals("重复命中保留首次类别",
            ChainPreviewSemanticClass.CHAIN_LOCAL, updated.getRecords().get(0).getSemanticClass());
        Assert.assertEquals("已记录目标类别不变",
            ChainPreviewSemanticClass.CHAIN_LOCAL, updated.getRecords().get(1).getSemanticClass());
        Assert.assertEquals(ChainPreviewSemanticClass.REMOTE_PREDICTED,
            updated.getRecords().get(2).getSemanticClass());
        Assert.assertEquals("已读批次不累积新记录", 2, batch.getRecords().size());

        int nextGeneration = state.begin(new ChainTarget(9, 9, 9), ChainPreviewSemanticClass.UNDEFINED);
        state.addPreviewTarget(nextGeneration, new ChainTarget(9, 9, 9));
        TargetBatch reset = state.readTargets(nextGeneration, 0, ChainPreviewState.MAX_TARGETS_PER_BATCH);
        Assert.assertEquals("跨代重置不累积", 1, reset.getRecords().size());
        Assert.assertEquals(ChainPreviewSemanticClass.UNDEFINED, reset.getRecords().get(0).getSemanticClass());

        state.clear();
        Assert.assertTrue(state.readTargets(state.getGeneration(), 0, 1).getRecords().isEmpty());
    }

    @Test
    public void semanticClassRejectsStaleGenerationAndNormalizesIllegalValues() {
        ChainPreviewState state = new ChainPreviewState();
        int generation = state.begin(new ChainTarget(0, 0, 0), 99);
        Assert.assertEquals("begin 返回当前代编号", generation, state.getGeneration());
        Assert.assertFalse("陈旧代不得切换类别",
            state.setSemanticClass(generation - 1, ChainPreviewSemanticClass.SUB_MODE_LOCAL));

        state.addPreviewTarget(generation, new ChainTarget(0, 0, 0));
        Assert.assertEquals("非法 begin 类别归 UNDEFINED",
            ChainPreviewSemanticClass.UNDEFINED,
            state.readTargets(generation, 0, 1).getRecords().get(0).getSemanticClass());

        int negative = state.begin(new ChainTarget(1, 0, 0), -7);
        state.addPreviewTarget(negative, new ChainTarget(1, 0, 0));
        Assert.assertEquals(ChainPreviewSemanticClass.UNDEFINED,
            state.readTargets(negative, 0, 1).getRecords().get(0).getSemanticClass());

        Assert.assertTrue(state.setSemanticClass(negative, ChainPreviewSemanticClass.EXECUTED));
        state.addPreviewTarget(negative, new ChainTarget(2, 0, 0));
        Assert.assertEquals(ChainPreviewSemanticClass.EXECUTED,
            state.readTargets(negative, 1, 1).getRecords().get(0).getSemanticClass());
    }

    /**
     * 真机分流口径：matchedCount 记录每次读取（含重复坐标），uniqueTargetCount 按坐标去重。
     * 若上游把同一坐标投喂 61 次，会出现 matched=61 / unique=1 —— HUD 正常但几何合法地只有 1 根。
     */
    @Test
    public void matchedCountKeepsReadsWhileUniqueTargetCountDeduplicatesPositions() {
        ChainPreviewState state = new ChainPreviewState();
        int generation = state.begin(new ChainTarget(0, 0, 0));
        for (int index = 0; index < 61; index++) {
            Assert.assertTrue(state.addPreviewTarget(generation, new ChainTarget(0, 0, 0)));
        }
        Assert.assertEquals("matchedCount 记录每次读取（含重复坐标）", 61, state.getMatchedCount());
        Assert.assertEquals("唯一坐标数必须为 1", 1, state.getUniqueTargetCount());
        Assert.assertEquals("日志只保留唯一目标", 1, state.readTargets(generation, 0, 1).getRecords().size());

        Assert.assertTrue(state.addPreviewTarget(generation, new ChainTarget(1, 0, 0)));
        Assert.assertEquals(62, state.getMatchedCount());
        Assert.assertEquals(2, state.getUniqueTargetCount());
    }

    private static List<ChainTarget> collect(TargetBatch batch) {
        List<ChainTarget> result = new ArrayList<ChainTarget>();
        for (TargetRecord record : batch.getRecords()) {
            result.add(record.getTarget());
        }
        return result;
    }
}
