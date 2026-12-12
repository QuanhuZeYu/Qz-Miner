package club.heiqi.qz_miner.chain.client.verify;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder;
import club.heiqi.qz_miner.chain.client.ChainPreviewSceneUpdate;
import club.heiqi.qz_miner.chain.client.ChainPreviewState;
import club.heiqi.qz_miner.parallel.ParallelTaskResult;
import club.heiqi.qz_miner.parallel.ParallelTickControl;
import club.heiqi.qz_miner.parallel.ParallelTickStage;
import club.heiqi.qz_miner.parallel.ParallelTickSubscription;
import club.heiqi.qz_miner.parallel.ParallelTickTask;

/**
 * 驱动生产缓存的调度、场景交接与提交确认；包私有入口通过反射调用。
 *
 * <p>驱动语义与生产一致：注册观察者 → 状态变更 → 缓存调度 BuildTask → 用永不 yield 的控制对象
 * 跑完整分片 → 取场景事务 → 显式确认提交。仅驱动不复制实现。</p>
 */
public final class VerifyRenderCacheHarness {

    private final Object cache;
    private final ChainPreviewState state;
    private final Class<?> cacheType;
    private final List<ParallelTickTask> scheduled = new ArrayList<ParallelTickTask>();
    private int scheduledTotal;
    private long tickId;

    public VerifyRenderCacheHarness(ChainPreviewState state) {
        this(state, new ChainPreviewMeshBuilder());
    }

    public VerifyRenderCacheHarness(ChainPreviewState state, final ChainPreviewMeshBuilder builder) {
        this.state = state;
        try {
            cacheType = Class.forName("club.heiqi.qz_miner.chain.client.ChainPreviewRenderCache");
            Class<?> schedulerType =
                Class.forName("club.heiqi.qz_miner.chain.client.ChainPreviewRenderCache$TaskScheduler");
            Object scheduler = Proxy.newProxyInstance(
                schedulerType.getClassLoader(), new Class<?>[] {schedulerType}, new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] arguments) {
                        if ("schedule".equals(method.getName()) && arguments != null && arguments.length == 1) {
                            scheduled.add((ParallelTickTask) arguments[0]);
                            scheduledTotal++;
                            return new ParallelTickSubscription() {
                                @Override
                                public void unregister() {
                                    // 测试用：不实际注销
                                }
                            };
                        }
                        return null;
                    }
                });
            Constructor<?> constructor = cacheType.getDeclaredConstructor(
                ChainPreviewState.class, ChainPreviewMeshBuilder.class, schedulerType);
            constructor.setAccessible(true);
            cache = constructor.newInstance(state, builder, scheduler);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("无法构造 ChainPreviewRenderCache harness", failure);
        }
    }

    /** 注册到状态观察者（等价生产 observeState）。 */
    public void observe() {
        invoke("observeState");
    }

    /** 注入视觉设置快照（等价生产 1 Hz 采样路径；内部字段名变更需同步此处）。 */
    public void setVisualSettings(club.heiqi.qz_miner.chain.client.ChainPreviewVisualSettings settings) {
        try {
            java.lang.reflect.Field field = cacheType.getDeclaredField("visualSettings");
            field.setAccessible(true);
            field.set(cache, settings);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("无法注入 visualSettings", failure);
        }
    }

    /** @return 被驱动的缓存实例（仅用于反射读取内部状态，测试包内使用）。 */
    public Object cache() {
        return cache;
    }

    /** @return 累计被调度的分片次数（用于断言「无待构建工作不得产生空转任务」）。 */
    public int scheduledTotal() {
        return scheduledTotal;
    }

    /** 跑完全部已调度分片（永不 yield，等价构建线程跑完整窗口）。 */
    public int runScheduled() {
        List<ParallelTickTask> pending = new ArrayList<ParallelTickTask>(scheduled);
        scheduled.clear();
        int executed = 0;
        for (ParallelTickTask task : pending) {
            ParallelTaskResult result;
            try {
                result = task.run(new Control(++tickId));
            } catch (Exception failure) {
                throw new IllegalStateException("分片执行失败", failure);
            }
            executed++;
            if (result == ParallelTaskResult.YIELDED) {
                scheduled.add(task);
            }
        }
        return executed;
    }

    /** 跑分片直到出现发布（或达到上限），返回执行次数。 */
    public int runUntilSceneUpdate(int maxRounds) {
        int executed = 0;
        for (int round = 0; round < maxRounds; round++) {
            executed += runScheduled();
            if (peekSceneUpdate() != null) {
                return executed;
            }
            if (scheduled.isEmpty()) {
                return executed;
            }
        }
        return executed;
    }

    /** 取走事务仍占用背压；接收方提交后必须显式确认。 */
    public ChainPreviewSceneUpdate pollSceneUpdate() {
        return (ChainPreviewSceneUpdate) invoke("pollSceneUpdate");
    }

    /** 只读查看是否有待消费发布（不消费）。 */
    public ChainPreviewSceneUpdate peekSceneUpdate() {
        try {
            java.lang.reflect.Field field =
                cacheType.getDeclaredField("pending");
            field.setAccessible(true);
            return (ChainPreviewSceneUpdate) field.get(cache);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("无法读取待交接场景", failure);
        }
    }

    public ChainPreviewState state() {
        return state;
    }

    public void acknowledgeScene(ChainPreviewSceneUpdate update) {
        try {
            Method method = cacheType.getDeclaredMethod("acknowledgeScene", long.class, int.class, long.class);
            method.setAccessible(true);
            method.invoke(cache, update.getLifecycleEpoch(), update.getGeneration(), update.getSceneRevision());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("无法确认场景提交", failure);
        }
    }

    private Object invoke(String name) {
        try {
            Method method = cacheType.getDeclaredMethod(name);
            method.setAccessible(true);
            return method.invoke(cache);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("无法调用 ChainPreviewRenderCache." + name, failure);
        }
    }

    /** 永不 yield 的控制对象：让分片一次跑完。 */
    private static final class Control implements ParallelTickControl {

        private final long tick;

        Control(long tick) {
            this.tick = tick;
        }

        @Override
        public long getTickId() {
            return tick;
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
}
