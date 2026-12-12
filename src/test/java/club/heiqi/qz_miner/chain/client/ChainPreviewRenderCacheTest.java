package club.heiqi.qz_miner.chain.client;

import java.util.ArrayList;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.Config;
import club.heiqi.qz_miner.chain.planner.ChainTarget;
import club.heiqi.qz_miner.config.PreviewFadeMode;
import club.heiqi.qz_miner.config.PreviewRenderBackend;
import club.heiqi.qz_miner.parallel.ParallelTaskResult;
import club.heiqi.qz_miner.parallel.ParallelTickControl;
import club.heiqi.qz_miner.parallel.ParallelTickStage;
import club.heiqi.qz_miner.parallel.ParallelTickSubscription;
import club.heiqi.qz_miner.parallel.ParallelTickTask;

public class ChainPreviewRenderCacheTest {

    @Test
    public void observerCoalescesDirtyChangesAndWorkerResumesAfterDeadlineYield() throws Exception {
        Fixture f = new Fixture();
        Assert.assertEquals(0, f.scheduler.tasks.size());
        int generation = f.begin(0);
        Assert.assertNull("begin 不制造空占位事务", f.cache.pollSceneUpdate());
        f.state.addPreviewTarget(generation, new ChainTarget(1, 0, 0));
        Assert.assertEquals(1, f.scheduler.tasks.size());
        ParallelTickTask task = f.scheduler.tasks.get(0).task;
        Assert.assertEquals(ParallelTaskResult.YIELDED, task.run(new YieldAfterChecksControl(5)));
        Assert.assertNull(f.cache.pollSceneUpdate());
        ChainPreviewSceneUpdate update = f.drain();
        Assert.assertEquals(generation, update.getGeneration());
        Assert.assertEquals(2, update.getVisibleTargetCount());
        Assert.assertEquals(2, f.state.getSceneSubmittedSequence());
    }

    @Test
    public void attachingToAlreadyActiveStateBuildsExistingPersistentSnapshot() throws Exception {
        ChainPreviewState state = new ChainPreviewState();
        int generation = state.begin(new ChainTarget(3, 4, 5));
        state.addPreviewTarget(generation, new ChainTarget(3, 4, 5));
        Fixture f = new Fixture(state);
        Assert.assertEquals(1, f.scheduler.tasks.size());
        Assert.assertEquals(1, f.drain().getVisibleTargetCount());
        Assert.assertEquals(1, state.getSceneSubmittedSequence());
    }

    @Test
    public void activePreviewRequestsDistanceRefreshAtMostOneSecondApart() throws Exception {
        Fixture f = new Fixture();
        f.begin(0);
        f.drain();
        f.backend.cpuColors = true;
        java.util.Map<Integer, ChainPreviewMesh> topology = f.pageMeshes();
        ChainPreviewMeshBuilder.StreamingGeneration session = f.topology();
        long rebuilds = f.counters.getRebuilds();
        long uploads = f.counters.getUploads();
        f.cache.refreshForCamera(1.0D, 2.0D, 3.0D, 0L);
        Assert.assertEquals(2, f.scheduler.tasks.size());
        ChainPreviewSceneUpdate first = f.drain();
        Assert.assertSame(session, f.topology());
        assertColorRefresh(f, topology, first, rebuilds, uploads, 1.0D, 2.0D, 3.0D);
        f.cache.refreshForCamera(2.0D, 3.0D, 4.0D, ChainPreviewRenderCache.EFFECT_REFRESH_INTERVAL_NANOS - 1L);
        Assert.assertEquals(2, f.scheduler.tasks.size());
        f.cache.refreshForCamera(2.0D, 3.0D, 4.0D, ChainPreviewRenderCache.EFFECT_REFRESH_INTERVAL_NANOS);
        Assert.assertEquals(3, f.scheduler.tasks.size());
        Assert.assertTrue(f.drain().getVisualRevision() > first.getVisualRevision());
    }

    @Test
    public void inFlightVisualRefreshesCoalesceBehindCompletedTopology() throws Exception {
        Fixture f = new Fixture();
        f.begin(0);
        ParallelTickTask task = f.scheduler.tasks.get(0).task;
        Assert.assertEquals(ParallelTaskResult.YIELDED, task.run(new YieldAfterChecksControl(4)));
        for (int index = 0; index < 3; index++) {
            f.cache.refreshForCamera(100.0D * (index + 1), 0.0D, 0.0D,
                ChainPreviewRenderCache.EFFECT_REFRESH_INTERVAL_NANOS * index);
        }
        f.work();
        ChainPreviewSceneUpdate topology = f.cache.pollSceneUpdate();
        f.commit(topology);
        f.backend.cpuColors = true;
        java.util.Map<Integer, ChainPreviewMesh> pages = f.pageMeshes();
        ChainPreviewMeshBuilder.StreamingGeneration session = f.topology();
        long rebuilds = f.counters.getRebuilds();
        long uploads = f.counters.getUploads();
        ChainPreviewSceneUpdate recolor = f.drain();
        Assert.assertTrue(recolor.getVisualRevision() > topology.getVisualRevision());
        Assert.assertSame(session, f.topology());
        assertColorRefresh(f, pages, recolor, rebuilds, uploads, 300.0D, 0.0D, 0.0D);
    }

    @Test
    public void lifecycleResetDetachesOldTaskAndOldGenerationCannotPublish() throws Exception {
        Fixture f = new Fixture();
        f.begin(0);
        ParallelTickTask oldTask = f.scheduler.tasks.get(0).task;
        Assert.assertEquals(ParallelTaskResult.YIELDED, oldTask.run(new YieldAfterChecksControl(4)));
        f.cache.resetForLifecycle();
        Assert.assertEquals(1, f.scheduler.cancelCount);
        long epoch = f.cache.getLifecycleEpoch();
        Assert.assertNull(f.cache.pollSceneUpdate());
        f.state.clear();
        int generation = f.begin(10);
        Assert.assertEquals(ParallelTaskResult.TERMINATED, oldTask.run(new NeverYieldControl()));
        ChainPreviewSceneUpdate update = f.drain();
        Assert.assertEquals(epoch, update.getLifecycleEpoch());
        Assert.assertEquals(generation, update.getGeneration());
        Assert.assertEquals(1, update.getVisibleTargetCount());
        assertSingleTargetBounds(f, 10, 0, 0);
    }

    @Test
    public void generationReplacementDuringBuildCannotPublishOldMesh() throws Exception {
        final Fixture f = new Fixture();
        f.begin(0);
        ParallelTickTask task = f.scheduler.tasks.get(0).task;
        ParallelTickControl replacing = new NeverYieldControl() {
            private int checks;
            @Override
            public boolean shouldYield() {
                if (++checks == 2) {
                    f.state.clear();
                    int generation = f.state.begin(new ChainTarget(30, 40, 50));
                    f.state.addPreviewTarget(generation, new ChainTarget(30, 40, 50));
                    Assert.assertNull(f.cache.pollSceneUpdate());
                }
                return false;
            }
        };
        Assert.assertEquals(ParallelTaskResult.TERMINATED, task.run(replacing));
        ChainPreviewSceneUpdate update = f.drain();
        Assert.assertEquals(f.state.getGeneration(), update.getGeneration());
        Assert.assertEquals(1, update.getVisibleTargetCount());
        assertSingleTargetBounds(f, 30, 40, 50);
        Assert.assertEquals("新代由独立 worker 接管", 2, f.scheduler.tasks.size());
    }

    @Test
    public void cancelledSuspendedWorkerCannotPublishOrScheduleAgain() throws Exception {
        Fixture f = new Fixture();
        f.begin(0);
        ParallelTickTask task = f.scheduler.tasks.get(0).task;
        Assert.assertEquals(ParallelTaskResult.YIELDED, task.run(new YieldAfterChecksControl(4)));
        Assert.assertEquals(ParallelTaskResult.TERMINATED, task.run(new NeverYieldControl() {
            @Override
            public boolean isCancelRequested() {
                return true;
            }
        }));
        task.cleanupAfterTermination();
        Assert.assertNull(f.cache.pollSceneUpdate());
        Assert.assertEquals("取消收尾不得重新调度", 1, f.scheduler.tasks.size());
    }

    @Test
    public void resetDuringSchedulerRegistrationCancelsLostSubscriptionAndAllowsReplacement() {
        ChainPreviewState state = new ChainPreviewState();
        final RecordingScheduler scheduler = new RecordingScheduler();
        final ChainPreviewRenderCache cache = cache(state, scheduler);
        cache.observeState();
        scheduler.onSchedule = new Runnable() {
            @Override
            public void run() {
                scheduler.onSchedule = null;
                cache.resetForLifecycle();
            }
        };

        state.begin(new ChainTarget(0, 0, 0));
        Assert.assertEquals(1, scheduler.tasks.size());
        Assert.assertEquals(1, scheduler.cancelCount);
        state.addPreviewTarget(state.getGeneration(), new ChainTarget(0, 0, 0));
        Assert.assertEquals("same generation must stay behind lifecycle fence", 1, scheduler.tasks.size());

        state.clear();
        state.begin(new ChainTarget(1, 1, 1));
        state.addPreviewTarget(state.getGeneration(), new ChainTarget(1, 1, 1));
        Assert.assertEquals(2, scheduler.tasks.size());
    }

    @Test
    public void unacknowledgedSceneKeepsTransactionWhileCandidateCoalesces() throws Exception {
        Fixture f = new Fixture();
        int generation = f.begin(0);
        f.work();
        f.state.addPreviewTarget(generation, new ChainTarget(1, 0, 0));
        f.work();
        f.state.addPreviewTarget(generation, new ChainTarget(2, 0, 0));
        f.work();
        Assert.assertEquals("未确认仍可完成后续拓扑装配", 3, f.topology().getGenerationTargetCount());
        ChainPreviewSceneUpdate first = f.cache.pollSceneUpdate();
        Assert.assertNotNull(first);
        Assert.assertEquals("已交接事务不可被候选覆盖", 1, first.getTargetSequence());
        Assert.assertNull("只有一个待确认事务", f.cache.pollSceneUpdate());
        Assert.assertEquals(0, f.state.getSceneSubmittedSequence());
        f.commit(first);
        ChainPreviewSceneUpdate latest = f.drain();
        Assert.assertEquals(first.getSceneRevision(), latest.getBaseRevision());
        Assert.assertEquals(3, latest.getVisibleTargetCount());
        Assert.assertEquals(3, f.state.getSceneSubmittedSequence());
        Assert.assertNull(f.cache.pollSceneUpdate());
    }

    @Test
    public void consumedPublicationWithoutPendingWorkDoesNotEnqueueIdleWorker() throws Exception {
        Fixture f = new Fixture();
        f.begin(5);
        f.drain();
        Assert.assertEquals(1, f.scheduler.tasks.size());
        Assert.assertNull(f.cache.pollSceneUpdate());
        Assert.assertEquals(1, f.scheduler.tasks.size());
    }

    @Test
    public void backendIdReferenceChangeRefreshesSnapshotOnNextFrameWithoutRebuildWhenUnchanged() {
        ChainPreviewState state = new ChainPreviewState();
        RecordingScheduler scheduler = new RecordingScheduler();
        PreviewRenderBackend original = Config.clientPreviewRenderBackend;
        try {
            Config.clientPreviewRenderBackend = PreviewRenderBackend.LEGACY;
            ChainPreviewRenderCache cache = cache(state, scheduler);
            Assert.assertEquals("legacy", cache.getVisualSettings().getRenderBackendId());

            cache.refreshForCamera(0.0D, 0.0D, 0.0D, 1000000L);
            ChainPreviewVisualSettings before = cache.getVisualSettings();
            Assert.assertEquals("legacy", before.getRenderBackendId());

            cache.refreshForCamera(0.0D, 0.0D, 0.0D, 1000001L);
            Assert.assertSame(
                "后端引用未变且未到 1 Hz 采样点时不得重建快照",
                before,
                cache.getVisualSettings());

            Config.clientPreviewRenderBackend = PreviewRenderBackend.SHADER;
            cache.refreshForCamera(0.0D, 0.0D, 0.0D, 1000002L);
            ChainPreviewVisualSettings refreshed = cache.getVisualSettings();
            Assert.assertNotSame(before, refreshed);
            Assert.assertEquals("后端热切换必须下一帧生效", "shader", refreshed.getRenderBackendId());
        } finally {
            Config.clientPreviewRenderBackend = original;
        }
    }

    @Test
    public void signalFadeModeRefreshesOnThresholdOrFallbackWhileTimerStaysOnOneHertz() throws Exception {
        final long millis = 1000000L;
        PreviewFadeMode original = Config.clientPreviewFadeMode;
        try {
            Config.clientPreviewFadeMode = PreviewFadeMode.SIGNAL;
            Fixture f = new Fixture();
            f.begin(0);
            f.drain();
            Assert.assertEquals("signal", f.cache.getVisualSettings().getFadeModeId());
            long t0 = millis;
            f.cache.refreshForCamera(10.0D, 0.0D, 0.0D, t0);
            Assert.assertEquals(2, f.scheduler.tasks.size());
            f.drain();
            ChainPreviewVisualSettings settings = f.cache.getVisualSettings();
            f.cache.refreshForCamera(10.1D, 0.0D, 0.0D, t0 + millis);
            f.cache.refreshForCamera(10.1D, 0.0D, 0.0D, t0 + 249L * millis);
            Assert.assertEquals(2, f.scheduler.tasks.size());
            Assert.assertSame(settings, f.cache.getVisualSettings());
            f.cache.refreshForCamera(10.61D, 0.0D, 0.0D, t0 + 250L * millis);
            Assert.assertEquals(3, f.scheduler.tasks.size());
            f.drain();
            f.cache.refreshForCamera(10.61D, 0.0D, 0.0D, t0 + 499L * millis);
            Assert.assertEquals(3, f.scheduler.tasks.size());
            f.cache.refreshForCamera(10.61D, 0.0D, 0.0D, t0 + 500L * millis);
            Assert.assertEquals(4, f.scheduler.tasks.size());
            f.drain();
            Config.clientPreviewFadeMode = PreviewFadeMode.TIMER;
            Fixture timer = new Fixture();
            timer.begin(2);
            timer.drain();
            Assert.assertEquals("timer", timer.cache.getVisualSettings().getFadeModeId());
            timer.cache.refreshForCamera(0.0D, 0.0D, 0.0D, 0L);
            Assert.assertEquals(2, timer.scheduler.tasks.size());
            timer.drain();
            timer.cache.refreshForCamera(100.0D, 0.0D, 0.0D, 500L * millis);
            Assert.assertEquals(2, timer.scheduler.tasks.size());
            timer.cache.refreshForCamera(100.0D, 0.0D, 0.0D, 1000L * millis);
            Assert.assertEquals(3, timer.scheduler.tasks.size());
            timer.drain();
        } finally {
            Config.clientPreviewFadeMode = original;
        }
    }

    @Test
    public void semanticClassesReachBuilderAuxForEveryLocalAndRemoteClass() throws Exception {
        for (int semanticClass : new int[] {ChainPreviewSemanticClass.CHAIN_LOCAL,
                ChainPreviewSemanticClass.SUB_MODE_LOCAL, ChainPreviewSemanticClass.REMOTE_PREDICTED,
                ChainPreviewSemanticClass.UNDEFINED}) {
            Fixture f = new Fixture();
            int generation = f.state.begin(new ChainTarget(0, 0, 0), semanticClass);
            f.state.addPreviewTarget(generation, new ChainTarget(0, 0, 0));
            f.drain();
            for (ChainPreviewMesh mesh : f.meshes()) {
                Assert.assertTrue(mesh.isAuxAvailable());
                byte[] aux = mesh.getAux();
                Assert.assertTrue(aux.length >= 4);
                for (int offset = 0; offset < aux.length; offset += 4) {
                    Assert.assertEquals(semanticClass, aux[offset] & 0xFF);
                }
            }
        }
    }

    @Test
    public void progressiveTargetsEveryRevisionPublishesAndFinalMeshHoldsAllTargets() throws Exception {
        Fixture f = new Fixture();
        int generation = f.begin(0);
        ChainPreviewSceneUpdate previous = f.drain();
        Assert.assertEquals(1, previous.getVisibleTargetCount());
        int publications = 0;
        for (int index = 1; index < 61; index++) {
            f.state.addPreviewTarget(generation, new ChainTarget(index * 3, 0, 0));
            ChainPreviewSceneUpdate update = f.drain();
            Assert.assertEquals(previous.getSceneRevision(), update.getBaseRevision());
            Assert.assertEquals(index + 1, update.getVisibleTargetCount());
            Assert.assertEquals(index + 1, f.state.getSceneSubmittedSequence());
            previous = update;
            publications++;
        }
        Assert.assertEquals(60, publications);
        Assert.assertEquals(61, previous.getVisibleTargetCount());
        Assert.assertNull(f.cache.pollSceneUpdate());
    }

    @Test
    public void suspendedBuildOverManyRevisionsRebuildsToLatestBeforeCompletion() throws Exception {
        final Fixture f = new Fixture();
        int generation = f.begin(0);
        ParallelTickTask task = f.scheduler.tasks.get(0).task;
        Assert.assertEquals(ParallelTaskResult.YIELDED, task.run(new YieldAfterChecksControl(1)));
        for (int index = 1; index < 61; index++) {
            f.state.addPreviewTarget(generation, new ChainTarget(index * 3, 0, 0));
        }
        f.work();
        ChainPreviewSceneUpdate first = f.cache.pollSceneUpdate();
        Assert.assertNotNull(first);
        Assert.assertEquals("首个安全量子先交付一个目标", 1, first.getTargetSequence());
        Assert.assertEquals("确认背压不得阻断目标装配", 61, f.topology().getGenerationTargetCount());
        f.commit(first);
        ChainPreviewSceneUpdate latest = f.drain();
        Assert.assertEquals(61, latest.getTargetSequence());
        Assert.assertEquals(61, latest.getVisibleTargetCount());
        Assert.assertNull(f.cache.pollSceneUpdate());
    }

    @Test
    public void productionPerTickYieldBudgetsPublishFullMesh() throws Exception {
        Fixture f = new Fixture();
        int generation = f.begin(0);
        for (int x = 1; x < 61; x++) {
            f.state.addPreviewTarget(generation, new ChainTarget(x, 0, 0));
        }
        int ticks = 0;
        while (f.cursor < f.scheduler.tasks.size()) {
            ParallelTickTask task = f.scheduler.tasks.get(f.cursor++).task;
            ParallelTaskResult result;
            do {
                result = task.run(new YieldAfterChecksControl(2));
                ticks++;
            } while (result == ParallelTaskResult.YIELDED && ticks < 10000);
            Assert.assertEquals("每 tick 重置预算后必须收敛", ParallelTaskResult.COMPLETED, result);
            ChainPreviewSceneUpdate update = f.cache.pollSceneUpdate();
            if (update != null) {
                f.commit(update);
            }
        }
        Assert.assertEquals(61, f.scene.getMetadata().getTargetSequence());
        Assert.assertEquals(61, f.scene.getMetadata().getVisibleTargetCount());
        Assert.assertTrue(f.indices() > 0);
    }

    @Test
    public void previewDiagnosticsExposeMatchedUniqueAndSubmittedCounts() throws Exception {
        Fixture f = new Fixture();
        int generation = f.begin(0);
        for (int index = 1; index < 61; index++) {
            f.state.addPreviewTarget(generation, new ChainTarget(0, 0, 0));
        }
        ChainPreviewSceneUpdate update = f.drain();
        Assert.assertEquals(generation, update.getGeneration());
        Assert.assertEquals(61, f.state.getMatchedCount());
        Assert.assertEquals(1, f.state.getUniqueTargetCount());
        Assert.assertEquals(1, update.getTargetSequence());
        Assert.assertEquals(1, update.getVisibleTargetCount());
        Assert.assertTrue(f.indices() > 0);
        Assert.assertTrue(f.counters.getUploads() > 0);
        Assert.assertEquals(1, f.state.getSceneSubmittedTargetCount());
    }

    @Test
    public void previewDiagnosticsStayOffUnlessSystemPropertyEnabled() {
        String property = ChainPreviewRenderCache.DIAGNOSTICS_PROPERTY;
        Assert.assertEquals("qz_miner.preview.diagnostics", property);
        String previous = System.getProperty(property);
        try {
            System.clearProperty(property);
            Assert.assertFalse("默认必须关闭", ChainPreviewRenderCache.previewDiagnosticsEnabled());
            System.setProperty(property, "true");
            Assert.assertTrue("属性打开即开启", ChainPreviewRenderCache.previewDiagnosticsEnabled());
            System.setProperty(property, "false");
            Assert.assertFalse("属性 false 必须关闭", ChainPreviewRenderCache.previewDiagnosticsEnabled());
        } finally {
            if (previous == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previous);
            }
        }
    }

    /** 页内索引是存储布局；按有向四边形保留全部属性和重数，忽略图元追加造成的编号差异。 */
    static void assertPageEquivalent(ChainPreviewMesh expected, ChainPreviewMesh actual) {
        Assert.assertEquals(expected.getOriginX(), actual.getOriginX());
        Assert.assertEquals(expected.getOriginY(), actual.getOriginY());
        Assert.assertEquals(expected.getOriginZ(), actual.getOriginZ());
        Assert.assertEquals(expected.getVertexCount(), actual.getVertexCount());
        Assert.assertEquals(expected.getIndexCount(), actual.getIndexCount());
        Assert.assertEquals(expected.getBlockCount(), actual.getBlockCount());
        Assert.assertEquals(expected.getCulledTargetCount(), actual.getCulledTargetCount());
        Assert.assertEquals(expected.isTruncated(), actual.isTruncated());
        Assert.assertEquals(orientedQuads(expected), orientedQuads(actual));
    }

    private static List<List<Integer>> orientedQuads(ChainPreviewMesh mesh) {
        float[] positions = mesh.getVertices();
        float[] colors = mesh.getColors();
        byte[] aux = mesh.getAux();
        byte[] directions = mesh.getDirections();
        int[] indices = mesh.getIndices();
        Assert.assertTrue(mesh.isAuxAvailable());
        Assert.assertTrue(mesh.isDirectionAvailable());
        Assert.assertEquals(mesh.getVertexCount() * 3, positions.length);
        Assert.assertEquals(mesh.getVertexCount() * 4, colors.length);
        Assert.assertEquals(mesh.getVertexCount() * 4, aux.length);
        Assert.assertEquals(mesh.getVertexCount() * 4, directions.length);
        club.heiqi.qz_miner.chain.client.verify.VerifyMeshAudit.Report audit =
            club.heiqi.qz_miner.chain.client.verify.VerifyMeshAudit.audit(mesh);
        Assert.assertEquals(0, audit.indexOutOfRange);
        Assert.assertEquals(0, audit.indexCountNotQuadAligned);
        Assert.assertEquals(0, audit.unusedVertex);
        List<List<Integer>> quads = new ArrayList<List<Integer>>();
        for (int offset = 0; offset < indices.length; offset += 4) {
            List<Integer> quad = new ArrayList<Integer>();
            for (int corner = 0; corner < 4; corner++) {
                int vertex = indices[offset + corner];
                for (int axis = 0; axis < 3; axis++) {
                    quad.add(Float.floatToIntBits(positions[vertex * 3 + axis]));
                }
                for (int component = 0; component < 4; component++) {
                    quad.add(Float.floatToIntBits(colors[vertex * 4 + component]));
                    quad.add(aux[vertex * 4 + component] & 0xFF);
                    quad.add(directions[vertex * 4 + component] & 0xFF);
                }
            }
            quads.add(quad);
        }
        quads.sort((left, right) -> {
            for (int component = 0; component < left.size(); component++) {
                int order = Integer.compare(left.get(component), right.get(component));
                if (order != 0) {
                    return order;
                }
            }
            return 0;
        });
        return quads;
    }

    private static void assertColorRefresh(Fixture f, java.util.Map<Integer, ChainPreviewMesh> before,
            ChainPreviewSceneUpdate update, long rebuilds, long uploads,
            double cameraX, double cameraY, double cameraZ) {
        Assert.assertFalse(update.getPages().isEmpty());
        Assert.assertEquals("纯颜色刷新不得上传拓扑", rebuilds, f.counters.getRebuilds());
        Assert.assertEquals("每个变化页只上传一次颜色", uploads + update.getPages().size(), f.counters.getUploads());
        Assert.assertEquals("后端拓扑准备次数必须与实际拓扑上传一致", rebuilds, f.backend.topologyPrepares);
        Assert.assertEquals("后端颜色准备次数必须与颜色上传一致",
            f.counters.getUploads() - rebuilds, f.backend.colorPrepares);
        Assert.assertEquals(before.keySet(), f.pageMeshes().keySet());
        ChainPreviewMeshBuilder.VisualParameters visuals =
            f.cache.getVisualSettings().meshParameters(cameraX, cameraY, cameraZ);
        for (ChainPreviewSceneUpdate.Page change : update.getPages()) {
            Assert.assertFalse("颜色事务不能标记拓扑变化", change.isTopologyChanged());
            ChainPreviewMesh previous = before.get(change.getId());
            ChainPreviewMesh next = f.pageMeshes().get(change.getId());
            Assert.assertNotNull(previous);
            Assert.assertSame(change.getMesh(), next);
            Assert.assertEquals(previous.getOriginX(), next.getOriginX());
            Assert.assertEquals(previous.getOriginY(), next.getOriginY());
            Assert.assertEquals(previous.getOriginZ(), next.getOriginZ());
            Assert.assertArrayEquals(previous.getVertices(), next.getVertices(), 0.0F);
            Assert.assertArrayEquals(previous.getIndices(), next.getIndices());
            Assert.assertArrayEquals(previous.getAux(), next.getAux());
            Assert.assertArrayEquals(previous.getDirections(), next.getDirections());
            float[] positions = next.getVertices();
            float[] oldColors = previous.getColors();
            float[] colors = next.getColors();
            Assert.assertEquals(oldColors.length, colors.length);
            for (int vertex = 0; vertex < next.getVertexCount(); vertex++) {
                for (int channel = 0; channel < 3; channel++) {
                    Assert.assertEquals(oldColors[vertex * 4 + channel], colors[vertex * 4 + channel], 0.0F);
                }
                Assert.assertEquals(visuals.alphaFor(
                    next.getOriginX() + (double) positions[vertex * 3],
                    next.getOriginY() + (double) positions[vertex * 3 + 1],
                    next.getOriginZ() + (double) positions[vertex * 3 + 2]), colors[vertex * 4 + 3], 0.0F);
            }
        }
    }
    static void assertSingleTargetBounds(Fixture f, int x, int y, int z) {
        ChainPreviewMeshBuilder.StreamingGeneration control = new ChainPreviewMeshBuilder().beginStreamingGeneration();
        Assert.assertTrue(control.append(new ChainTarget(x, y, z), ChainPreviewSemanticClass.UNDEFINED, 0L));
        ChainPreviewMeshBuilder.StreamingUpdate update = control.beginUpdate(
            f.cache.getVisualSettings().meshParameters(0.0D, 0.0D, 0.0D),
            f.cache.getVisualSettings().getBarThickness());
        Assert.assertTrue(update.advance(() -> false));
        java.util.Map<Integer, ChainPreviewMesh> expected = new java.util.HashMap<Integer, ChainPreviewMesh>();
        for (ChainPreviewSceneUpdate.Page page : update.getChangedPages()) {
            if (!page.getMesh().isEmpty()) {
                expected.put(page.getId(), page.getMesh());
            }
        }
        int count = 0;
        for (club.heiqi.qz_miner.chain.client.render.ChainPreviewScene.Page page : f.scene.pages()) {
            ChainPreviewMesh actual = page.getMesh();
            ChainPreviewMesh reference = expected.get(page.getId());
            Assert.assertNotNull(reference);
            Assert.assertEquals(reference.getOriginX(), actual.getOriginX());
            Assert.assertEquals(reference.getOriginY(), actual.getOriginY());
            Assert.assertEquals(reference.getOriginZ(), actual.getOriginZ());
            Assert.assertArrayEquals(reference.getVertices(), actual.getVertices(), 0.0F);
            Assert.assertArrayEquals(reference.getIndices(), actual.getIndices());
            Assert.assertArrayEquals(reference.getAux(), actual.getAux());
            count++;
        }
        Assert.assertEquals(expected.size(), count);
    }
    /** 复用生产页场景提交；仅以无 GL 后端替代资源分配，确认发生在原子提交之后。 */
    static final class Fixture {
        final ChainPreviewState state;
        final RecordingScheduler scheduler = new RecordingScheduler();
        final ChainPreviewRenderCache cache;
        final club.heiqi.qz_miner.chain.client.render.ChainPreviewScene scene =
            new club.heiqi.qz_miner.chain.client.render.ChainPreviewScene();
        final club.heiqi.qz_miner.chain.client.render.ChainPreviewScaleCounters counters =
            new club.heiqi.qz_miner.chain.client.render.ChainPreviewScaleCounters();
        final MemoryBackend backend = new MemoryBackend();
        int cursor;
        Fixture() {
            this(new ChainPreviewState());
        }
        Fixture(ChainPreviewState state) {
            this.state = state;
            cache = new ChainPreviewRenderCache(state, new ChainPreviewMeshBuilder(), scheduler);
            cache.observeState();
        }
        int begin(int x) {
            int generation = state.begin(new ChainTarget(x, 0, 0));
            state.addPreviewTarget(generation, new ChainTarget(x, 0, 0));
            return generation;
        }
        void work() throws Exception {
            while (cursor < scheduler.tasks.size()) {
                ScheduledTask scheduled = scheduler.tasks.get(cursor++);
                if (!scheduled.cancelled) {
                    runCompleted(scheduled.task);
                }
            }
        }
        ChainPreviewSceneUpdate commit(ChainPreviewSceneUpdate update) {
            Assert.assertNotNull("必须交付场景事务", update);
            Assert.assertTrue("场景基线必须可接续", scene.accept(update));
            ChainPreviewSceneUpdate submitted = null;
            for (int frame = 0; frame < 10000 && submitted == null; frame++) {
                submitted = scene.advance(backend, counters);
            }
            Assert.assertSame("全部页准备后才可确认", update, submitted);
            cache.acknowledgeScene(update.getLifecycleEpoch(), update.getGeneration(), update.getSceneRevision());
            for (int frame = 0; frame < 10000 && !scene.canAcceptUpdate(); frame++) {
                scene.advance(backend, counters);
            }
            Assert.assertTrue("废页回收必须收敛", scene.canAcceptUpdate());
            return submitted;
        }
        ChainPreviewSceneUpdate drain() throws Exception {
            for (int pass = 0; pass < 10000; pass++) {
                work();
                ChainPreviewSceneUpdate update = cache.pollSceneUpdate();
                if (update == null) {
                    Assert.assertNotNull("必须至少提交一次场景", scene.getMetadata());
                    return scene.getMetadata();
                }
                commit(update);
            }
            throw new AssertionError("场景交接未收敛");
        }
        java.util.Map<Integer, ChainPreviewMesh> pageMeshes() {
            java.util.Map<Integer, ChainPreviewMesh> result = new java.util.TreeMap<Integer, ChainPreviewMesh>();
            for (club.heiqi.qz_miner.chain.client.render.ChainPreviewScene.Page page : scene.pages()) {
                result.put(page.getId(), page.getMesh());
            }
            return result;
        }
        List<ChainPreviewMesh> meshes() {
            List<ChainPreviewMesh> result = new ArrayList<ChainPreviewMesh>();
            for (club.heiqi.qz_miner.chain.client.render.ChainPreviewScene.Page page : scene.pages()) {
                result.add(page.getMesh());
            }
            return result;
        }
        int vertices() {
            return meshes().stream().mapToInt(ChainPreviewMesh::getVertexCount).sum();
        }
        int indices() {
            return meshes().stream().mapToInt(ChainPreviewMesh::getIndexCount).sum();
        }
        ChainPreviewMeshBuilder.StreamingGeneration topology() throws Exception {
            java.lang.reflect.Field pipelineField = ChainPreviewRenderCache.class.getDeclaredField("pipeline");
            pipelineField.setAccessible(true);
            Object pipeline = pipelineField.get(cache);
            java.lang.reflect.Field topologyField = pipeline.getClass().getDeclaredField("topology");
            topologyField.setAccessible(true);
            return (ChainPreviewMeshBuilder.StreamingGeneration) topologyField.get(pipeline);
        }
    }

    private static final class MemoryBackend implements
            club.heiqi.qz_miner.chain.client.render.ChainPreviewRenderBackend {
        private boolean cpuColors;
        private int topologyPrepares;
        private int colorPrepares;

        @Override
        public String id() {
            return "shader";
        }
        @Override
        public boolean usesCpuColors() {
            return cpuColors;
        }
        @Override
        public boolean ensureReady() {
            return true;
        }
        @Override
        public PageResource preparePage(ChainPreviewMesh mesh, PageResource previous, boolean topologyChanged) {
            if (topologyChanged) {
                topologyPrepares++;
            } else {
                Assert.assertNotNull("颜色刷新必须有可复用的旧页资源", previous);
                colorPrepares++;
            }
            return new PageResource() {};
        }
        @Override
        public void drawPage(PageResource page, club.heiqi.qz_miner.chain.client.render.ChainPreviewDrawPlan plan) {}
        @Override
        public void releasePage(PageResource page) {}
        @Override
        public void uploadTopology(ChainPreviewMesh mesh) {}
        @Override
        public boolean uploadColors(ChainPreviewMesh mesh) {
            return true;
        }
        @Override
        public void draw(club.heiqi.qz_miner.chain.client.render.ChainPreviewDrawPlan plan) {}
        @Override
        public void dispose() {}
        @Override
        public String describe() {
            return "内存页后端";
        }
    }

    private static ChainPreviewRenderCache cache(ChainPreviewState state, RecordingScheduler scheduler) {
        return new ChainPreviewRenderCache(state, new ChainPreviewMeshBuilder(), scheduler);
    }

    private static void runCompleted(ParallelTickTask task) throws Exception {
        Assert.assertEquals(ParallelTaskResult.COMPLETED, task.run(new NeverYieldControl()));
    }

    static final class RecordingScheduler implements ChainPreviewRenderCache.TaskScheduler {

        final List<ScheduledTask> tasks = new ArrayList<ScheduledTask>();
        int cancelCount;
        private Runnable onSchedule;

        @Override
        public ParallelTickSubscription schedule(ParallelTickTask task) {
            final ScheduledTask scheduled = new ScheduledTask(task);
            tasks.add(scheduled);
            if (onSchedule != null) {
                onSchedule.run();
            }
            return new ParallelTickSubscription() {
                @Override
                public void unregister() {
                    if (!scheduled.cancelled) {
                        scheduled.cancelled = true;
                        cancelCount++;
                    }
                }
            };
        }
    }

    static final class ScheduledTask {

        final ParallelTickTask task;
        boolean cancelled;

        private ScheduledTask(ParallelTickTask task) {
            this.task = task;
        }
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
