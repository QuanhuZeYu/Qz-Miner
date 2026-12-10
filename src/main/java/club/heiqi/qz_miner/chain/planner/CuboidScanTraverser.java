package club.heiqi.qz_miner.chain.planner;

import club.heiqi.qz_miner.chain.selection.CuboidBounds;
import club.heiqi.qz_miner.parallel.ParallelTickControl;

/** 以单坐标游标预算化扫描冻结 inclusive 选区，不预展开体积。 */
public final class CuboidScanTraverser implements BudgetedChainTraverser {

    private final CuboidBounds bounds;
    private int x;
    private int y;
    private int z;
    private ChainTarget currentTarget;
    private RuleReadContext pinnedReads;
    private Phase phase;
    private boolean finished;

    public CuboidScanTraverser(CuboidBounds bounds) {
        if (bounds == null) throw new IllegalArgumentException("bounds must not be null");
        this.bounds = bounds;
    }

    @Override
    public void seed(ChainSearchContext context) {
        release();
        x = bounds.getMinX();
        y = bounds.getMinY();
        z = bounds.getMinZ();
        currentTarget = null;
        phase = Phase.COMMIT_CANDIDATE;
        finished = false;
        if (context != null) context.setScanDepth(0);
    }

    @Override
    public TraversalStepResult step(ChainSearchContext context, ParallelTickControl control,
            ChainTargetMatcher matcher, ChainTargetConsumer consumer) {
        if (context == null || control == null || matcher == null || consumer == null) {
            return TraversalStepResult.COMPLETED;
        }
        while (!finished) {
            if (control.isCancelRequested()) return TraversalStepResult.TERMINATED;
            if (context.getConfirmedCount() >= context.getMaxTargets()) return TraversalStepResult.COMPLETED;
            if (control.shouldYield()) return TraversalStepResult.YIELDED;

            if (currentTarget == null) {
                currentTarget = new ChainTarget(x, y, z);
            }
            if (pinnedReads == null) {
                RuleReadContext reads = context.getRuleReads();
                if (!reads.isReady(currentTarget)) {
                    prefetch(context);
                }
                if (!reads.pin(currentTarget)) {
                    return yieldOrTerminate(control);
                }
                pinnedReads = reads;
            }
            if (phase == Phase.COMMIT_CANDIDATE) {
                PlanningCandidateGate.CommitResult result =
                        context.tryCommitPlanningCandidate(control, currentTarget);
                TraversalStepResult committed = PlanningCandidateGate.commitStep(result, control);
                if (committed != null) return committed;
                if (result == PlanningCandidateGate.CommitResult.AIR_COMMITTED) {
                    advance();
                    continue;
                }
                phase = Phase.CHECK_FILTER;
            }

            if (phase == Phase.CHECK_FILTER) {
                PlanningCandidateGate.FilterResult filterResult =
                        context.tryCommitPlanningCandidateFilter(control, currentTarget);
                TraversalStepResult filtered = PlanningCandidateGate.filterStep(filterResult, control);
                if (filtered != null) {
                    return filtered;
                }
                if (filterResult == PlanningCandidateGate.FilterResult.REJECTED) {
                    advance();
                    continue;
                }
                phase = Phase.CHECK_MATCHER;
            }

            if (phase == Phase.CHECK_MATCHER) {
                if (control.shouldYield()) return yieldOrTerminate(control);
                if (!matcher.matches(currentTarget)) {
                    advance();
                    continue;
                }
                phase = Phase.SUBMIT_TARGET;
            }

            if (control.shouldYield()) return yieldOrTerminate(control);
            if (control.isCancelRequested()) return TraversalStepResult.TERMINATED;
            consumer.accept(currentTarget);
            context.incrementConfirmedCount();
            advance();
        }
        return TraversalStepResult.COMPLETED;
    }

    private void advance() {
        release();
        currentTarget = null;
        phase = Phase.COMMIT_CANDIDATE;
        if (x != bounds.getMaxX()) {
            x++;
        } else if (y != bounds.getMaxY()) {
            x = bounds.getMinX();
            y++;
        } else if (z != bounds.getMaxZ()) {
            x = bounds.getMinX();
            y = bounds.getMinY();
            z++;
        } else {
            finished = true;
        }
    }

    private void release() {
        if (pinnedReads != null) {
            pinnedReads.release(currentTarget);
            pinnedReads = null;
        }
    }

    private void prefetch(ChainSearchContext context) {
        int nextX = x;
        int nextY = y;
        int nextZ = z;
        for (int count = 0; count < RuleReadContext.LOOKAHEAD_TARGETS; count++) {
            context.getRuleReads().request(new ChainTarget(nextX, nextY, nextZ));
            if (nextX != bounds.getMaxX()) {
                nextX++;
            } else if (nextY != bounds.getMaxY()) {
                nextX = bounds.getMinX();
                nextY++;
            } else if (nextZ != bounds.getMaxZ()) {
                nextX = bounds.getMinX();
                nextY = bounds.getMinY();
                nextZ++;
            } else {
                return;
            }
        }
    }

    private static TraversalStepResult yieldOrTerminate(ParallelTickControl control) {
        return PlanningCandidateGate.yieldOrTerminate(control);
    }

    private enum Phase { COMMIT_CANDIDATE, CHECK_FILTER, CHECK_MATCHER, SUBMIT_TARGET }
}
