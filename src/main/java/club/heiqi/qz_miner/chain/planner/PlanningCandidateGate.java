package club.heiqi.qz_miner.chain.planner;

import club.heiqi.qz_miner.parallel.ParallelTickControl;

/**
 * planning 候选读取与状态提交之间的 deadline 事务门。
 *
 * <p>调用方只有在 {@link CommitResult#AIR_COMMITTED} 或
 * {@link CommitResult#NORMAL_COMMITTED} 时才能推进 cursor、visited、frontier 或 queue。
 * deadline 只阻止下一次读取；已经开始的世界读取提交一次后，由调用方在下一安全点让出。</p>
 */
final class PlanningCandidateGate {

    CommitResult tryCommit(
        ParallelTickControl control,
        ChainTarget target,
        CandidateBlockReader blockReader) {
        CommitResult beforeRead = stopResult(control);
        if (beforeRead != null) {
            return beforeRead;
        }

        if (blockReader != null && !blockReader.isReady(target)) {
            if (control.isCancelRequested()) {
                return CommitResult.TERMINATED;
            }
            return control.shouldYield() ? CommitResult.YIELDED : CommitResult.WAITING;
        }
        boolean observedAir = blockReader != null && blockReader.isOriginalAir(target);
        if (control == null || control.isCancelRequested()) {
            return CommitResult.TERMINATED;
        }
        return observedAir ? CommitResult.AIR_COMMITTED : CommitResult.NORMAL_COMMITTED;
    }

    FilterResult tryCommitFilter(
        ParallelTickControl control,
        ChainTarget target,
        ChainCandidateFilter candidateFilter) {
        if (control == null || control.isCancelRequested()) {
            return FilterResult.TERMINATED;
        }
        if (control.shouldYield()) {
            return FilterResult.YIELDED;
        }

        boolean accepted = candidateFilter != null && candidateFilter.canTraverse(target);
        if (control.isCancelRequested()) {
            return FilterResult.TERMINATED;
        }
        return accepted ? FilterResult.ACCEPTED : FilterResult.REJECTED;
    }

    private CommitResult stopResult(ParallelTickControl control) {
        if (control == null || control.isCancelRequested()) {
            return CommitResult.TERMINATED;
        }
        return control.shouldYield() ? CommitResult.YIELDED : null;
    }

    /**
     * 提交结果 → 遍历步骤结论：已提交（AIR/NORMAL）返回 null 表示调用方继续；
     * WAITING/YIELDED/TERMINATED 返回对应步骤，取消始终优先于等待或让出。
     * 调用方在让出或终止结论后保存 cursor，保持循环游标所有权。
     * 全部 traverser 共用此映射。
     */
    static TraversalStepResult commitStep(CommitResult result, ParallelTickControl control) {
        switch (result) {
            case AIR_COMMITTED:
            case NORMAL_COMMITTED:
                return null;
            case WAITING:
                return waitOrTerminate(control);
            case TERMINATED:
                return TraversalStepResult.TERMINATED;
            default:
                return yieldOrTerminate(control);
        }
    }

    /** 过滤结果 → 遍历步骤结论（语义同 {@link #commitStep}）。 */
    static TraversalStepResult filterStep(FilterResult result, ParallelTickControl control) {
        if (result == FilterResult.ACCEPTED || result == FilterResult.REJECTED) {
            return null;
        }
        return result == FilterResult.TERMINATED
                ? TraversalStepResult.TERMINATED : yieldOrTerminate(control);
    }

    /** 让出/终止判定单点：真实取消升格为 TERMINATED，否则 YIELDED。 */
    static TraversalStepResult yieldOrTerminate(ParallelTickControl control) {
        return control != null && control.isCancelRequested()
                ? TraversalStepResult.TERMINATED : TraversalStepResult.YIELDED;
    }

    /** 输入尚未准备时保留候选事务；预算耗尽仍按跨 tick 让出处理。 */
    static TraversalStepResult waitOrTerminate(ParallelTickControl control) {
        if (control == null || control.isCancelRequested()) {
            return TraversalStepResult.TERMINATED;
        }
        return control.shouldYield() ? TraversalStepResult.YIELDED : TraversalStepResult.WAITING;
    }

    /** 候选坐标的方块读取边界。 */
    @FunctionalInterface
    interface CandidateBlockReader {
        default boolean isReady(ChainTarget target) { return true; }
        /** @return 读取当前坐标后，方块身份是否精确等于 {@code Blocks.air} */
        boolean isOriginalAir(ChainTarget target);
    }

    /** 候选事务的可恢复结果。 */
    enum CommitResult {
        AIR_COMMITTED,
        NORMAL_COMMITTED,
        WAITING,
        YIELDED,
        TERMINATED
    }

    /** candidate filter 事务的可恢复结果。 */
    enum FilterResult {
        ACCEPTED,
        REJECTED,
        YIELDED,
        TERMINATED
    }
}
