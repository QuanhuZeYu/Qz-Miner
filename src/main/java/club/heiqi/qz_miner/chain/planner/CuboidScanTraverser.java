package club.heiqi.qz_miner.chain.planner;

import club.heiqi.qz_miner.chain.selection.CuboidBounds;
import club.heiqi.qz_miner.parallel.ParallelTickControl;

/** 以单坐标游标预算化扫描冻结 inclusive 选区，不预展开体积。 */
public final class CuboidScanTraverser implements BudgetedChainTraverser {

    private final CuboidBounds bounds;
    private int x;
    private int y;
    private int z;
    private int prefetchX;
    private int prefetchY;
    private int prefetchZ;
    private int prefetchedCoordinates;
    private boolean prefetchFinished;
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
        prefetchX = x;
        prefetchY = y;
        prefetchZ = z;
        prefetchedCoordinates = 0;
        prefetchFinished = false;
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

            prefetch(context, control);
            TraversalStepResult stopped = TraversalBudget.observe(control);
            if (stopped != TraversalStepResult.CONTINUE) {
                return stopped;
            }
            if (currentTarget == null) {
                currentTarget = new ChainTarget(x, y, z);
            }
            if (pinnedReads == null) {
                RuleReadContext reads = context.getRuleReads();
                if (!reads.pin(currentTarget)) {
                    return PlanningCandidateGate.waitOrTerminate(control);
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
            if (!consumer.tryAccept(currentTarget)) {
                return PlanningCandidateGate.waitOrTerminate(control);
            }
            context.incrementConfirmedCount();
            advance();
        }
        return TraversalStepResult.COMPLETED;
    }

    private void advance() {
        release();
        currentTarget = null;
        phase = Phase.COMMIT_CANDIDATE;
        if (prefetchedCoordinates > 0) {
            prefetchedCoordinates--;
        }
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

    private void prefetch(ChainSearchContext context, ParallelTickControl control) {
        if (prefetchedCoordinates > RuleReadContext.LOOKAHEAD_TARGETS / 2) {
            return;
        }
        while (!prefetchFinished && prefetchedCoordinates < RuleReadContext.LOOKAHEAD_TARGETS) {
            if (control.shouldYield() || control.isCancelRequested()) {
                return;
            }
            context.getRuleReads().request(new ChainTarget(prefetchX, prefetchY, prefetchZ));
            prefetchedCoordinates++;
            if (prefetchX != bounds.getMaxX()) {
                prefetchX++;
            } else if (prefetchY != bounds.getMaxY()) {
                prefetchX = bounds.getMinX();
                prefetchY++;
            } else if (prefetchZ != bounds.getMaxZ()) {
                prefetchX = bounds.getMinX();
                prefetchY = bounds.getMinY();
                prefetchZ++;
            } else {
                prefetchFinished = true;
            }
        }
    }

    private static TraversalStepResult yieldOrTerminate(ParallelTickControl control) {
        return PlanningCandidateGate.yieldOrTerminate(control);
    }

    private enum Phase { COMMIT_CANDIDATE, CHECK_FILTER, CHECK_MATCHER, SUBMIT_TARGET }
}
