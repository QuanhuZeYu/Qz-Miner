package club.heiqi.qz_miner.chain.planner;

import club.heiqi.qz_miner.parallel.ParallelTickControl;

/** 空间遍历统一驱动：声明游标提前补货，目标仍按小批装填与终裁交替。 */
abstract class SpatialScanTraverser implements BudgetedChainTraverser {
    private final TraversalTarget target = new TraversalTarget(false);

    protected final void resetTarget() {
        target.reset();
    }

    @Override
    public final TraversalStepResult step(ChainSearchContext context, ParallelTickControl control,
            ChainTargetMatcher matcher, ChainTargetConsumer consumer) {
        if (context == null || control == null || matcher == null || consumer == null) {
            return TraversalStepResult.COMPLETED;
        }
        while (true) {
            TraversalStepResult stopped = TraversalBudget.observeWithTargetLimit(context, control);
            if (stopped != TraversalStepResult.CONTINUE) {
                if (stopped == TraversalStepResult.COMPLETED) {
                    target.reset();
                }
                return stopped;
            }
            TraversalStepResult result = advance(context, control, matcher, consumer);
            if (result != TraversalStepResult.CONTINUE) {
                return result;
            }
        }
    }

    private TraversalStepResult advance(ChainSearchContext context, ParallelTickControl control,
            ChainTargetMatcher matcher, ChainTargetConsumer consumer) {
        if (target.isEmpty() && context.getCurrentFrontier().isEmpty()) {
            TraversalStepResult result = enqueueNextBatch(context, control);
            if (result != TraversalStepResult.CONTINUE) {
                boolean canDrain = (result == TraversalStepResult.YIELDED || result == TraversalStepResult.WAITING)
                        && !control.shouldYield()
                        && !control.isCancelRequested() && !context.getCurrentFrontier().isEmpty();
                if (!canDrain) {
                    return result;
                }
            }
            if (context.getCurrentFrontier().isEmpty()) {
                return hasMoreWork(context) ? TraversalStepResult.CONTINUE : TraversalStepResult.COMPLETED;
            }
        }
        TraversalStepResult result = target.advance(context, control, matcher, consumer);
        if (target.isAccepted()) {
            target.clear();
        }
        return result;
    }

    protected abstract TraversalStepResult enqueueNextBatch(ChainSearchContext context, ParallelTickControl control);
    protected abstract boolean hasMoreWork(ChainSearchContext context);
}
