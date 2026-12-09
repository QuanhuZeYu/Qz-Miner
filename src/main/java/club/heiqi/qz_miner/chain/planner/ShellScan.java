package club.heiqi.qz_miner.chain.planner;

import club.heiqi.qz_miner.parallel.ParallelTickControl;

/** 有界立方壳层游标，按 X/Y/Z 字典顺序推进；接纳事务未完成时不推进坐标。 */
final class ShellScan {
    private final TraversalCandidate candidate = new TraversalCandidate();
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

    boolean isActive() {
        return active;
    }

    void reset() {
        active = false;
        hasCoordinate = false;
        candidate.clear();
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
    }

    TraversalStepResult step(ChainSearchContext context, ParallelTickControl control) {
        while (hasCoordinate) {
            TraversalStepResult result = candidate.isPending()
                    ? commitPending(context, control) : discover(context, control);
            if (result != TraversalStepResult.CONTINUE) {
                return result;
            }
        }
        context.setScanDepth(depth);
        reset();
        return TraversalStepResult.CONTINUE;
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
