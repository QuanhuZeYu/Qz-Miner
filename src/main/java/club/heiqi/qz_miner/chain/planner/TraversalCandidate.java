package club.heiqi.qz_miner.chain.planner;

import java.util.Queue;

import club.heiqi.qz_miner.parallel.ParallelTickControl;

/** 邻居或空间坐标的接纳事务；保存已读坐标，filter 恢复时不重读世界。 */
final class TraversalCandidate {
    private ChainTarget pending;
    private ChainTarget pinned;
    private RuleReadContext reads;

    boolean isPending() {
        return pending != null;
    }

    void clear() {
        release();
        pending = null;
    }

    private void release() {
        if (pinned != null) {
            reads.release(pinned);
            pinned = null;
            reads = null;
        }
    }

    TraversalStepResult read(ChainSearchContext context, ParallelTickControl control, ChainTarget target) {
        if (pinned == null && target != null) {
            RuleReadContext owner = context.getRuleReads();
            if (!owner.pin(target)) {
                return PlanningCandidateGate.yieldOrTerminate(control);
            }
            pinned = target;
            reads = owner;
        }
        PlanningCandidateGate.CommitResult result = context.tryCommitPlanningCandidate(control, target);
        TraversalStepResult stopped = PlanningCandidateGate.commitStep(result, control);
        if (stopped != null) {
            return stopped;
        }
        if (result == PlanningCandidateGate.CommitResult.AIR_COMMITTED) {
            context.getVisited().add(target);
            release();
        } else {
            pending = target;
        }
        return TraversalStepResult.CONTINUE;
    }

    TraversalStepResult filter(ChainSearchContext context, ParallelTickControl control, Queue<ChainTarget> frontier) {
        PlanningCandidateGate.FilterResult result = context.tryCommitPlanningCandidateFilter(control, pending);
        TraversalStepResult stopped = PlanningCandidateGate.filterStep(result, control);
        if (stopped != null) {
            return stopped;
        }
        ChainTarget committed = pending;
        pending = null;
        if (context.getVisited().add(committed) && result == PlanningCandidateGate.FilterResult.ACCEPTED) {
            frontier.add(committed);
        }
        release();
        return TraversalStepResult.CONTINUE;
    }
}
