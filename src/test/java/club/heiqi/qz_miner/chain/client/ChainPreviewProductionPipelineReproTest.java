package club.heiqi.qz_miner.chain.client;

import java.util.function.Supplier;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.chain.planner.ChainTarget;
import club.heiqi.qz_miner.parallel.ParallelTaskResult;
import club.heiqi.qz_miner.parallel.ParallelTickControl;
import club.heiqi.qz_miner.parallel.ParallelTickStage;
import club.heiqi.qz_miner.parallel.ParallelTickTask;

/**
 * 真机阻断缺陷现场复现（**生产 JVM 全链路**）：ChainPreviewState（61 个相邻目标逐个加入）
 * → 目标游标 → ChainPreviewRenderCache → 流式拓扑增量 → 场景原子提交与确认。
 *
 * <p>与 GL 无关；若本类全绿，则「只渲染一根条柱」不在 JVM 侧装配/发布链路，而在 GL 上传 /
 * 着色器 / 绘制侧。</p>
 */
public class ChainPreviewProductionPipelineReproTest {

    private static final int TARGET_COUNT = 61;

    @Test
    public void sixtyOneTargetsReachPublicationThroughRealRenderCache() throws Exception {
        assertPipelinePublishesFullVein(() -> new NeverYieldControl());
    }

    /** 生产形态：任务在分片安全点反复让出、续跑（ParallelTick 逐 tick 调度，逐片新预算）。 */
    @Test
    public void sixtyOneTargetsReachPublicationUnderChunkedYield() throws Exception {
        assertPipelinePublishesFullVein(() -> new YieldAfterChecksControl(5));
    }

    private static void assertPipelinePublishesFullVein(
            Supplier<ParallelTickControl> controls) throws Exception {
        ChainPreviewRenderCacheTest.Fixture f = new ChainPreviewRenderCacheTest.Fixture();
        int generation = f.begin(0);
        for (int x = 1; x < TARGET_COUNT; x++) {
            f.state.addPreviewTarget(generation, new ChainTarget(x, 0, 0));
        }
        Assert.assertEquals(TARGET_COUNT, f.state.getMatchedCount());
        drain(f, controls);
        Assert.assertEquals(TARGET_COUNT, f.scene.getMetadata().getVisibleTargetCount());
        Assert.assertEquals(TARGET_COUNT, f.state.getSceneSubmittedSequence());
        Assert.assertTrue(f.vertices() > 0);
        Assert.assertTrue(f.indices() > 0);
    }

    /**
     * 逐步生产模拟：每加入 1 个目标就跑完当前任务并消费发布，要求最终发布 = 全部 61 根条柱。
     * 这条路径覆盖「目标追加 → 局部页更新 → 场景提交确认」的真实节奏。
     */
    @Test
    public void incrementalProductionRevisionsPublishGrowingMesh() throws Exception {
        ChainPreviewRenderCacheTest.Fixture f = new ChainPreviewRenderCacheTest.Fixture();
        int generation = f.begin(0);
        for (int x = 1; x < TARGET_COUNT; x++) {
            f.state.addPreviewTarget(generation, new ChainTarget(x, 0, 0));
            ChainPreviewSceneUpdate update = f.drain();
            Assert.assertEquals("每次接纳的目标必须全部提交", x + 1, update.getVisibleTargetCount());
            Assert.assertEquals(x + 1, f.state.getSceneSubmittedSequence());
        }
        Assert.assertEquals(TARGET_COUNT, f.scene.getMetadata().getVisibleTargetCount());
    }

    /**
     * 反方向锁定（上游坐标重复机制）：同一坐标重复投喂 61 次 ⇒ HUD/匹配计数是 61，
     * 但几何按坐标去重后合法产出**1 根**。这条与
     * {@link #sixtyOneTargetsReachPublicationThroughRealRenderCache()}（61 互异坐标 ⇒ 61 根）
     * 一起把「计数正确但几何只有 1 根」的两种可能一次锁死。
     */
    @Test
    public void repeatedSameCoordinateYieldsSingleBarWithMatchedCountSixtyOne() throws Exception {
        ChainPreviewRenderCacheTest.Fixture f = new ChainPreviewRenderCacheTest.Fixture();
        int generation = f.state.begin(new ChainTarget(7, 64, -3));
        for (int index = 0; index < TARGET_COUNT; index++) {
            f.state.addPreviewTarget(generation, new ChainTarget(7, 64, -3));
        }
        Assert.assertEquals(TARGET_COUNT, f.state.getMatchedCount());
        Assert.assertEquals(1, f.state.getUniqueTargetCount());
        Assert.assertEquals(1, f.drain().getVisibleTargetCount());
        Assert.assertEquals("单根条柱每面独立顶点", 168, f.vertices());
    }

    private static void drain(ChainPreviewRenderCacheTest.Fixture f,
            Supplier<ParallelTickControl> controls) throws Exception {
        int ticks = 0;
        while (f.cursor < f.scheduler.tasks.size()) {
            ParallelTickTask task = f.scheduler.tasks.get(f.cursor++).task;
            ParallelTaskResult result;
            do {
                result = task.run(controls.get());
                ticks++;
            } while (result == ParallelTaskResult.YIELDED && ticks < 100000);
            Assert.assertEquals("分片任务必须完成", ParallelTaskResult.COMPLETED, result);
            ChainPreviewSceneUpdate update = f.cache.pollSceneUpdate();
            if (update != null) {
                f.commit(update);
            }
        }
        Assert.assertNull("确认后不得遗留交接事务", f.cache.pollSceneUpdate());
    }

    private static class NeverYieldControl implements ParallelTickControl {

        @Override
        public long getTickId() {
            return 1L;
        }

        @Override
        public ParallelTickStage getStage() {
            return ParallelTickStage.CLIENT_POST;
        }

        @Override
        public boolean isWindowOpen() {
            return true;
        }

        @Override
        public boolean isCancelRequested() {
            return false;
        }

        @Override
        public boolean shouldYield() {
            return false;
        }

        @Override
        public long getElapsedNanoTime() {
            return 0L;
        }

        @Override
        public String getCancelReason() {
            return "";
        }
    }

    private static final class YieldAfterChecksControl extends NeverYieldControl {

        private final int allowedChecks;
        private int checks;

        private YieldAfterChecksControl(int allowedChecks) {
            this.allowedChecks = allowedChecks;
        }

        @Override
        public boolean shouldYield() {
            return ++checks > allowedChecks;
        }
    }
}
