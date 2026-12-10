package club.heiqi.qz_miner.chain.planner;

import club.heiqi.qz_miner.parallel.ParallelTickControl;

/** 伐木复用 BFS 恢复流程，仅由立方邻接游标定义原木壳层范围。 */
public class LoggingFloodFillTraverser implements BudgetedChainTraverser {
    private final ChainSearchAlgorithm.BudgetState budgetState;

    public LoggingFloodFillTraverser(int shellLayers) {
        budgetState = new ChainSearchAlgorithm.BudgetState(new LoggingNeighbors(Math.max(1, shellLayers)));
    }

    @Override
    public void seed(ChainSearchContext context) {
        ChainTarget origin = context.getOrigin();
        context.getVisited().add(origin);
        budgetState.beginSeedNeighborGeneration(origin);
    }

    @Override
    public TraversalStepResult step(ChainSearchContext context, ParallelTickControl control,
            ChainTargetMatcher matcher, ChainTargetConsumer consumer) {
        return ChainSearchAlgorithm.step(context, control, budgetState, matcher, consumer);
    }

    /** X、Y、Z 依次递增；伐木沿用局部壳层连通，不套用普通 CHAIN 的 origin 半径门。 */
    private static final class LoggingNeighbors extends TraversalNeighbors {
        private final int layers;
        private int x;
        private int y;
        private int z;

        private LoggingNeighbors(int layers) {
            this.layers = layers;
        }

        @Override protected boolean hasNext() { return center != null && x <= layers; }
        @Override protected boolean isExcluded(ChainSearchContext context, ChainTarget next) {
            return context.getVisited().contains(next);
        }

        @Override
        protected void resetCursor() {
            x = -layers;
            y = -layers;
            z = -layers;
        }

        @Override
        protected ChainTarget currentNeighbor() {
            if (x == 0 && y == 0 && z == 0) {
                return null;
            }
            return new ChainTarget(center.getX() + x, center.getY() + y, center.getZ() + z);
        }

        @Override
        protected void prefetchFrom(ChainSearchContext context, ChainTarget source, int limit) {
            if (source == null) {
                return;
            }
            int nextX = source.equals(center) ? x : -layers;
            int nextY = source.equals(center) ? y : -layers;
            int nextZ = source.equals(center) ? z : -layers;
            boolean missing = false;
            for (int count = 0; count < limit && nextX <= layers; count++) {
                if (nextX != 0 || nextY != 0 || nextZ != 0) {
                    ChainTarget next = new ChainTarget(source.getX() + nextX, source.getY() + nextY,
                            source.getZ() + nextZ);
                    if (!isExcluded(context, next) && !context.getRuleReads().read(next).isPrepared()) {
                        context.getRuleReads().request(next);
                        missing = true;
                    }
                }
                nextZ++;
                if (nextZ > layers) {
                    nextZ = -layers;
                    nextY++;
                    if (nextY > layers) {
                        nextY = -layers;
                        nextX++;
                    }
                }
            }
            if (!missing || layers != 1) {
                return;
            }
            // 默认一层邻接只在真实 ready 缺口时补同方向的第二步，最多另加 26 点。
            // 不扫描整块空间，也不把这些预测坐标提交给过滤、visited 或 frontier。
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) {
                            continue;
                        }
                        ChainTarget next = new ChainTarget(source.getX() + dx * 2, source.getY() + dy * 2,
                                source.getZ() + dz * 2);
                        if (!isExcluded(context, next) && !context.getRuleReads().read(next).isPrepared()) {
                            context.getRuleReads().request(next);
                        }
                    }
                }
            }
        }

        @Override
        protected void advanceCursor() {
            z++;
            if (z <= layers) {
                return;
            }
            z = -layers;
            y++;
            if (y <= layers) {
                return;
            }
            y = -layers;
            x++;
        }
    }
}
