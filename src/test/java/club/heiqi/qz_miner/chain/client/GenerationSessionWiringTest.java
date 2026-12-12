package club.heiqi.qz_miner.chain.client;

import java.util.Arrays;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.StreamingGeneration;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.StreamingUpdate;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.VisualParameters;
import club.heiqi.qz_miner.chain.planner.ChainTarget;
import club.heiqi.qz_miner.parallel.ParallelTaskResult;
import club.heiqi.qz_miner.parallel.ParallelTickControl;
import club.heiqi.qz_miner.parallel.ParallelTickStage;
import club.heiqi.qz_miner.parallel.ParallelTickTask;

/** 流式拓扑生产接线：增量等价性、页锚点稳定、换代重置与确认背压。 */
public class GenerationSessionWiringTest {

    private static final float THICKNESS = 0.045F;
    private static final VisualParameters VISUALS = new VisualParameters(
        0.0D, 0.0D, 0.0D, 2.0D, 6.0D, 0.78F, 0.15F, THICKNESS);

    @Test
    public void incrementalExtendsMatchSingleShotOrientedPageGeometry() {
        List<ChainTarget> targets = Arrays.asList(
            new ChainTarget(0, 0, 0), new ChainTarget(3, 0, 0), new ChainTarget(6, 0, 0));
        StreamingGeneration single = new ChainPreviewMeshBuilder().beginStreamingGeneration();
        StreamingGeneration incremental = new ChainPreviewMeshBuilder().beginStreamingGeneration();
        java.util.Map<Integer, ChainPreviewMesh> pages = new java.util.TreeMap<Integer, ChainPreviewMesh>();
        for (int index = 0; index < targets.size(); index++) {
            Assert.assertTrue(single.append(targets.get(index), ChainPreviewSemanticClass.UNDEFINED, index));
            Assert.assertTrue(incremental.append(targets.get(index), ChainPreviewSemanticClass.UNDEFINED, index));
            StreamingUpdate update = incremental.beginUpdate(VISUALS, THICKNESS);
            Assert.assertTrue(update.advance(() -> false));
            Assert.assertEquals(index + 1, update.getVisibleTargetCount());
            for (ChainPreviewSceneUpdate.Page page : update.getChangedPages()) {
                if (page.getMesh().isEmpty()) {
                    pages.remove(page.getId());
                } else {
                    pages.put(page.getId(), page.getMesh());
                }
            }
        }
        StreamingUpdate full = single.beginUpdate(VISUALS, THICKNESS);
        Assert.assertTrue(full.advance(() -> false));
        Assert.assertEquals(full.getPageCount(), pages.size());
        for (ChainPreviewSceneUpdate.Page page : full.getChangedPages()) {
            Assert.assertNotNull(pages.get(page.getId()));
            ChainPreviewRenderCacheTest.assertPageEquivalent(page.getMesh(), pages.get(page.getId()));
        }
        Assert.assertEquals(3, incremental.getGenerationTargetCount());
    }

    @Test
    public void renderCacheKeepsAnchorInGenerationAndResetsOnNewGeneration() throws Exception {
        ChainPreviewRenderCacheTest.Fixture f = new ChainPreviewRenderCacheTest.Fixture();
        int firstGeneration = f.begin(0);
        f.drain();
        StreamingGeneration first = f.topology();
        java.util.Map<Integer, int[]> anchors = new java.util.HashMap<Integer, int[]>();
        for (club.heiqi.qz_miner.chain.client.render.ChainPreviewScene.Page page : f.scene.pages()) {
            ChainPreviewMesh mesh = page.getMesh();
            anchors.put(page.getId(), new int[] {mesh.getOriginX(), mesh.getOriginY(), mesh.getOriginZ()});
        }
        f.state.addPreviewTarget(firstGeneration, new ChainTarget(3, 0, 0));
        Assert.assertEquals(2, f.drain().getVisibleTargetCount());
        Assert.assertSame("同代继续使用同一流式拓扑", first, f.topology());
        for (club.heiqi.qz_miner.chain.client.render.ChainPreviewScene.Page page : f.scene.pages()) {
            int[] anchor = anchors.get(page.getId());
            if (anchor != null) {
                ChainPreviewMesh mesh = page.getMesh();
                Assert.assertArrayEquals(anchor, new int[] {mesh.getOriginX(), mesh.getOriginY(), mesh.getOriginZ()});
            }
        }
        int secondGeneration = f.begin(40);
        Assert.assertNotEquals(firstGeneration, secondGeneration);
        ChainPreviewSceneUpdate next = f.drain();
        Assert.assertEquals(secondGeneration, next.getGeneration());
        Assert.assertEquals(0L, next.getBaseRevision());
        Assert.assertEquals(1, next.getVisibleTargetCount());
        Assert.assertNotSame(first, f.topology());
        Assert.assertTrue(first.isDisposed());
        ChainPreviewRenderCacheTest.assertSingleTargetBounds(f, 40, 0, 0);
    }

    @Test
    public void unconsumedPublicationIsReplacedByNewerIncrementalBuild() throws Exception {
        ChainPreviewRenderCacheTest.Fixture f = new ChainPreviewRenderCacheTest.Fixture();
        int generation = f.begin(0);
        f.work();
        StreamingGeneration topology = f.topology();
        f.state.addPreviewTarget(generation, new ChainTarget(3, 0, 0));
        f.work();
        Assert.assertSame(topology, f.topology());
        Assert.assertEquals(2, topology.getGenerationTargetCount());
        ChainPreviewSceneUpdate first = f.cache.pollSceneUpdate();
        Assert.assertNotNull(first);
        Assert.assertEquals("未确认事务不可被覆盖", 1, first.getTargetSequence());
        Assert.assertNull(f.cache.pollSceneUpdate());
        f.cache.acknowledgeScene(first.getLifecycleEpoch() + 1L, generation, first.getSceneRevision());
        Assert.assertEquals("错误确认不得推进提交水位", 0, f.state.getSceneSubmittedSequence());
        f.work();
        Assert.assertNull("错误确认不得释放下一事务", f.cache.pollSceneUpdate());
        f.commit(first);
        ChainPreviewSceneUpdate advanced = f.drain();
        Assert.assertEquals(first.getSceneRevision(), advanced.getBaseRevision());
        Assert.assertEquals(2, advanced.getVisibleTargetCount());
        Assert.assertEquals(2, f.state.getSceneSubmittedSequence());
        Assert.assertNull(f.cache.pollSceneUpdate());
    }

    @Test
    public void sameSliceChurnRebuildsIncrementallyWithoutAccumulation() throws Exception {
        final ChainPreviewRenderCacheTest.Fixture f = new ChainPreviewRenderCacheTest.Fixture();
        final int generation = f.begin(0);
        f.work();
        StreamingGeneration topology = f.topology();
        f.state.addPreviewTarget(generation, new ChainTarget(3, 0, 0));
        final int[] churn = {0};
        HookControl control = new HookControl(new Runnable() {
            @Override
            public void run() {
                if (churn[0] < 4) {
                    churn[0]++;
                    f.state.addPreviewTarget(generation, new ChainTarget(3 + churn[0] * 3, 0, 0));
                }
            }
        });
        ParallelTickTask worker = f.scheduler.tasks.get(f.cursor++).task;
        Assert.assertEquals(ParallelTaskResult.COMPLETED, worker.run(control));
        Assert.assertEquals(4, churn[0]);
        Assert.assertSame(topology, f.topology());
        Assert.assertEquals(2 + churn[0], topology.getGenerationTargetCount());
        ChainPreviewSceneUpdate first = f.cache.pollSceneUpdate();
        Assert.assertNotNull(first);
        Assert.assertEquals(1, first.getTargetSequence());
        f.commit(first);
        ChainPreviewSceneUpdate latest = f.drain();
        Assert.assertEquals(first.getSceneRevision(), latest.getBaseRevision());
        Assert.assertEquals(2 + churn[0], latest.getTargetSequence());
        Assert.assertEquals(2 + churn[0], latest.getVisibleTargetCount());
        Assert.assertNull(f.cache.pollSceneUpdate());
    }

    /** 每次被询问 shouldYield 时触发一次钩子（不 yield）：模拟同帧内连续到达的状态变更。 */
    private static final class HookControl implements ParallelTickControl {

        private final Runnable hook;

        private HookControl(Runnable hook) {
            this.hook = hook;
        }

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
            hook.run();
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

}
