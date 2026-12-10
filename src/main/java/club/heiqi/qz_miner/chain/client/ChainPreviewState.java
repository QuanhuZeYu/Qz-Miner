package club.heiqi.qz_miner.chain.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import club.heiqi.qz_miner.Config;
import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.chain.planner.ChainTarget;

/**
 * 客户端预览状态。
 */
public class ChainPreviewState {

    /** 单次读取只复制一页记录，目标总上限由本代有效配置决定。 */
    public static final int MAX_TARGETS_PER_BATCH = 256;

    private final Object renderStateLock = new Object();
    private final CopyOnWriteArrayList<Observer> observers = new CopyOnWriteArrayList<Observer>();
    private final AtomicInteger scannedCount = new AtomicInteger();
    private final AtomicInteger matchedCount = new AtomicInteger();
    private volatile ChainTarget origin;
    private volatile boolean active;
    private volatile boolean completed;
    private volatile int generation;
    private long renderRevision;
    private TargetStore targets = new TargetStore(0);
    private volatile int finalSequence;
    private volatile int sceneSubmittedSequence;
    private volatile int sceneSubmittedTargetCount;
    private volatile TruncationReason truncationReason = TruncationReason.NONE;
    private volatile int truncatedCount;
    private volatile int totalCount;
    private volatile CancelReason cancelReason = CancelReason.NONE;
    private int currentSemanticClass = ChainPreviewSemanticClass.UNDEFINED;

    /** @param origin 预览原点 @return 新代编号（类别记 {@link ChainPreviewSemanticClass#UNDEFINED}） */
    public int begin(ChainTarget origin) {
        return begin(origin, ChainPreviewSemanticClass.UNDEFINED);
    }

    /** 开始新代，默认使用当前客户端配置和服务端约束的有效上限。 */
    public int begin(ChainTarget origin, int semanticClass) {
        int serverLimit = MyMod.chainStateService == null
            ? Config.chainMaxBlocks
            : MyMod.chainStateService.getClientState().getServerChainMaxBlocks();
        int configuredLimit = Math.max(1, Math.min(serverLimit, Config.clientPreviewMaxTargets));
        return begin(origin, semanticClass, configuredLimit);
    }

    /** 开始新代并冻结本代数量上限；生产侧可以直接传入已计算的有效上限。 */
    public int begin(ChainTarget origin, int semanticClass, int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("limit 必须大于 0");
        }
        // 与配置合法域、渲染硬顶一致，运行字段尚未校验时也不能扩大容量。
        int hardCap = Math.max(1, Math.min(Config.clientPreviewMaxTargetsHardCap, 4096));
        int boundedLimit = Math.min(limit, hardCap);
        RenderChange change;
        int startedGeneration;
        synchronized (renderStateLock) {
            this.origin = origin;
            this.currentSemanticClass = ChainPreviewSemanticClass.normalize(semanticClass);
            this.active = true;
            this.completed = false;
            this.generation++;
            this.targets = new TargetStore(boundedLimit);
            this.finalSequence = -1;
            this.sceneSubmittedSequence = 0;
            this.sceneSubmittedTargetCount = 0;
            this.scannedCount.set(0);
            this.matchedCount.set(0);
            this.truncationReason = TruncationReason.NONE;
            this.truncatedCount = 0;
            this.totalCount = 0;
            this.cancelReason = CancelReason.NONE;
            this.renderRevision++;
            startedGeneration = this.generation;
            change = currentChangeLocked();
        }
        publish(change);
        return startedGeneration;
    }

    public void clear() {
        RenderChange change;
        synchronized (renderStateLock) {
            this.origin = null;
            this.active = false;
            this.completed = false;
            this.generation++;
            this.targets = new TargetStore(0);
            this.finalSequence = 0;
            this.sceneSubmittedSequence = 0;
            this.sceneSubmittedTargetCount = 0;
            this.scannedCount.set(0);
            this.matchedCount.set(0);
            this.truncationReason = TruncationReason.NONE;
            this.truncatedCount = 0;
            this.totalCount = 0;
            this.cancelReason = CancelReason.NONE;
            this.currentSemanticClass = ChainPreviewSemanticClass.UNDEFINED;
            this.renderRevision++;
            change = currentChangeLocked();
        }
        publish(change);
    }

    public int getGeneration() {
        return generation;
    }

    public ChainTarget getOrigin() {
        return origin;
    }

    public boolean isActive() {
        return active;
    }

    public boolean isCompleted() {
        return completed;
    }

    public boolean setCompleted(int expectedGeneration, boolean completed) {
        RenderChange change;
        synchronized (renderStateLock) {
            if (!active || generation != expectedGeneration) {
                return false;
            }
            if (this.completed == completed) {
                return true;
            }
            // 已发布的末端水位不能撤回；继续扫描必须开启新代。
            if (finalSequence >= 0) {
                return false;
            }
            this.completed = completed;
            this.finalSequence = targets.size();
            this.renderRevision++;
            change = currentChangeLocked();
        }
        publish(change);
        return true;
    }

    public int incrementScannedCount(int expectedGeneration) {
        synchronized (renderStateLock) {
            if (!active || generation != expectedGeneration) {
                return -1;
            }
            return scannedCount.incrementAndGet();
        }
    }

    public int getScannedCount() {
        return scannedCount.get();
    }

    public int getMatchedCount() {
        return matchedCount.get();
    }

    /** @return 本代按坐标去重的唯一目标数，重复命中只增加 matchedCount。 */
    public int getUniqueTargetCount() {
        return getTargetSequence();
    }

    /** @return 当前已追加条数，也是消费者下一条记录的排他末端游标。 */
    public int getTargetSequence() {
        synchronized (renderStateLock) {
            return targets.size();
        }
    }

    /** @return 扫描中为 -1；完成或取消后为固定的排他末端游标。 */
    public int getFinalSequence() {
        return finalSequence;
    }

    /** @return 当前代已经提交到 GPU 场景的目标日志水位。 */
    public int getSceneSubmittedSequence() {
        return sceneSubmittedSequence;
    }

    /** @return 当前代已经提交到 GPU 场景的目标数，不代表像素可见数量。 */
    public int getSceneSubmittedTargetCount() {
        return sceneSubmittedTargetCount;
    }

    /** 场景事务提交成功后确认水位；游标不回退，提交数量允许随 LOD 减少。 */
    public boolean recordSceneSubmitted(int expectedGeneration, int sequence, int visibleTargetCount) {
        if (sequence < 0 || visibleTargetCount < 0 || visibleTargetCount > sequence) {
            throw new IllegalArgumentException("场景提交水位或数量越界");
        }
        synchronized (renderStateLock) {
            if (!active || generation != expectedGeneration) {
                return false;
            }
            if (sequence > targets.size() || sequence < sceneSubmittedSequence) {
                return false;
            }
            sceneSubmittedSequence = sequence;
            sceneSubmittedTargetCount = visibleTargetCount;
            return true;
        }
    }

    /** 资源重放前清除本代提交计数；旧事务由场景缓存的 epoch 拦截。 */
    public boolean resetSceneSubmitted(int expectedGeneration) {
        synchronized (renderStateLock) {
            if (generation != expectedGeneration) {
                return false;
            }
            sceneSubmittedSequence = 0;
            sceneSubmittedTargetCount = 0;
            return true;
        }
    }

    /** @return 本代目标被上限截断的原因；NONE 表示未发生上限截断 */
    public TruncationReason getTruncationReason() {
        return truncationReason;
    }

    /** @return 已知被上限挡在预览之外的目标数；0 表示未截断，或截断数量未知（只有下界） */
    public int getTruncatedCount() {
        return truncatedCount;
    }

    /** @return 本代已知目标总数（含被截断）；未截断时等于已接收目标数 */
    public int getTotalCount() {
        return totalCount;
    }

    /** @return 本代预览的失败取消原因；NONE 表示未因远端失败/超时取消 */
    public CancelReason getCancelReason() {
        return cancelReason;
    }

    /**
     * 代内切换语义类别：只影响此后新增的目标，已记录目标类别不变；跨代由 {@link #begin} 重置。
     *
     * @param expectedGeneration 上报者持有的代
     * @param semanticClass 新类别（语义类别表冻结 id；非法值归 UNDEFINED）
     * @return 是否被本代接受
     */
    public boolean setSemanticClass(int expectedGeneration, int semanticClass) {
        synchronized (renderStateLock) {
            if (!active || generation != expectedGeneration) {
                return false;
            }
            this.currentSemanticClass = ChainPreviewSemanticClass.normalize(semanticClass);
            return true;
        }
    }

    public boolean addPreviewTarget(int expectedGeneration, ChainTarget target) {
        RenderChange change;
        synchronized (renderStateLock) {
            if (!active || generation != expectedGeneration || finalSequence >= 0 || target == null) {
                return false;
            }
            if (targets.contains(target)) {
                matchedCount.incrementAndGet();
                return true;
            }
            if (targets.isFull()) {
                return false;
            }
            targets.append(target, currentSemanticClass);
            if (targets.size() > totalCount) {
                totalCount = targets.size();
            }
            matchedCount.incrementAndGet();
            renderRevision++;
            change = currentChangeLocked();
        }
        publish(change);
        return true;
    }

    /**
     * 记录本代被上限截断的事实。
     *
     * <p>截断不改变几何 revision：只更新只读访问器，供 HUD 与 B1.1 表现投影消费。</p>
     *
     * @param expectedGeneration 上报者持有的代
     * @param reason 截断原因；NONE 视为无效上报
     * @param truncatedCount 已知被截断目标数；未知传 0
     * @param totalCount 本代已知目标总数（含被截断）
     * @return 是否被本代接受
     */
    public boolean reportTruncation(
            int expectedGeneration, TruncationReason reason, int truncatedCount, int totalCount) {
        if (reason == null || reason == TruncationReason.NONE) {
            return false;
        }
        synchronized (renderStateLock) {
            if (!active || generation != expectedGeneration) {
                return false;
            }
            this.truncationReason = reason;
            this.truncatedCount = Math.max(0, truncatedCount);
            this.totalCount = Math.max(this.totalCount, Math.max(0, totalCount));
            return true;
        }
    }

    /**
     * 以失败原因取消本代预览：保留已捕获目标，但不再活动，并通知 observer 取消。
     *
     * @param expectedGeneration 上报者持有的代
     * @param reason 取消原因
     * @return 是否被本代接受
     */
    public boolean cancelPreview(int expectedGeneration, CancelReason reason) {
        RenderChange change;
        synchronized (renderStateLock) {
            if (!active || generation != expectedGeneration) {
                return false;
            }
            this.active = false;
            this.cancelReason = reason == null ? CancelReason.NONE : reason;
            this.finalSequence = targets.size();
            this.renderRevision++;
            change = currentChangeLocked();
        }
        publish(change);
        return true;
    }

    /**
     * 读取本代日志的一页；fromSequence 含入，toSequence 不含入，初始游标为 0。
     * 每个消费者独立保存 toSequence，不消费或释放其他消费者尚未读取的记录。
     *
     * @return 失效代返回 null；当前代即使完成或取消也保留整代日志供读取
     */
    public TargetBatch readTargets(int expectedGeneration, int fromSequence, int maxTargets) {
        if (fromSequence < 0 || maxTargets <= 0 || maxTargets > MAX_TARGETS_PER_BATCH) {
            throw new IllegalArgumentException("目标批次读取范围越界");
        }
        synchronized (renderStateLock) {
            if (generation != expectedGeneration) {
                return null;
            }
            int highWatermark = targets.size();
            if (fromSequence > highWatermark) {
                throw new IllegalArgumentException("fromSequence 超出 highWatermark");
            }
            int toSequence = fromSequence + Math.min(maxTargets, highWatermark - fromSequence);
            return new TargetBatch(
                generation,
                fromSequence,
                toSequence,
                highWatermark,
                finalSequence,
                active,
                renderRevision,
                targets.read(fromSequence, toSequence));
        }
    }

    public boolean containsPreviewTarget(ChainTarget target) {
        synchronized (renderStateLock) {
            return targets.contains(target);
        }
    }

    /** 注册轻量 observer，并立即投影当前 header；目标记录只通过有界读取提供。 */
    public ObserverSubscription observe(Observer observer) {
        if (observer == null) {
            throw new IllegalArgumentException("observer");
        }
        RenderChange current;
        synchronized (renderStateLock) {
            observers.addIfAbsent(observer);
            current = currentChangeLocked();
        }
        observer.onPreviewChanged(current);
        return new ObserverSubscription() {
            @Override
            public void unsubscribe() {
                observers.remove(observer);
            }
        };
    }

    private RenderChange currentChangeLocked() {
        return new RenderChange(generation, renderRevision, active, targets.size(), finalSequence, completed);
    }

    private void publish(RenderChange change) {
        for (Observer observer : observers) {
            try {
                observer.onPreviewChanged(change);
            } catch (RuntimeException failure) {
                observers.remove(observer);
                MyMod.LOG.warn("[ChainPreview] Detached failing render-state observer", failure);
            } catch (LinkageError failure) {
                observers.remove(observer);
                MyMod.LOG.warn("[ChainPreview] Detached incompatible render-state observer", failure);
            }
        }
    }

    /** 几何 change signal；不携带随 target 数量增长的 payload。 */
    public static final class RenderChange {

        private final int generation;
        private final long revision;
        private final boolean active;
        private final int targetCount;
        private final int finalSequence;
        private final boolean completed;

        private RenderChange(
                int generation, long revision, boolean active, int targetCount, int finalSequence, boolean completed) {
            this.generation = generation;
            this.revision = revision;
            this.active = active;
            this.targetCount = targetCount;
            this.finalSequence = finalSequence;
            this.completed = completed;
        }

        public int getGeneration() {
            return generation;
        }

        public long getRevision() {
            return revision;
        }

        public boolean isActive() {
            return active;
        }

        public int getTargetCount() {
            return targetCount;
        }

        public int getFinalSequence() {
            return finalSequence;
        }

        public boolean isCompleted() {
            return completed;
        }
    }

    /** 一页不可变目标记录及读取时的标量水位。 */
    public static final class TargetBatch {

        private final int generation;
        private final int fromSequence;
        private final int toSequence;
        private final int highWatermark;
        private final int finalSequence;
        private final boolean active;
        private final long revision;
        private final List<TargetRecord> records;

        private TargetBatch(
                int generation,
                int fromSequence,
                int toSequence,
                int highWatermark,
                int finalSequence,
                boolean active,
                long revision,
                List<TargetRecord> records) {
            this.generation = generation;
            this.fromSequence = fromSequence;
            this.toSequence = toSequence;
            this.highWatermark = highWatermark;
            this.finalSequence = finalSequence;
            this.active = active;
            this.revision = revision;
            this.records = records;
        }

        public int getGeneration() {
            return generation;
        }

        public int getFromSequence() {
            return fromSequence;
        }

        public int getToSequence() {
            return toSequence;
        }

        public int getHighWatermark() {
            return highWatermark;
        }

        public int getFinalSequence() {
            return finalSequence;
        }

        public boolean isActive() {
            return active;
        }

        public long getRevision() {
            return revision;
        }

        public List<TargetRecord> getRecords() {
            return records;
        }
    }

    /** 首次接收时固定的坐标、零起序号与语义类别。 */
    public static final class TargetRecord {

        private final int sequence;
        private final ChainTarget target;
        private final int semanticClass;

        private TargetRecord(int sequence, ChainTarget target, int semanticClass) {
            this.sequence = sequence;
            this.target = target;
            this.semanticClass = semanticClass;
        }

        public int getSequence() {
            return sequence;
        }

        public ChainTarget getTarget() {
            return target;
        }

        public int getSemanticClass() {
            return semanticClass;
        }
    }

    /** 整代保留的分段追加日志，成员均受 renderStateLock 保护。 */
    private static final class TargetStore {

        private static final int SEGMENT_SIZE = 128;

        private final int limit;
        private final Set<ChainTarget> coordinates = new HashSet<ChainTarget>();
        private final List<TargetRecord[]> segments = new ArrayList<TargetRecord[]>();
        private int size;

        private TargetStore(int limit) {
            this.limit = limit;
        }

        private int size() {
            return size;
        }

        private boolean contains(ChainTarget target) {
            return coordinates.contains(target);
        }

        private boolean isFull() {
            return size >= limit;
        }

        private void append(ChainTarget target, int semanticClass) {
            int segmentIndex = size / SEGMENT_SIZE;
            int segmentOffset = size % SEGMENT_SIZE;
            if (segmentIndex == segments.size()) {
                segments.add(new TargetRecord[SEGMENT_SIZE]);
            }
            segments.get(segmentIndex)[segmentOffset] = new TargetRecord(size, target, semanticClass);
            coordinates.add(target);
            size++;
        }

        private List<TargetRecord> read(int fromSequence, int toSequence) {
            if (fromSequence == toSequence) {
                return Collections.emptyList();
            }
            List<TargetRecord> records = new ArrayList<TargetRecord>(toSequence - fromSequence);
            for (int sequence = fromSequence; sequence < toSequence; sequence++) {
                int segmentIndex = sequence / SEGMENT_SIZE;
                int segmentOffset = sequence % SEGMENT_SIZE;
                records.add(segments.get(segmentIndex)[segmentOffset]);
            }
            return Collections.unmodifiableList(records);
        }
    }

    /** 预览目标被上限截断的原因。 */
    public enum TruncationReason {
        /** 未发生上限截断。 */
        NONE,
        /** 达到 clientPreviewMaxTargets / 服务端 chainMaxBlocks 上限，可能仍有未探索目标。 */
        MAX_TARGETS,
        /** 达到 clientPreviewMaxTargetsHardCap 硬顶。 */
        HARD_CAP,
        /** 远端预览返回达到本次请求上限。 */
        REMOTE_LIMIT
    }

    /** 预览被失败取消的原因。 */
    public enum CancelReason {
        /** 未因失败取消。 */
        NONE,
        /** 远端预览在 clientPreviewRemoteTimeoutMs 内未返回。 */
        REMOTE_TIMEOUT,
        /** 远端预览 provider 不可用或拒绝请求。 */
        REMOTE_UNAVAILABLE
    }

    public interface Observer {
        void onPreviewChanged(RenderChange change);
    }

    public interface ObserverSubscription {
        void unsubscribe();
    }
}
