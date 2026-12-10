package club.heiqi.qz_miner.chain.client;

import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_miner.chain.planner.BudgetedChainTraverser;
import club.heiqi.qz_miner.chain.planner.ChainBlockMatcher;
import club.heiqi.qz_miner.chain.planner.ChainPlanningRuntime;
import club.heiqi.qz_miner.chain.planner.ChainSearchContext;
import club.heiqi.qz_miner.chain.planner.ChainTarget;
import club.heiqi.qz_miner.chain.planner.ChainTraversalSupport;
import club.heiqi.qz_miner.chain.planner.TraversalStepResult;
import club.heiqi.qz_miner.parallel.ParallelTaskResult;
import club.heiqi.qz_miner.parallel.ParallelTickControl;

/** 可恢复的目标生产源；本地沿 planner，远端沿已经有界解码的列表游标，均逐次接纳。 */
abstract class PreviewSource implements AutoCloseable {
    abstract void prepare(BooleanSupplier hasBudget);

    long preparationRevision() {
        return 0L;
    }

    /** 本地源由注册任务所属 stage 的主线程准备，远端仍沿既有 tick 导入。 */
    boolean usesStagePreparation() {
        return false;
    }

    ParallelTaskResult run(ParallelTickControl control) {
        return ParallelTaskResult.COMPLETED;
    }

    @Override public abstract void close();

    static PreviewSource local(PreviewSession session, ChainPlanningRuntime runtime, BooleanSupplier isCurrent) {
        return new Local(session, runtime, isCurrent);
    }

    static PreviewSource remote(PreviewSession session, List<ChainTarget> targets, int requestedLimit) {
        return new Remote(session, targets, requestedLimit);
    }

    private static final class Local extends PreviewSource {
        private final PreviewSession session;
        private final ChainSearchContext context;
        private final BudgetedChainTraverser traverser;
        private final ChainBlockMatcher matcher;
        private final BooleanSupplier isCurrent;
        private volatile boolean closed;

        Local(PreviewSession session, ChainPlanningRuntime runtime, BooleanSupplier isCurrent) {
            this.session = session;
            context = runtime.getSearchContext();
            traverser = runtime.getTraverser();
            matcher = runtime.getMatcher();
            this.isCurrent = isCurrent;
            if (ChainPreviewController.shouldProjectOriginBeforeTraversal(session.subMode)
                    && runtime.getMainMatcher().matches(session.player, session.origin)) {
                session.publish(session.origin);
                context.incrementConfirmedCount();
            }
            traverser.seed(context);
            if (context.getConfirmedCount() >= context.getMaxTargets()) {
                finish();
            }
        }

        @Override
        void prepare(BooleanSupplier hasBudget) {
            if (!closed && session.isOpen() && isCurrent.getAsBoolean()) {
                try {
                    context.getRuleReads().prepare(hasBudget);
                } catch (RuntimeException | LinkageError failure) {
                    session.fail();
                    throw failure;
                }
            }
        }

        @Override
        long preparationRevision() {
            return context.getRuleReads().preparationRevision();
        }

        @Override
        boolean usesStagePreparation() {
            return true;
        }

        @Override
        ParallelTaskResult run(ParallelTickControl control) {
            if (closed || control.isCancelRequested() || !session.isOpen() || !isCurrent.getAsBoolean()) {
                return ParallelTaskResult.TERMINATED;
            }
            try {
                TraversalStepResult result = ChainTraversalSupport.step(traverser, context, control,
                        target -> !control.isCancelRequested() && isCurrent.getAsBoolean()
                                && !session.hasPublished(target) && matcher.matches(session.player, target),
                        target -> {
                            if (control.isCancelRequested() || !isCurrent.getAsBoolean()) {
                                throw new PreviewSession.SubmissionRejected();
                            }
                            session.publish(target);
                        });
                if (result == TraversalStepResult.TERMINATED) {
                    return ParallelTaskResult.TERMINATED;
                }
                if (control.isCancelRequested() || !isCurrent.getAsBoolean()) {
                    return ParallelTaskResult.TERMINATED;
                }
                session.state.incrementScannedCount(session.generation);
                if (result == TraversalStepResult.COMPLETED) {
                    finish();
                }
                return ChainTraversalSupport.toParallelTaskResult(result);
            } catch (PreviewSession.SubmissionRejected rejected) {
                session.fail();
                return ParallelTaskResult.TERMINATED;
            } catch (RuntimeException | LinkageError failure) {
                session.fail();
                throw failure;
            }
        }

        private void finish() {
            if (context.getConfirmedCount() >= context.getMaxTargets() || context.isTargetLimitExceeded()) {
                session.reportLimit(session.limitReason);
            }
            session.complete();
            close();
        }

        @Override
        public void close() {
            closed = true;
            context.getRuleReads().close();
        }
    }

    private static final class Remote extends PreviewSource {
        private static final int IMPORTS_PER_TICK = 128;
        private final PreviewSession session;
        private final boolean remoteLimited;
        private List<ChainTarget> targets;
        private int cursor;
        private boolean closed;

        Remote(PreviewSession session, List<ChainTarget> targets, int requestedLimit) {
            this.session = session;
            // 解码器已限定原始列表；源接管只读列表，不在主线程复制或遍历全部坐标。
            this.targets = targets == null ? Collections.<ChainTarget>emptyList() : targets;
            remoteLimited = this.targets.size() >= requestedLimit;
        }

        @Override
        void prepare(BooleanSupplier hasBudget) {
            if (closed || !session.isOpen()) {
                return;
            }
            try {
                int imported = 0;
                while (cursor < targets.size() && imported < IMPORTS_PER_TICK && hasBudget.getAsBoolean()) {
                    if (session.state.getUniqueTargetCount() >= session.limit) {
                        finish(true);
                        return;
                    }
                    ChainTarget target = targets.get(cursor);
                    if (target != null && !session.hasPublished(target)) {
                        session.publish(target);
                    }
                    // 列表游标只在接纳或明确去重后推进；拒绝保持本坐标并按失败终止。
                    cursor++;
                    imported++;
                }
                if (cursor >= targets.size()) {
                    finish(remoteLimited);
                }
            } catch (PreviewSession.SubmissionRejected rejected) {
                session.fail();
                close();
            }
        }

        private void finish(boolean limited) {
            if (limited) {
                session.reportLimit(ChainPreviewState.TruncationReason.REMOTE_LIMIT);
            }
            session.complete();
            close();
        }

        @Override
        public void close() {
            closed = true;
            targets = Collections.emptyList();
        }
    }
}
