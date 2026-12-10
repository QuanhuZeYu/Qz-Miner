package club.heiqi.qz_miner.chain.planner;

import java.util.ArrayDeque;

import club.heiqi.qz_miner.parallel.ParallelTickControl;

/** 有界立方壳层游标，按 X/Y/Z 字典顺序推进；接纳事务未完成时不推进坐标。 */
final class ShellScan {
    private final TraversalCandidate candidate = new TraversalCandidate();
    private final ArrayDeque<ChainTarget> prefetched = new ArrayDeque<ChainTarget>();
    private ShellScan lookahead;
    private int depth;
    private long shellMinX;
    private long shellMaxX;
    private long shellMinY;
    private long shellMaxY;
    private long shellMinZ;
    private long shellMaxZ;
    private int startY;
    private int startZ;
    private int endX;
    private int endY;
    private int endZ;
    private int x;
    private int y;
    private int z;
    private boolean fullRow;
    private boolean hasCoordinate;
    private boolean active;

    ShellScan() {}

    private ShellScan(ShellScan source) {
        depth = source.depth;
        shellMinX = source.shellMinX;
        shellMaxX = source.shellMaxX;
        shellMinY = source.shellMinY;
        shellMaxY = source.shellMaxY;
        shellMinZ = source.shellMinZ;
        shellMaxZ = source.shellMaxZ;
        startY = source.startY;
        startZ = source.startZ;
        endX = source.endX;
        endY = source.endY;
        endZ = source.endZ;
        x = source.x;
        y = source.y;
        z = source.z;
        fullRow = source.fullRow;
        hasCoordinate = source.hasCoordinate;
        active = source.active;
    }

    boolean isActive() {
        return active;
    }

    void reset() {
        active = false;
        hasCoordinate = false;
        candidate.clear();
        prefetched.clear();
        lookahead = null;
    }

    void begin(ChainTarget origin, int nextDepth, int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
        depth = nextDepth;
        shellMinX = (long) origin.getX() - depth;
        shellMaxX = (long) origin.getX() + depth;
        shellMinY = (long) origin.getY() - depth;
        shellMaxY = (long) origin.getY() + depth;
        shellMinZ = (long) origin.getZ() - depth;
        shellMaxZ = (long) origin.getZ() + depth;
        long firstX = Math.max(minX, shellMinX);
        long lastX = Math.min(maxX, shellMaxX);
        long firstY = Math.max(minY, shellMinY);
        long lastY = Math.min(maxY, shellMaxY);
        long firstZ = Math.max(minZ, shellMinZ);
        long lastZ = Math.min(maxZ, shellMaxZ);
        candidate.clear();
        prefetched.clear();
        lookahead = null;
        active = true;
        hasCoordinate = firstX <= lastX && firstY <= lastY && firstZ <= lastZ;
        if (!hasCoordinate) {
            return;
        }
        x = (int) firstX;
        startY = (int) firstY;
        startZ = (int) firstZ;
        endX = (int) lastX;
        endY = (int) lastY;
        endZ = (int) lastZ;
        y = startY;
        selectRow();
        lookahead = new ShellScan(this);
    }

    TraversalStepResult step(ChainSearchContext context, ParallelTickControl control) {
        int committed = 0;
        while (hasCoordinate && committed < RuleReadContext.LOOKAHEAD_TARGETS) {
            prefetch(context, control);
            TraversalStepResult stopped = TraversalBudget.observe(control);
            if (stopped != TraversalStepResult.CONTINUE) {
                return stopped;
            }
            TraversalStepResult result = candidate.isPending()
                    ? commitPending(context, control) : discover(context, control);
            if (result != TraversalStepResult.CONTINUE) {
                return result;
            }
            if (!candidate.isPending()) {
                committed++;
            }
        }
        if (hasCoordinate) {
            prefetch(context, control);
        }
        if (!hasCoordinate) {
            // 声明游标可以先行，整壳业务游标提交完毕才推进 scanDepth。
            context.setScanDepth(depth);
            reset();
        }
        return TraversalStepResult.CONTINUE;
    }

    private void prefetch(ChainSearchContext context, ParallelTickControl control) {
        while (!prefetched.isEmpty() && isBefore(prefetched.peek(), x, y, z)) {
            prefetched.poll();
        }
        if (lookahead != null && ((lookahead.hasCoordinate
                && isBefore(lookahead.x, lookahead.y, lookahead.z, x, y, z))
                || (!lookahead.hasCoordinate && prefetched.isEmpty()))) {
            // 主游标可因精确空区段一次跳过多行；丢弃已跨过的声明位置后从新安全点继续。
            lookahead = new ShellScan(this);
        }
        if (lookahead == null || prefetched.size() > RuleReadContext.LOOKAHEAD_TARGETS / 2) {
            return;
        }
        RuleReadContext reads = context.getRuleReads();
        for (int count = 0; count < RuleReadContext.LOOKAHEAD_TARGETS
                && prefetched.size() < RuleReadContext.LOOKAHEAD_TARGETS && lookahead.hasCoordinate; count++) {
            if (control.shouldYield() || control.isCancelRequested()) {
                return;
            }
            if (reads.isSectionEmpty(lookahead.x, lookahead.y, lookahead.z)) {
                lookahead.advancePastEmptySection();
                continue;
            }
            ChainTarget next = new ChainTarget(lookahead.x, lookahead.y, lookahead.z);
            if (!context.getVisited().contains(next)) {
                reads.request(next);
            }
            prefetched.add(next);
            lookahead.advance();
        }
    }

    private static boolean isBefore(ChainTarget target, int x, int y, int z) {
        return isBefore(target.getX(), target.getY(), target.getZ(), x, y, z);
    }

    private static boolean isBefore(int firstX, int firstY, int firstZ, int x, int y, int z) {
        if (firstX != x) {
            return firstX < x;
        }
        if (firstY != y) {
            return firstY < y;
        }
        return firstZ < z;
    }

    private TraversalStepResult commitPending(ChainSearchContext context, ParallelTickControl control) {
        TraversalStepResult result = candidate.filter(context, control, context.getCurrentFrontier());
        if (result == TraversalStepResult.CONTINUE) {
            advance();
        }
        return result;
    }

    private TraversalStepResult discover(ChainSearchContext context, ParallelTickControl control) {
        if (control.shouldYield()) {
            return PlanningCandidateGate.yieldOrTerminate(control);
        }
        boolean emptySection = context.getRuleReads().isSectionEmpty(x, y, z);
        if (control.isCancelRequested()) {
            return TraversalStepResult.TERMINATED;
        }
        if (emptySection) {
            advancePastEmptySection();
            context.recordDurableProgress();
            return TraversalStepResult.CONTINUE;
        }
        ChainTarget next = new ChainTarget(x, y, z);
        if (context.getVisited().contains(next)) {
            advance();
            context.recordDurableProgress();
            return TraversalStepResult.CONTINUE;
        }
        TraversalStepResult result = candidate.read(context, control, next);
        if (result == TraversalStepResult.CONTINUE && !candidate.isPending()) {
            advance();
        }
        return result;
    }

    private void selectRow() {
        while (hasCoordinate) {
            // 只用原始壳面决定整行或端点，裁剪边界不会变成新的壳面。
            fullRow = x == shellMinX || x == shellMaxX || y == shellMinY || y == shellMaxY;
            if (fullRow || startZ == shellMinZ) {
                z = startZ;
                return;
            }
            if (endZ == shellMaxZ) {
                z = endZ;
                return;
            }
            if (shellMaxY > y && shellMaxY <= endY) {
                y = (int) shellMaxY;
            } else if (startY == shellMinY) {
                y = endY;
                advanceRow();
            } else if (shellMaxX > x && shellMaxX <= endX) {
                x = (int) shellMaxX;
                y = startY;
            } else {
                hasCoordinate = false;
            }
        }
    }

    private void advance() {
        if (fullRow && z < endZ) {
            z++;
            return;
        }
        if (!fullRow && z == shellMinZ && endZ == shellMaxZ && z < endZ) {
            z = endZ;
            return;
        }
        advanceRow();
        selectRow();
    }

    private void advanceRow() {
        if (y < endY) {
            y++;
        } else if (x < endX) {
            x++;
            y = startY;
        } else {
            hasCoordinate = false;
        }
    }

    private void advancePastEmptySection() {
        // 字典序只允许跳过连续部分；后续整行仍落在该区段时才合并 Y/X 推进。
        if (startZ >> 4 == z >> 4 && endZ >> 4 == z >> 4) {
            if (startY >> 4 == y >> 4 && endY >> 4 == y >> 4) {
                x = Math.min(endX, x | 15);
            }
            y = Math.min(endY, y | 15);
            advanceRow();
            selectRow();
            return;
        }
        if (fullRow) {
            z = Math.min(endZ, z | 15);
        } else if (endZ == shellMaxZ && endZ >> 4 == z >> 4) {
            z = endZ;
        }
        advance();
    }
}
