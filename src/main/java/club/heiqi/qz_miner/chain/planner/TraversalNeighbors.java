package club.heiqi.qz_miner.chain.planner;

import club.heiqi.qz_miner.parallel.ParallelTickControl;

/** 邻接游标只定义拓扑；读取、filter、visited 与下一层入队在此统一提交。 */
abstract class TraversalNeighbors {
    private final TraversalCandidate candidate = new TraversalCandidate();
    private RuleReadContext centerReads;
    private int prefetchedNeighbors;
    protected ChainTarget center;

    final void begin(ChainTarget source) {
        clear();
        center = source;
        resetCursor();
    }

    final void clear() {
        if (centerReads != null) {
            centerReads.release(center);
            centerReads = null;
        }
        center = null;
        candidate.clear();
        prefetchedNeighbors = 0;
        resetCursor();
    }

    final TraversalStepResult step(ChainSearchContext context, ParallelTickControl control) {
        TraversalStepResult prepared = prepare(context, control);
        if (prepared != TraversalStepResult.CONTINUE) {
            return prepared;
        }
        while (hasNext()) {
            TraversalStepResult stopped = TraversalBudget.observe(control);
            if (stopped != TraversalStepResult.CONTINUE) {
                return stopped;
            }
            if (prefetchedNeighbors <= RuleReadContext.LOOKAHEAD_TARGETS / 2) {
                prefetchedNeighbors += prefetchNext(context, control,
                        RuleReadContext.LOOKAHEAD_TARGETS - prefetchedNeighbors);
            }
            stopped = TraversalBudget.observe(control);
            if (stopped != TraversalStepResult.CONTINUE) {
                return stopped;
            }
            TraversalStepResult result = candidate.isPending()
                    ? commitPending(context, control) : discover(context, control);
            if (result != TraversalStepResult.CONTINUE) {
                return result;
            }
        }
        clear();
        return TraversalStepResult.CONTINUE;
    }

    private TraversalStepResult commitPending(ChainSearchContext context, ParallelTickControl control) {
        TraversalStepResult result = candidate.filter(context, control, context.getNextFrontier());
        if (result == TraversalStepResult.CONTINUE) {
            consumeNeighbor();
        }
        return result;
    }

    private TraversalStepResult discover(ChainSearchContext context, ParallelTickControl control) {
        ChainTarget next = currentNeighbor();
        if (next == null || isExcluded(context, next)) {
            if (control.shouldYield()) {
                return PlanningCandidateGate.yieldOrTerminate(control);
            }
            consumeNeighbor();
            context.recordDurableProgress();
            return TraversalStepResult.CONTINUE;
        }
        TraversalStepResult result = candidate.read(context, control, next);
        if (result == TraversalStepResult.CONTINUE && !candidate.isPending()) {
            consumeNeighbor();
        }
        return result;
    }

    protected TraversalStepResult prepare(ChainSearchContext context, ParallelTickControl control) {
        return TraversalStepResult.CONTINUE;
    }

    private void consumeNeighbor() {
        advanceCursor();
        if (prefetchedNeighbors > 0) {
            prefetchedNeighbors--;
        }
    }

    /** 声明游标独立于业务游标；返回本次前移的邻接槽数，而非已捕获事实数。 */
    protected abstract int prefetchNext(ChainSearchContext context, ParallelTickControl control, int limit);

    protected final boolean pinCenter(ChainSearchContext context) {
        RuleReadContext owner = context.getRuleReads();
        if (centerReads == null && center != null) {
            if (!owner.pin(center)) {
                return false;
            }
            centerReads = owner;
        }
        return owner.isReady(center);
    }

    protected boolean isExcluded(ChainSearchContext context, ChainTarget next) {
        return context.getVisited().contains(next) || distance(next, context.getOrigin()) > context.getMaxRadius();
    }

    protected abstract void resetCursor();
    protected abstract boolean hasNext();
    protected abstract ChainTarget currentNeighbor();
    protected abstract void advanceCursor();

    static int distance(ChainTarget a, ChainTarget b) {
        int dx = Math.abs(a.getX() - b.getX());
        int dy = Math.abs(a.getY() - b.getY());
        int dz = Math.abs(a.getZ() - b.getZ());
        return Math.max(dx, Math.max(dy, dz));
    }
}
