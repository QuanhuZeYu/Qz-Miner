package club.heiqi.qz_miner.parallel;

import java.util.EnumMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

import club.heiqi.qz_miner.Config;
import club.heiqi.qz_miner.MyMod;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

/**
 * 按 Tick 窗口调度增量分片：START 开窗，worker 推进，END 关窗并等待活跃分片到达安全边界。
 * 有界线程池复用稳定线程名，减少 Hodgepodge 对异步世界读取的重复告警。
 * 预算档位决定窗口内等待策略，运行期取消通过协作请求与 endStage 屏障完成。
 */
public final class ParallelTickExecutor {

    private static final int CORE_WORKER_THREADS = 1;
    private static final int MAX_WORKER_THREADS = 20;
    private static final long WORKER_KEEP_ALIVE_SECONDS = 30L;

    private final CopyOnWriteArrayList<RegisteredTask> serverPreTasks = new CopyOnWriteArrayList<RegisteredTask>();
    private final CopyOnWriteArrayList<RegisteredTask> serverPostTasks = new CopyOnWriteArrayList<RegisteredTask>();
    private final CopyOnWriteArrayList<RegisteredTask> clientPreTasks = new CopyOnWriteArrayList<RegisteredTask>();
    private final CopyOnWriteArrayList<RegisteredTask> clientPostTasks = new CopyOnWriteArrayList<RegisteredTask>();
    private final ThreadPoolExecutor workerPool;
    private final AtomicLong tickCounter = new AtomicLong();
    private final ReentrantLock stateLock = new ReentrantLock();
    private final Condition windowChanged = stateLock.newCondition();
    private final Condition workersIdle = stateLock.newCondition();
    private final EnumMap<ParallelTickStage, WindowState> windows = createWindows();

    private volatile boolean running = true;

    public ParallelTickExecutor() {
        this(true);
    }

    /** 纯逻辑测试可跳过 FML bus 注册，生产构造保持原行为。 */
    ParallelTickExecutor(boolean registerEventBus) {
        this.workerPool = new ThreadPoolExecutor(
            CORE_WORKER_THREADS,
            MAX_WORKER_THREADS,
            WORKER_KEEP_ALIVE_SECONDS,
            TimeUnit.SECONDS,
            new SynchronousQueue<Runnable>(),
            new ParallelWorkerThreadFactory());
        this.workerPool.allowCoreThreadTimeOut(false);
        this.workerPool.prestartCoreThread();
        if (registerEventBus) {
            FMLCommonHandler.instance().bus().register(this);
        }
        MyMod.LOG.info("[ParallelTick] Initialized cooperative incremental scheduler with pooled workers (core={}, max={})",
            Integer.valueOf(CORE_WORKER_THREADS), Integer.valueOf(MAX_WORKER_THREADS));
    }

    /**
     * 注册一个跨 Tick 增量执行的并行任务。
     *
     * @param name 任务名称，用于日志定位
     * @param task 任务实现
     * @return 任务注销句柄
     */
    public ParallelTickSubscription register(String name, ParallelTickStage stage, ParallelTickTask task) {
        RegisteredTask registeredTask = new RegisteredTask(name, stage, task);
        getTasks(stage).add(registeredTask);
        try {
            registeredTask.start();
        } catch (RuntimeException e) {
            getTasks(stage).remove(registeredTask);
            throw e;
        }
        MyMod.LOG.debug("[ParallelTick] Registered {} task: {}", stage, name);
        return () -> unregister(registeredTask);
    }

    public ParallelTickSubscription registerPre(String name, ParallelTickTask task) {
        return register(name, ParallelTickStage.SERVER_PRE, task);
    }

    public ParallelTickSubscription registerPost(String name, ParallelTickTask task) {
        return register(name, ParallelTickStage.SERVER_POST, task);
    }

    public ParallelTickSubscription registerClientPre(String name, ParallelTickTask task) {
        return register(name, ParallelTickStage.CLIENT_PRE, task);
    }

    public ParallelTickSubscription registerClientPost(String name, ParallelTickTask task) {
        return register(name, ParallelTickStage.CLIENT_POST, task);
    }

    /**
     * @return 当前已注册任务数
     */
    public int getRegisteredTaskCount() {
        return serverPreTasks.size() + serverPostTasks.size() + clientPreTasks.size() + clientPostTasks.size();
    }

    /**
     * 关闭执行器并清空任务。
     */
    public void shutdown() {
        running = false;
        stateLock.lock();
        try {
            for (WindowState window : windows.values()) {
                window.open = false;
            }
            windowChanged.signalAll();
            workersIdle.signalAll();
        } finally {
            stateLock.unlock();
        }

        for (RegisteredTask registeredTask : serverPreTasks) {
            registeredTask.shutdown();
        }

        for (RegisteredTask registeredTask : serverPostTasks) {
            registeredTask.shutdown();
        }

        for (RegisteredTask registeredTask : clientPreTasks) {
            registeredTask.shutdown();
        }

        for (RegisteredTask registeredTask : clientPostTasks) {
            registeredTask.shutdown();
        }

        workerPool.shutdown();

        boolean interrupted = false;
        boolean warned = false;
        while (!workerPool.isTerminated()) {
            try {
                if (!workerPool.awaitTermination(3L, TimeUnit.SECONDS) && !warned) {
                    warned = true;
                    MyMod.LOG.warn("[ParallelTick] Worker pool did not terminate within timeout");
                }
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }

        serverPreTasks.clear();
        serverPostTasks.clear();
        clientPreTasks.clear();
        clientPostTasks.clear();
        stateLock.lock();
        try {
            for (WindowState window : windows.values()) {
                window.context = null;
            }
        } finally {
            stateLock.unlock();
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    public void beginStage(ParallelTickStage stage) {
        long tickId = tickCounter.incrementAndGet();
        long startNanoTime = System.nanoTime();
        long deadlineNanoTime = startNanoTime + getConfiguredWindowBudgetNanos(stage);

        stateLock.lock();
        try {
            WindowState window = getWindow(stage);
            if (window.open || window.activeWorkers > 0) {
                throw new IllegalStateException("Parallel tick stage already active: " + stage);
            }
            window.tickId = tickId;
            window.scheduledTasks = 0;
            window.context = new ParallelTickContext(
                tickId,
                startNanoTime,
                deadlineNanoTime,
                stage);
            window.open = true;
            windowChanged.signalAll();
        } finally {
            stateLock.unlock();
        }
    }

    public void endStage(ParallelTickStage stage) {
        waitForAvailableWindow(stage);

        stateLock.lock();
        boolean interrupted = false;
        try {
            WindowState window = getWindow(stage);
            if (!window.open && window.context == null && window.activeWorkers == 0) {
                return;
            }

            window.open = false;
            windowChanged.signalAll();

            while (window.activeWorkers > 0) {
                try {
                    workersIdle.await();
                } catch (InterruptedException e) {
                    interrupted = true;
                    MyMod.LOG.warn("[ParallelTick] Interrupted while waiting {} workers to stop on tick {}",
                        stage, Long.valueOf(window.tickId), e);
                }
            }
            window.context = null;
        } finally {
            stateLock.unlock();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * 在该 stage 仍有可推进工作（或基线语义下仍有注册任务）时让出主线程。
     *
     * <p>决策完全交给 {@link ParallelBudgetPolicy}：deadline 档等价基线（等到窗口 deadline
     * 或任务清空），slice 档在「没有活跃分片且每个注册任务都已获得本 tick 调度机会」时立即
     * 返回。等待输入的任务在此按轮转顺序准备，准备与 worker 共用冻结 deadline。
     * 无进展时等待条件信号，不重复执行任务或准备回调；窗口关闭与 worker 屏障由
     * {@link #endStage(ParallelTickStage)} 完成。</p>
     */
    private void waitForAvailableWindow(ParallelTickStage stage) {
        ParallelTickContext snapshot;
        stateLock.lock();
        try {
            WindowState window = getWindow(stage);
            if (!window.open || window.context == null || getTasks(stage).isEmpty()) {
                return;
            }
            snapshot = window.context;
        } finally {
            stateLock.unlock();
        }

        boolean sliceActive = usesSliceBudget(stage);
        while (true) {
            RegisteredTask waitingTask;
            stateLock.lock();
            try {
                WindowState window = getWindow(stage);
                if (!running || !window.open || window.context != snapshot || !snapshot.hasTimeLeft()) {
                    return;
                }
                waitingTask = claimWaitingTask(stage, window);
                if (waitingTask == null) {
                    // 首次调度及准备完成后的交接也算可推进，slice 档不能提前关窗丢掉机会。
                    int pendingWorkers = window.activeWorkers + (hasPendingWorker(stage, window) ? 1 : 0);
                    boolean shouldWait = ParallelBudgetPolicy.shouldMainThreadWait(
                        sliceActive,
                        getTasks(stage).size(),
                        pendingWorkers,
                        window.scheduledTasks,
                        System.nanoTime(),
                        snapshot.getDeadlineNanoTime());
                    if (!shouldWait) {
                        return;
                    }
                    try {
                        windowChanged.awaitNanos(snapshot.getDeadlineNanoTime() - System.nanoTime());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            } finally {
                stateLock.unlock();
            }
            if (waitingTask != null) {
                prepareWaitingTask(waitingTask, snapshot);
            }
        }
    }

    /** stateLock 内只领取准备权；World 与 Mod 回调始终在锁外。 */
    private RegisteredTask claimWaitingTask(ParallelTickStage stage, WindowState window) {
        RegisteredTask selected = null;
        int selectedIndex = -1;
        int index = 0;
        for (RegisteredTask candidate : getTasks(stage)) {
            if (candidate.active && !candidate.cancelRequested && !candidate.inSlice && !candidate.preparing
                    && candidate.state == ParallelTaskState.WAITING
                    && candidate.noPreparationProgressTickId != window.tickId) {
                if (selected == null || index >= window.preparationCursor) {
                    selected = candidate;
                    selectedIndex = index;
                }
                if (index >= window.preparationCursor) {
                    break;
                }
            }
            index++;
        }
        if (selected != null) {
            selected.preparing = true;
            recordSchedulingOpportunity(selected, window);
            // 游标不在 beginStage 重置，预算先耗尽时下一窗口从后继任务开始。
            window.preparationCursor = selectedIndex + 1;
        }
        return selected;
    }

    private boolean hasPendingWorker(ParallelTickStage stage, WindowState window) {
        for (RegisteredTask task : getTasks(stage)) {
            if (task.active && !task.cancelRequested
                    && (task.resumeRequested || (task.scheduledTickId != window.tickId
                        && task.state != ParallelTaskState.WAITING))) {
                return true;
            }
        }
        return false;
    }

    private void prepareWaitingTask(RegisteredTask registeredTask, ParallelTickContext context) {
        long revision = registeredTask.waitingRevision;
        Throwable failure = null;
        try {
            revision = registeredTask.task.preparationRevision();
            if (revision == registeredTask.waitingRevision
                    && running && !registeredTask.cancelRequested && context.hasTimeLeft()) {
                registeredTask.task.prepare(
                    () -> running && !registeredTask.cancelRequested && context.hasTimeLeft());
                revision = registeredTask.task.preparationRevision();
            }
        } catch (Throwable e) {
            failure = e;
        } finally {
            stateLock.lock();
            try {
                registeredTask.preparing = false;
                if (failure != null) {
                    registeredTask.preparationFailure = failure;
                }
                if (registeredTask.cancelRequested || registeredTask.preparationFailure != null) {
                    reserveTerminationBoundary(registeredTask);
                } else if (registeredTask.active && revision != registeredTask.waitingRevision) {
                    registeredTask.state = ParallelTaskState.REGISTERED;
                    registeredTask.resumeRequested = true;
                } else {
                    registeredTask.noPreparationProgressTickId = context.getTickId();
                }
                windowChanged.signalAll();
            } finally {
                stateLock.unlock();
            }
        }
    }

    /** @return 本 stage 是否使用 slice 档并行让出预算（仅客户端 stage 且档位为 slice）。 */
    private static boolean usesSliceBudget(ParallelTickStage stage) {
        return ParallelBudgetPolicy.usesSliceBudget(
            ParallelBudgetMode.fromId(Config.parallelBudgetMode), stage);
    }

    /** @return 本次窗口冻结的并行预算纳秒数（档位与 stage 共同决定）。 */
    private long getConfiguredWindowBudgetNanos(ParallelTickStage stage) {
        return ParallelBudgetPolicy.windowBudgetNanos(
            usesSliceBudget(stage),
            Config.tickBudgetMs,
            Config.parallelSliceBudgetMs);
    }

    /**
     * 返回当前 stage 已冻结的共享时间预算。
     *
     * <p>调用方在对应 Tick stage 的开放窗口内使用此快照开始工作。</p>
     */
    public TickTimeBudget currentTimeBudget(ParallelTickStage stage) {
        stateLock.lock();
        try {
            WindowState window = getWindow(stage);
            return window.open ? window.context : null;
        } finally {
            stateLock.unlock();
        }
    }

    private void unregister(RegisteredTask registeredTask) {
        if (getTasks(registeredTask.stage).contains(registeredTask)) {
            if (registeredTask.requestCancel("subscription-unregister")) {
                MyMod.LOG.debug("[ParallelTick] Cancellation requested for {} task: {}", registeredTask.stage, registeredTask.name);
            }
        }
    }

    private CopyOnWriteArrayList<RegisteredTask> getTasks(ParallelTickStage stage) {
        switch (stage) {
            case SERVER_PRE:
                return serverPreTasks;
            case SERVER_POST:
                return serverPostTasks;
            case CLIENT_PRE:
                return clientPreTasks;
            case CLIENT_POST:
                return clientPostTasks;
            default:
                throw new IllegalArgumentException("Unsupported stage: " + stage);
        }
    }

    private WindowState getWindow(ParallelTickStage stage) {
        WindowState window = windows.get(stage);
        if (window == null) {
            throw new IllegalArgumentException("Unsupported stage: " + stage);
        }
        return window;
    }

    private static EnumMap<ParallelTickStage, WindowState> createWindows() {
        EnumMap<ParallelTickStage, WindowState> result =
            new EnumMap<ParallelTickStage, WindowState>(ParallelTickStage.class);
        for (ParallelTickStage stage : ParallelTickStage.values()) {
            result.put(stage, new WindowState());
        }
        return result;
    }

    private static final class WindowState {
        private boolean open;
        private long tickId;
        private ParallelTickContext context;
        private int activeWorkers;
        /** 本窗口已获得过调度机会的注册任务数（slice 档主线程提前返回判定用）。 */
        private int scheduledTasks;
        private int preparationCursor;
    }

    private final class RegisteredTask implements Runnable {
        private final String name;
        private final ParallelTickStage stage;
        private final ParallelTickTask task;
        private volatile boolean active = true;
        private volatile boolean cancelRequested = false;
        private volatile String cancelReason = "";
        private volatile ParallelTaskState state = ParallelTaskState.REGISTERED;
        private long observedTickId = -1L;
        /** 本任务最近获得调度机会的窗口 tickId（受 stateLock 保护）。 */
        private long scheduledTickId = Long.MIN_VALUE;
        /** 以下输入握手状态均由 stateLock 保护。 */
        private boolean inSlice;
        private boolean preparing;
        private boolean resumeRequested;
        private boolean terminationReserved;
        private long waitingRevision;
        private long noPreparationProgressTickId = Long.MIN_VALUE;
        private Throwable preparationFailure;

        private RegisteredTask(String name, ParallelTickStage stage, ParallelTickTask task) {
            this.name = name;
            this.stage = stage;
            this.task = task;
        }

        private void start() {
            try {
                workerPool.submit(this);
            } catch (RejectedExecutionException e) {
                MyMod.LOG.error("[ParallelTick] Worker pool exhausted, refuse task: {}", name, e);
                active = false;
                throw e;
            }
        }

        private void shutdown() {
            requestCancel("executor-shutdown");
        }

        private boolean requestCancel(String reason) {
            boolean newlyRequested;
            stateLock.lock();
            try {
                if (!active) {
                    return false;
                }
                newlyRequested = !cancelRequested;
                if (newlyRequested) {
                    cancelRequested = true;
                    cancelReason = reason == null ? "unknown" : reason;
                }
                if (!inSlice) {
                    state = ParallelTaskState.CANCEL_REQUESTED;
                    reserveTerminationBoundary(this);
                }
                windowChanged.signalAll();
            } finally {
                stateLock.unlock();
            }

            if (newlyRequested) {
                try {
                    task.onCancelRequested(cancelReason);
                } catch (RuntimeException | LinkageError e) {
                    MyMod.LOG.warn("[ParallelTick] Task cancel callback failed: {}", name, e);
                }
            }
            return newlyRequested;
        }

        @Override
        public void run() {
            try {
                while (running && active && !Thread.currentThread().isInterrupted()) {
                    ParallelTickContext context = awaitNextWindow();
                    if (context == null) {
                        break;
                    }
                    runSlicesInCurrentTick(context);
                }
            } finally {
                stateLock.lock();
                try {
                    // 输入生产者退出后才清理，取消及 deadline 均不能制造 prepare/close 并发。
                    while (preparing) {
                        windowChanged.awaitUninterruptibly();
                    }
                    reserveTerminationBoundary(this);
                } finally {
                    stateLock.unlock();
                }
                try {
                    if (active) {
                        if (preparationFailure != null) {
                            MyMod.LOG.error("[ParallelTick] Task failed: {}", name, preparationFailure);
                        }
                        finishTask(preparationFailure != null || (running && !cancelRequested)
                            ? ParallelTaskState.FAILED : ParallelTaskState.TERMINATED);
                    }
                } finally {
                    releaseTerminationBoundary(this);
                }
            }
        }

        private ParallelTickContext awaitNextWindow() {
            stateLock.lock();
            try {
                WindowState window = getWindow(stage);
                while (running && active
                    && (preparing || (!cancelRequested && preparationFailure == null
                        && (!window.open || window.context == null
                            || state == ParallelTaskState.WAITING
                            || (observedTickId == window.tickId && !resumeRequested))))) {
                    try {
                        windowChanged.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                }

                if (!running || !active || cancelRequested || preparationFailure != null
                        || !window.open || window.context == null) {
                    return null;
                }

                observedTickId = window.tickId;
                return window.context;
            } finally {
                stateLock.unlock();
            }
        }

        private void runSlicesInCurrentTick(ParallelTickContext context) {
            while (running && active) {
                if (!enterWorker(this, context)) {
                    return;
                }

                ParallelTaskResult result = ParallelTaskResult.YIELDED;
                try {
                    // 在 run 前取 revision，输入在返回 WAITING 前就已完成时也不会漏掉唤醒。
                    long preparationBefore = task.preparationRevision();
                    ParallelTickControl control = new RegisteredTaskControl(this, context);
                    state = cancelRequested ? ParallelTaskState.TERMINATING : ParallelTaskState.RUNNING;
                    result = task.run(control);
                    if (result == null) {
                        result = ParallelTaskResult.YIELDED;
                    }
                    if (cancelRequested && result != ParallelTaskResult.TERMINATED) {
                        result = ParallelTaskResult.TERMINATED;
                    }

                    if (handleTaskResult(result, preparationBefore)) {
                        return;
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    MyMod.LOG.warn("[ParallelTick] Task interrupted: {}", name, e);
                    if (cancelRequested) {
                        finishTask(ParallelTaskState.TERMINATED);
                    } else {
                        finishTask(ParallelTaskState.FAILED);
                    }
                    return;
                } catch (Exception | LinkageError e) {
                    MyMod.LOG.error("[ParallelTick] Task failed: {}", name, e);
                    finishTask(ParallelTaskState.FAILED);
                    return;
                } finally {
                    exitWorker(this);
                }

                if (result == ParallelTaskResult.YIELDED || !isWindowStillUsable(context)) {
                    return;
                }
            }
        }

        private boolean handleTaskResult(ParallelTaskResult result, long preparationBefore) {
            switch (result) {
                case CONTINUE:
                    state = cancelRequested ? ParallelTaskState.CANCEL_REQUESTED : ParallelTaskState.REGISTERED;
                    return false;
                case YIELDED:
                    state = cancelRequested ? ParallelTaskState.CANCEL_REQUESTED : ParallelTaskState.YIELDED;
                    return true;
                case WAITING:
                    stateLock.lock();
                    try {
                        waitingRevision = preparationBefore;
                        state = cancelRequested ? ParallelTaskState.CANCEL_REQUESTED : ParallelTaskState.WAITING;
                    } finally {
                        stateLock.unlock();
                    }
                    return true;
                case COMPLETED:
                    finishTask(ParallelTaskState.COMPLETED);
                    MyMod.LOG.debug("[ParallelTick] {} task completed: {}", stage, name);
                    return true;
                case TERMINATED:
                    finishTask(ParallelTaskState.TERMINATED);
                    MyMod.LOG.debug("[ParallelTick] {} task terminated: {}, reason={}", stage, name, cancelReason);
                    return true;
                default:
                    state = ParallelTaskState.YIELDED;
                    return true;
            }
        }

        private void finishTask(ParallelTaskState finalState) {
            stateLock.lock();
            try {
                if (!active) {
                    return;
                }
                active = false;
                state = finalState;
                resumeRequested = false;
            } finally {
                stateLock.unlock();
            }
            getTasks(stage).remove(this);
            if (finalState == ParallelTaskState.TERMINATED || finalState == ParallelTaskState.FAILED) {
                try {
                    task.cleanupAfterTermination();
                } catch (RuntimeException | LinkageError e) {
                    state = ParallelTaskState.FAILED;
                    MyMod.LOG.warn("[ParallelTick] Task termination cleanup failed: {}", name, e);
                }
            }
            stateLock.lock();
            try {
                windowChanged.signalAll();
            } finally {
                stateLock.unlock();
            }
        }

        private boolean isWindowStillUsable(ParallelTickContext context) {
            stateLock.lock();
            try {
                WindowState window = getWindow(stage);
                return running
                    && active
                    && window.open
                    && window.context == context
                    && window.tickId == context.getTickId()
                    && context.hasTimeLeft();
            } finally {
                stateLock.unlock();
            }
        }
    }

    private boolean enterWorker(RegisteredTask task, ParallelTickContext context) {
        stateLock.lock();
        try {
            WindowState window = getWindow(context.getStage());
            // 与 activeWorkers 入场同锁交接，主线程不会在两者之间误判 slice 已无工作。
            task.resumeRequested = false;
            if (!running
                || !task.active
                || task.cancelRequested
                || task.preparing
                || task.inSlice
                || !window.open
                || window.context != context
                || window.tickId != context.getTickId()
                || !context.hasTimeLeft()) {
                return false;
            }

            task.inSlice = true;
            window.activeWorkers++;
            recordSchedulingOpportunity(task, window);
            return true;
        } finally {
            stateLock.unlock();
        }
    }

    private void recordSchedulingOpportunity(RegisteredTask task, WindowState window) {
        if (task.scheduledTickId != window.tickId) {
            task.scheduledTickId = window.tickId;
            window.scheduledTasks++;
        }
    }

    private void exitWorker(RegisteredTask task) {
        stateLock.lock();
        try {
            WindowState window = getWindow(task.stage);
            task.inSlice = false;
            window.activeWorkers--;
            if (task.cancelRequested && task.active) {
                reserveTerminationBoundary(task);
            }
            if (window.activeWorkers <= 0) {
                workersIdle.signalAll();
            }
            windowChanged.signalAll();
        } finally {
            stateLock.unlock();
        }
    }

    /** 闲置取消同样保留当前屏障席位，直到原 worker 完成清理。调用方持有 stateLock。 */
    private void reserveTerminationBoundary(RegisteredTask task) {
        WindowState window = getWindow(task.stage);
        if (task.active && !task.inSlice && !task.preparing && !task.terminationReserved
                && window.context != null) {
            task.terminationReserved = true;
            window.activeWorkers++;
        }
    }

    private void releaseTerminationBoundary(RegisteredTask task) {
        stateLock.lock();
        try {
            if (task.terminationReserved) {
                task.terminationReserved = false;
                getWindow(task.stage).activeWorkers--;
                workersIdle.signalAll();
                windowChanged.signalAll();
            }
        } finally {
            stateLock.unlock();
        }
    }

    private final class RegisteredTaskControl implements ParallelTickControl {

        private final RegisteredTask registeredTask;
        private final ParallelTickContext context;

        private RegisteredTaskControl(RegisteredTask registeredTask, ParallelTickContext context) {
            this.registeredTask = registeredTask;
            this.context = context;
        }

        @Override
        public long getTickId() {
            return context.getTickId();
        }

        @Override
        public ParallelTickStage getStage() {
            return context.getStage();
        }

        @Override
        public boolean isWindowOpen() {
            stateLock.lock();
            try {
                WindowState window = getWindow(registeredTask.stage);
                return running
                    && window.open
                    && window.context == context
                    && window.tickId == context.getTickId();
            } finally {
                stateLock.unlock();
            }
        }

        @Override
        public boolean isCancelRequested() {
            return registeredTask.cancelRequested || !running;
        }

        @Override
        public boolean shouldYield() {
            return isCancelRequested() || !context.hasTimeLeft() || !isWindowOpen();
        }

        @Override
        public long getElapsedNanoTime() {
            return context.getElapsedNanoTime();
        }

        @Override
        public String getCancelReason() {
            return registeredTask.cancelReason;
        }
    }

    private static final class ParallelWorkerThreadFactory implements ThreadFactory {

        private final BlockingQueue<Integer> workerSlots = new java.util.concurrent.ArrayBlockingQueue<Integer>(MAX_WORKER_THREADS);

        private ParallelWorkerThreadFactory() {
            for (int i = 1; i <= MAX_WORKER_THREADS; i++) {
                workerSlots.offer(Integer.valueOf(i));
            }
        }

        @Override
        public Thread newThread(final Runnable runnable) {
            final Integer workerSlot = workerSlots.poll();
            if (workerSlot == null) {
                throw new IllegalStateException("Parallel tick worker slots exhausted");
            }

            Thread thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        runnable.run();
                    } finally {
                        workerSlots.offer(workerSlot);
                    }
                }
            }, "Qz-ParallelTick-worker-" + workerSlot.intValue());
            thread.setDaemon(true);
            return thread;
        }
    }
}
