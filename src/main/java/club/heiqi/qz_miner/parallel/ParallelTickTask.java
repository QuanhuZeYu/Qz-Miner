package club.heiqi.qz_miner.parallel;

import java.util.function.BooleanSupplier;

/**
 * 并行 Tick 分片任务。
 *
 * 任务必须在单个分片内保持有界，并在安全边界响应控制对象中的取消与让出信号。
 */
@FunctionalInterface
public interface ParallelTickTask {

    /**
     * 执行一次任务分片。
     *
     * @param control 当前 Tick 控制对象
     * @return 当前分片的结构化结果
     * @throws Exception 任务执行异常
     */
    ParallelTaskResult run(ParallelTickControl control) throws Exception;

    /** 在所属 stage 的主线程准备等待中的输入；不会与本任务的 run 或清理并发。 */
    default void prepare(BooleanSupplier hasBudget) throws Exception {
    }

    /** 只读、跨线程可见的准备进度；没有变化时不会在同一窗口重复调度 WAITING 任务。 */
    default long preparationRevision() {
        return 0L;
    }

    /**
     * 请求取消时的通知钩子，任务可在此记录原因或触发轻量清理。
     *
     * @param reason 取消原因
     */
    default void onCancelRequested(String reason) {
    }

    /**
     * 任务确认终止或失败后的清理钩子。
     */
    default void cleanupAfterTermination() {
    }
}
