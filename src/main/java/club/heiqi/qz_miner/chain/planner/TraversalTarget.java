package club.heiqi.qz_miner.chain.planner;

import java.util.Iterator;
import java.util.Queue;

import club.heiqi.qz_miner.parallel.ParallelTickControl;

/** 队首目标的可恢复终裁；consumer 接纳后才确认，背压或异常均保留提交阶段。 */
final class TraversalTarget {
    private final boolean recheckFilter;
    private ChainTarget target;
    private ChainTarget pinned;
    private RuleReadContext reads;
    private Queue<ChainTarget> prefetchedFrontier;
    private int prefetchedTargets;
    private boolean frontierPrefetched;
    private Phase phase = Phase.READ_FRONTIER;

    TraversalTarget(boolean recheckFilter) {
        this.recheckFilter = recheckFilter;
    }

    ChainTarget get() {
        return target;
    }

    boolean isEmpty() {
        return target == null;
    }

    boolean isReadyToSubmit() {
        return phase == Phase.SUBMIT;
    }

    boolean isAccepted() {
        return phase == Phase.ACCEPTED;
    }

    void reset() {
        clear();
        prefetchedFrontier = null;
        prefetchedTargets = 0;
        frontierPrefetched = false;
    }

    void clear() {
        if (pinned != null) {
            reads.release(pinned);
            pinned = null;
            reads = null;
        }
        target = null;
        phase = Phase.READ_FRONTIER;
    }

    /** 每次只完成一个阶段，驱动层在阶段之间保留既有预算安全点。 */
    TraversalStepResult advance(ChainSearchContext context, ParallelTickControl control,
            ChainTargetMatcher matcher, ChainTargetConsumer consumer) {
        switch (phase) {
            case READ_FRONTIER:
                TraversalStepResult read = readFrontier(context, control);
                if (read != TraversalStepResult.CONTINUE || recheckFilter || target == null) {
                    return read;
                }
                // 空间扫描沿用队首读取后立即检查 matcher 的安全点，不额外插入阶段观察。
                return match(control, matcher);
            case FILTER:
                return filter(context, control);
            case MATCH:
                return match(control, matcher);
            case SUBMIT:
                return submit(context, control, consumer);
            default:
                return TraversalStepResult.CONTINUE;
        }
    }

    private TraversalStepResult readFrontier(ChainSearchContext context, ParallelTickControl control) {
        if (pinned == null) {
            ChainTarget next = context.getCurrentFrontier().peek();
            if (next != null) {
                RuleReadContext owner = context.getRuleReads();
                if (!owner.pin(next)) {
                    return PlanningCandidateGate.waitOrTerminate(control);
                }
                pinned = next;
                reads = owner;
            }
            prefetch(context, control);
        }
        PlanningCandidateGate.CommitResult result =
                context.tryCommitPlanningCandidate(control, context.getCurrentFrontier().peek());
        TraversalStepResult stopped = PlanningCandidateGate.commitStep(result, control);
        if (stopped != null) {
            return stopped;
        }
        target = context.getCurrentFrontier().poll();
        if (target != null && prefetchedTargets > 0) {
            prefetchedTargets--;
        }
        // BFS 换层与空间装填均等当前队列清空才追加；到尾后不在剩余短队列上反复迭代。
        if (context.getCurrentFrontier().isEmpty()) {
            frontierPrefetched = false;
        }
        if (target == null || result == PlanningCandidateGate.CommitResult.AIR_COMMITTED) {
            clear();
        } else {
            phase = recheckFilter ? Phase.FILTER : Phase.MATCH;
        }
        return TraversalStepResult.CONTINUE;
    }

    /** 队首消费只递减声明水位，低水位时才有界跳过旧窗并声明新尾段。 */
    private void prefetch(ChainSearchContext context, ParallelTickControl control) {
        Queue<ChainTarget> frontier = context.getCurrentFrontier();
        if (prefetchedFrontier != frontier) {
            prefetchedFrontier = frontier;
            prefetchedTargets = 0;
            frontierPrefetched = false;
        }
        if (frontierPrefetched || prefetchedTargets > RuleReadContext.LOOKAHEAD_TARGETS / 2) {
            return;
        }
        int remainingToSkip = prefetchedTargets;
        Iterator<ChainTarget> cursor = frontier.iterator();
        while (prefetchedTargets < RuleReadContext.LOOKAHEAD_TARGETS && cursor.hasNext()) {
            if (control.shouldYield() || control.isCancelRequested()) {
                return;
            }
            ChainTarget next = cursor.next();
            if (remainingToSkip > 0) {
                remainingToSkip--;
                continue;
            }
            context.getRuleReads().request(next);
            prefetchedTargets++;
        }
        frontierPrefetched = !cursor.hasNext();
    }

    private TraversalStepResult filter(ChainSearchContext context, ParallelTickControl control) {
        PlanningCandidateGate.FilterResult result = context.tryCommitPlanningCandidateFilter(control, target);
        TraversalStepResult stopped = PlanningCandidateGate.filterStep(result, control);
        if (stopped != null) {
            return stopped;
        }
        if (result == PlanningCandidateGate.FilterResult.REJECTED) {
            clear();
        } else {
            phase = Phase.MATCH;
        }
        return TraversalStepResult.CONTINUE;
    }

    private TraversalStepResult match(ParallelTickControl control, ChainTargetMatcher matcher) {
        if (control.shouldYield()) {
            return PlanningCandidateGate.yieldOrTerminate(control);
        }
        if (matcher.matches(target)) {
            phase = Phase.SUBMIT;
        } else {
            // CHAIN 按冻结采掘能力终裁，拒绝时结束该目标的拓扑扩展。
            clear();
        }
        return TraversalStepResult.CONTINUE;
    }

    private TraversalStepResult submit(ChainSearchContext context, ParallelTickControl control,
            ChainTargetConsumer consumer) {
        if (control.shouldYield()) {
            return PlanningCandidateGate.yieldOrTerminate(control);
        }
        if (control.isCancelRequested()) {
            return TraversalStepResult.TERMINATED;
        }
        if (!consumer.tryAccept(target)) {
            return PlanningCandidateGate.waitOrTerminate(control);
        }
        context.incrementConfirmedCount();
        phase = Phase.ACCEPTED;
        return TraversalStepResult.CONTINUE;
    }

    private enum Phase {
        READ_FRONTIER, FILTER, MATCH, SUBMIT, ACCEPTED
    }
}
