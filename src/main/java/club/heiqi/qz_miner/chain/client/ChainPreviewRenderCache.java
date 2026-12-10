package club.heiqi.qz_miner.chain.client;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import club.heiqi.qz_miner.Config;
import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.StreamingGeneration;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.StreamingUpdate;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.VisualParameters;
import club.heiqi.qz_miner.chain.client.ChainPreviewState.RenderChange;
import club.heiqi.qz_miner.chain.client.ChainPreviewState.TargetBatch;
import club.heiqi.qz_miner.chain.client.ChainPreviewState.TargetRecord;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewScaleCounters;
import club.heiqi.qz_miner.config.PreviewLodMode;
import club.heiqi.qz_miner.parallel.ParallelTaskResult;
import club.heiqi.qz_miner.parallel.ParallelTickControl;
import club.heiqi.qz_miner.parallel.ParallelTickSubscription;
import club.heiqi.qz_miner.parallel.ParallelTickTask;

/** 按目标游标推进唯一拓扑；单个待确认事务之外，以有界候选合并尚未交接的完整变化。 */
final class ChainPreviewRenderCache implements ChainPreviewState.Observer {

    static final long EFFECT_REFRESH_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(1L);
    static final String SIGNAL_FADE_MODE_ID = "signal";
    static final String DIAGNOSTICS_PROPERTY = "qz_miner.preview.diagnostics";
    private static final int TARGETS_PER_UPDATE = 64;

    interface TaskScheduler {
        ParallelTickSubscription schedule(ParallelTickTask task);
    }

    private final Object taskLock = new Object();
    private final ChainPreviewState state;
    private final ChainPreviewMeshBuilder meshBuilder;
    private final TaskScheduler scheduler;
    private volatile ChainPreviewVisualSettings visualSettings = ChainPreviewVisualSettings.fromConfig();
    private RenderChange latestChange;
    private VisualState visualState = new VisualState(0L, 0.0D, 0.0D, 0.0D);
    private Pipeline pipeline;
    private BuildTask currentTask;
    private ParallelTickSubscription taskSubscription;
    private ChainPreviewState.ObserverSubscription observerSubscription;
    private ChainPreviewSceneUpdate pending;
    private ChainPreviewSceneUpdate awaiting;
    private long lifecycleEpoch;
    private int fencedGeneration = Integer.MIN_VALUE;
    private boolean lifecycleReady = true;
    private boolean cpuColorsRequired = true;
    private long lastSettingsSampleNanos = Long.MIN_VALUE;
    private long lastEffectRefreshNanos = Long.MIN_VALUE;
    private volatile int capacityVertices;
    private volatile int capacityIndices;
    private volatile int capacityAuxBytes;
    private volatile int capacityEntries;

    static ChainPreviewRenderCache createProduction(ChainPreviewState state) {
        return new ChainPreviewRenderCache(state, new ChainPreviewMeshBuilder(), new TaskScheduler() {
            @Override
            public ParallelTickSubscription schedule(ParallelTickTask task) {
                return MyMod.ensureParallelTickExecutor().registerClientPost("chain-preview-scene", task);
            }
        });
    }

    ChainPreviewRenderCache(ChainPreviewState state, ChainPreviewMeshBuilder meshBuilder, TaskScheduler scheduler) {
        if (state == null || meshBuilder == null || scheduler == null) {
            throw new IllegalArgumentException("preview pipeline");
        }
        this.state = state;
        this.meshBuilder = meshBuilder;
        this.scheduler = scheduler;
    }

    void observeState() {
        synchronized (taskLock) {
            if (observerSubscription != null) {
                return;
            }
            observerSubscription = state.observe(this);
        }
    }

    @Override
    public void onPreviewChanged(RenderChange change) {
        ParallelTickSubscription retired = null;
        synchronized (taskLock) {
            if (change == null || latestChange != null && (change.getRevision() < latestChange.getRevision()
                    || change.getRevision() == latestChange.getRevision()
                    && change.getFinalSequence() == latestChange.getFinalSequence())) {
                return;
            }
            boolean changedGeneration = latestChange == null || latestChange.getGeneration() != change.getGeneration();
            latestChange = change;
            if (changedGeneration || !change.isActive()) {
                retired = abandonPipelineLocked();
            }
            if (change.isActive() && change.getGeneration() != fencedGeneration) {
                lifecycleReady = true;
            }
        }
        if (retired != null) {
            retired.unregister();
        }
        ensureWorker();
    }

    ChainPreviewVisualSettings getVisualSettings() {
        return visualSettings;
    }

    boolean isPreviewActive() {
        synchronized (taskLock) {
            return lifecycleReady && latestChange != null && latestChange.isActive();
        }
    }

    int getGeneration() {
        synchronized (taskLock) {
            return latestChange == null ? -1 : latestChange.getGeneration();
        }
    }

    long getLifecycleEpoch() {
        synchronized (taskLock) {
            return lifecycleEpoch;
        }
    }

    void setCpuColorsRequired(boolean required) {
        synchronized (taskLock) {
            if (cpuColorsRequired == required) {
                return;
            }
            cpuColorsRequired = required;
            if (required) {
                visualState = visualState.next(visualState.cameraX, visualState.cameraY, visualState.cameraZ);
            }
        }
        ensureWorker();
    }

    /** 相机和样式只改变其实际依赖；shader 的纯 uniform 变化不创建 CPU 着色修订。 */
    void refreshForCamera(double x, double y, double z, long nowNanos) {
        synchronized (taskLock) {
            ChainPreviewVisualSettings previous = visualSettings;
            if (lastSettingsSampleNanos == Long.MIN_VALUE
                    || nowNanos - lastSettingsSampleNanos >= EFFECT_REFRESH_INTERVAL_NANOS
                    || Config.clientPreviewRenderBackend != null
                    && !Config.clientPreviewRenderBackend.id().equals(previous.getRenderBackendId())) {
                lastSettingsSampleNanos = nowNanos;
                ChainPreviewVisualSettings sampled = ChainPreviewVisualSettings.fromConfig();
                if (!sampled.equals(previous)) {
                    visualSettings = sampled;
                    ChainPreviewVisualSettings.publish(sampled);
                }
            }
            ChainPreviewVisualSettings sampled = visualSettings;
            boolean geometrySettingsChanged = previous.getBarThickness() != sampled.getBarThickness()
                || !previous.getLodId().equals(sampled.getLodId())
                || previous.getLodMinAlpha() != sampled.getLodMinAlpha();
            boolean lod = PreviewLodMode.AUTO.id().equals(sampled.getLodId());
            boolean cpuVisuals = cpuColorsRequired || lod;
            double dx = x - visualState.cameraX;
            double dy = y - visualState.cameraY;
            double dz = z - visualState.cameraZ;
            boolean refreshDue;
            if (SIGNAL_FADE_MODE_ID.equals(sampled.getFadeModeId())) {
                refreshDue = lastEffectRefreshNanos == Long.MIN_VALUE
                    || ChainPreviewRefreshPolicy.isSignalRefreshDue(Math.sqrt(dx * dx + dy * dy + dz * dz),
                        sampled.getFadeRefreshDistance(), (nowNanos - lastEffectRefreshNanos) / 1000000L,
                        sampled.getFadeFallbackMs());
            } else {
                refreshDue = lastEffectRefreshNanos == Long.MIN_VALUE
                    || nowNanos - lastEffectRefreshNanos >= EFFECT_REFRESH_INTERVAL_NANOS;
            }
            if (geometrySettingsChanged || cpuVisuals && (!sampled.equals(previous) || refreshDue)) {
                visualState = visualState.next(x, y, z);
                lastEffectRefreshNanos = nowNanos;
            } else if (!cpuVisuals) {
                visualState = new VisualState(visualState.revision, x, y, z);
            }
        }
        ensureWorker();
    }

    ChainPreviewSceneUpdate pollSceneUpdate() {
        synchronized (taskLock) {
            ChainPreviewSceneUpdate result = pending;
            pending = null;
            return result;
        }
    }

    /** 确认只推进匹配事务；旧场景的迟到确认不释放新场景的背压。 */
    void acknowledgeScene(long epoch, int generation, long revision) {
        ChainPreviewSceneUpdate committed;
        synchronized (taskLock) {
            committed = awaiting;
            if (committed == null || epoch != lifecycleEpoch || epoch != committed.getLifecycleEpoch()
                    || generation != committed.getGeneration() || revision != committed.getSceneRevision()) {
                return;
            }
            awaiting = null;
        }
        state.recordSceneSubmitted(generation, committed.getTargetSequence(), committed.getVisibleTargetCount());
        if (previewDiagnosticsEnabled()) {
            MyMod.LOG.info("previewScene gen={} seq={} revision={} pages={} visible={} final={}",
                generation, committed.getTargetSequence(), revision, committed.getPages().size(),
                committed.getVisibleTargetCount(), state.getFinalSequence());
        }
        ensureWorker();
    }

    /** 资源或后端失效后，从保留事实重放；不重新读取世界，也不携带整代网格快照。 */
    void requestSceneReplay() {
        ParallelTickSubscription retired;
        int generation;
        synchronized (taskLock) {
            lifecycleEpoch++;
            retired = abandonPipelineLocked();
            generation = latestChange == null ? -1 : latestChange.getGeneration();
        }
        if (retired != null) {
            retired.unregister();
        }
        state.resetSceneSubmitted(generation);
        ensureWorker();
    }

    void resetForLifecycle() {
        ParallelTickSubscription retired;
        synchronized (taskLock) {
            lifecycleReady = false;
            lifecycleEpoch++;
            fencedGeneration = latestChange == null ? Integer.MIN_VALUE : latestChange.getGeneration();
            retired = abandonPipelineLocked();
            lastSettingsSampleNanos = Long.MIN_VALUE;
            lastEffectRefreshNanos = Long.MIN_VALUE;
            capacityVertices = 0;
            capacityIndices = 0;
            capacityAuxBytes = 0;
            capacityEntries = 0;
        }
        if (retired != null) {
            retired.unregister();
        }
    }

    private ParallelTickSubscription abandonPipelineLocked() {
        if (pipeline != null) {
            pipeline.topology.dispose();
        }
        pipeline = null;
        pending = null;
        awaiting = null;
        ParallelTickSubscription retired = taskSubscription;
        taskSubscription = null;
        currentTask = null;
        return retired;
    }

    private boolean needsBuildLocked() {
        if (!Config.clientEnablePreviewRender || !lifecycleReady || latestChange == null
                || !latestChange.isActive()) {
            return false;
        }
        return pipeline == null || hasSourceWorkLocked(pipeline)
            || (awaiting == null && pipeline.candidate != null);
    }

    private boolean hasSourceWorkLocked(Pipeline owner) {
        return owner.targetSequence < latestChange.getTargetCount()
            || owner.visualRevision < visualState.revision
            || (owner.sceneRevision == 0L && owner.candidate == null);
    }

    private void ensureWorker() {
        BuildTask task;
        synchronized (taskLock) {
            if (currentTask != null || !needsBuildLocked()) {
                return;
            }
            if (pipeline == null) {
                pipeline = new Pipeline(lifecycleEpoch, latestChange.getGeneration(), meshBuilder.beginStreamingGeneration());
            }
            task = new BuildTask(pipeline);
            currentTask = task;
        }
        ParallelTickSubscription created;
        try {
            created = scheduler.schedule(task);
        } catch (RuntimeException failure) {
            synchronized (taskLock) {
                if (currentTask == task) {
                    currentTask = null;
                }
            }
            MyMod.LOG.warn("[ChainPreview] Scene worker registration failed", failure);
            return;
        }
        boolean keep;
        synchronized (taskLock) {
            keep = currentTask == task && pipeline == task.owner;
            if (keep) {
                taskSubscription = created;
            }
        }
        if (!keep) {
            created.unregister();
        }
    }

    void publishCapacityInto(ChainPreviewScaleCounters counters) {
        if (counters != null) {
            counters.recordCapacity(capacityVertices, capacityIndices, capacityAuxBytes, capacityEntries);
        }
    }

    static boolean previewDiagnosticsEnabled() {
        return Boolean.getBoolean(DIAGNOSTICS_PROPERTY);
    }

    private final class BuildTask implements ParallelTickTask {

        private final Pipeline owner;
        private TargetBatch batch;
        private int appendCursor;
        private StreamingUpdate update;
        private Candidate mergingCandidate;
        private int mergeCursor;
        private Candidate sealingCandidate;
        private Iterator<ChainPreviewSceneUpdate.Page> sealingIterator;
        private List<ChainPreviewSceneUpdate.Page> sealingPages;
        private VisualState frozenVisuals;
        private boolean frozenCpuColors;

        private BuildTask(Pipeline owner) {
            this.owner = owner;
        }

        private boolean valid() {
            synchronized (taskLock) {
                return currentTask == this && pipeline == owner && lifecycleReady && Config.clientEnablePreviewRender
                    && owner.epoch == lifecycleEpoch && latestChange != null && latestChange.isActive()
                    && owner.generation == latestChange.getGeneration();
            }
        }

        @Override
        public ParallelTaskResult run(final ParallelTickControl control) {
            if (control.isCancelRequested() || !valid()) {
                cleanupAfterTermination();
                return ParallelTaskResult.TERMINATED;
            }
            try {
                ChainPreviewMeshBuilder.WorkGate gate = new ChainPreviewMeshBuilder.WorkGate() {
                    @Override
                    public boolean shouldYield() {
                        return control.shouldYield() || !valid();
                    }
                };
                while (true) {
                    if (batch == null && sealingCandidate == null) {
                        synchronized (taskLock) {
                            if (!valid()) {
                                cleanupAfterTermination();
                                return ParallelTaskResult.TERMINATED;
                            }
                            if (awaiting == null && owner.candidate != null) {
                                // 只在交接槽空闲时封口；不为每个安全量子复制整个候选页表。
                                sealingCandidate = owner.candidate;
                                owner.candidate = null;
                                sealingIterator = sealingCandidate.pages.values().iterator();
                                sealingPages = new ArrayList<ChainPreviewSceneUpdate.Page>(
                                    sealingCandidate.pages.size());
                            } else if (!hasSourceWorkLocked(owner)) {
                                // deadline 档会等待已注册任务；追平即退出，不能闲置 WAITING。
                                currentTask = null;
                                taskSubscription = null;
                                return ParallelTaskResult.COMPLETED;
                            }
                        }
                    }
                    if (gate.shouldYield()) {
                        return yieldOrTerminate(control);
                    }
                    if (sealingCandidate != null) {
                        if (!publishCandidate(gate)) {
                            return yieldOrTerminate(control);
                        }
                        continue;
                    }
                    if (batch == null) {
                        batch = state.readTargets(owner.generation, owner.targetSequence,
                            owner.targetSequence == 0 ? 1 : TARGETS_PER_UPDATE);
                        if (batch == null || !batch.isActive()) {
                            cleanupAfterTermination();
                            return ParallelTaskResult.TERMINATED;
                        }
                        synchronized (taskLock) {
                            frozenVisuals = visualState;
                            frozenCpuColors = cpuColorsRequired;
                        }
                    }
                    while (appendCursor < batch.getRecords().size()) {
                        if (gate.shouldYield()) {
                            return yieldOrTerminate(control);
                        }
                        TargetRecord record = batch.getRecords().get(appendCursor);
                        owner.topology.append(record.getTarget(), record.getSemanticClass(), record.getSequence());
                        appendCursor++;
                    }
                    if (update == null) {
                        ChainPreviewVisualSettings settings = visualSettings;
                        update = owner.topology.beginUpdate(frozenVisuals.toVisualParameters(settings),
                            settings.getBarThickness(), frozenCpuColors);
                    }
                    if (!update.advance(gate) || !mergeUpdate(gate)) {
                        return yieldOrTerminate(control);
                    }
                    // 后续量子继续用本窗口余量；GPU 确认只约束交接，不约束拓扑推进。
                }
            } catch (ChainPreviewTopology.GenerationDisposedException disposed) {
                // 只接纳拓扑自身的失效信号；其他运行时违约仍交给 Executor 报错。
                cleanupAfterTermination();
                return ParallelTaskResult.TERMINATED;
            } catch (RuntimeException failure) {
                cleanupAfterTermination();
                throw failure;
            } catch (LinkageError failure) {
                cleanupAfterTermination();
                MyMod.LOG.error("[ChainPreview] Scene worker linkage failed", failure);
                return ParallelTaskResult.TERMINATED;
            }
        }

        private boolean mergeUpdate(ChainPreviewMeshBuilder.WorkGate gate) {
            if (mergingCandidate == null) {
                mergingCandidate = owner.candidate == null ? new Candidate() : owner.candidate;
            }
            List<ChainPreviewSceneUpdate.Page> pages = update.getChangedPages();
            while (mergeCursor < pages.size()) {
                if (gate.shouldYield()) {
                    return false;
                }
                mergingCandidate.merge(pages.get(mergeCursor));
                mergeCursor++;
            }
            synchronized (taskLock) {
                if (!valid()) {
                    return false;
                }
                owner.targetSequence = batch.getToSequence();
                owner.visualRevision = frozenVisuals.revision;
                mergingCandidate.targetSequence = owner.targetSequence;
                mergingCandidate.visualRevision = owner.visualRevision;
                mergingCandidate.visibleTargetCount = update.getVisibleTargetCount();
                mergingCandidate.culledTargetCount = update.getCulledTargetCount();
                owner.candidate = mergingCandidate;
                capacityVertices = Math.max(capacityVertices, update.getVertexCount());
                capacityIndices = Math.max(capacityIndices, update.getIndexCount());
                capacityAuxBytes = Math.max(capacityAuxBytes, update.getAuxByteCount());
                capacityEntries = Math.max(capacityEntries, update.getCacheEntryCount());
                if (previewDiagnosticsEnabled()) {
                    MyMod.LOG.info("previewBuild gen={} cursor={} source={} processed={} recomputed={} primitives={} compiledPages={} scenePages={}",
                        owner.generation, owner.targetSequence, batch.getHighWatermark(),
                        update.getProcessedTargetCount(), update.getRecomputedTargetCount(),
                        update.getChangedPrimitiveCount(), update.getCompiledPageCount(), update.getPageCount());
                }
            }
            batch = null;
            appendCursor = 0;
            update = null;
            mergingCandidate = null;
            mergeCursor = 0;
            frozenVisuals = null;
            return true;
        }

        private boolean publishCandidate(ChainPreviewMeshBuilder.WorkGate gate) {
            while (sealingIterator.hasNext()) {
                if (gate.shouldYield()) {
                    return false;
                }
                sealingPages.add(sealingIterator.next());
            }
            if (gate.shouldYield()) {
                return false;
            }
            long baseRevision = owner.sceneRevision;
            ChainPreviewSceneUpdate ready = new ChainPreviewSceneUpdate(owner.epoch, owner.generation, baseRevision,
                baseRevision + 1L, sealingCandidate.targetSequence, sealingCandidate.visualRevision, sealingPages,
                sealingCandidate.visibleTargetCount, sealingCandidate.culledTargetCount,
                sealingCandidate.targetSequence - 1);
            synchronized (taskLock) {
                if (!valid()) {
                    return false;
                }
                owner.sceneRevision = ready.getSceneRevision();
                pending = ready;
                awaiting = ready;
            }
            sealingCandidate = null;
            sealingIterator = null;
            sealingPages = null;
            return true;
        }

        private ParallelTaskResult yieldOrTerminate(ParallelTickControl control) {
            if (control.isCancelRequested() || !valid()) {
                cleanupAfterTermination();
                return ParallelTaskResult.TERMINATED;
            }
            return ParallelTaskResult.YIELDED;
        }

        @Override
        public void cleanupAfterTermination() {
            synchronized (taskLock) {
                if (currentTask == this) {
                    currentTask = null;
                    taskSubscription = null;
                    if (pipeline == owner) {
                        // 放弃拓扑等价于场景重放，必须换 epoch，避免旧确认与新 revision 重名。
                        lifecycleEpoch++;
                        pipeline = null;
                        pending = null;
                        awaiting = null;
                        state.resetSceneSubmitted(owner.generation);
                    }
                }
                // 完成任务的迟到清理不能释放同一 pipeline 后继任务正在使用的拓扑。
                if (pipeline != owner) {
                    owner.topology.disposeAtSafePoint();
                }
            }
            batch = null;
            update = null;
            mergingCandidate = null;
            sealingCandidate = null;
            sealingIterator = null;
            sealingPages = null;
            frozenVisuals = null;
        }
    }

    private static final class Pipeline {
        private final long epoch;
        private final int generation;
        private final StreamingGeneration topology;
        private int targetSequence;
        private long visualRevision = -1L;
        private long sceneRevision;
        private Candidate candidate;

        private Pipeline(long epoch, int generation, StreamingGeneration topology) {
            this.epoch = epoch;
            this.generation = generation;
            this.topology = topology;
        }
    }

    /** 只由当前 worker 归并；同一页最多保留最新网格，空网格保留删除语义。 */
    private static final class Candidate {
        private final Map<Integer, ChainPreviewSceneUpdate.Page> pages =
            new LinkedHashMap<Integer, ChainPreviewSceneUpdate.Page>();
        private int targetSequence;
        private long visualRevision;
        private int visibleTargetCount;
        private int culledTargetCount;

        private void merge(ChainPreviewSceneUpdate.Page page) {
            Integer id = Integer.valueOf(page.getId());
            ChainPreviewSceneUpdate.Page previous = pages.get(id);
            if (previous != null && previous.isTopologyChanged() && !page.isTopologyChanged()) {
                // 相对已交接基线，尚未提交的拓扑变化不能被后续颜色刷新抹掉。
                page = new ChainPreviewSceneUpdate.Page(page.getId(), page.getMesh(), true);
            }
            pages.put(id, page);
        }
    }

    private static final class VisualState {
        private final long revision;
        private final double cameraX;
        private final double cameraY;
        private final double cameraZ;

        private VisualState(long revision, double x, double y, double z) {
            this.revision = revision;
            this.cameraX = x;
            this.cameraY = y;
            this.cameraZ = z;
        }

        private VisualState next(double x, double y, double z) {
            return new VisualState(revision + 1L, x, y, z);
        }

        private VisualParameters toVisualParameters(ChainPreviewVisualSettings settings) {
            return new VisualParameters(cameraX, cameraY, cameraZ, settings.getAlphaFadeStartRadius(),
                settings.getAlphaFadeEndRadius(), settings.getAlphaStartValue(), settings.getAlphaEndValue(),
                settings.getBarThickness())
                .withLod(PreviewLodMode.AUTO.id().equals(settings.getLodId()), settings.getLodMinAlpha())
                .withFaceShading(settings.isFaceShadingEnabled());
        }
    }
}
