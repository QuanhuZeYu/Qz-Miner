package club.heiqi.qz_miner.chain.client;

import club.heiqi.qz_miner.chain.mode.ChainMode;
import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import club.heiqi.qz_miner.chain.planner.ChainTarget;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;

/** 一代预览的业务身份与源生命周期；目标接纳事实唯一归 State，旧源只收口自己的资源。 */
final class PreviewSession {
    final ChainPreviewState state;
    final int generation;
    final World world;
    final EntityPlayer player;
    final ChainTarget origin;
    final int concreteFace;
    final ChainMode mode;
    final ChainSubMode subMode;
    final int limit;
    final ChainPreviewState.TruncationReason limitReason;
    private volatile boolean cancelled;
    private volatile boolean failed;
    private volatile PreviewSource source;

    PreviewSession(ChainPreviewState state, int generation, World world, EntityPlayer player, ChainTarget origin,
            int concreteFace, ChainMode mode, ChainSubMode subMode, int limit,
            ChainPreviewState.TruncationReason limitReason) {
        this.state = state;
        this.generation = generation;
        this.world = world;
        this.player = player;
        this.origin = origin;
        this.concreteFace = concreteFace;
        this.mode = mode;
        this.subMode = subMode;
        this.limit = limit;
        this.limitReason = limitReason;
    }

    boolean matches(World currentWorld, EntityPlayer currentPlayer) {
        return !cancelled && world == currentWorld && player == currentPlayer
                && state.isActive() && state.getGeneration() == generation;
    }

    boolean matchesTarget(ChainTarget target, int face, ChainMode mode, ChainSubMode subMode) {
        return origin.equals(target) && concreteFace == face && this.mode == mode && this.subMode == subMode;
    }

    boolean isOpen() {
        return !cancelled && state.isActive() && state.getGeneration() == generation && !state.isCompleted();
    }

    boolean hasPublished(ChainTarget target) {
        return state.getGeneration() == generation && state.containsPreviewTarget(target);
    }

    /** consumer 只有正常接纳才能返回；拒绝不能被 planner 继续计为 confirmed。 */
    void publish(ChainTarget target) {
        if (!isOpen() || target == null || !state.addPreviewTarget(generation, target)) {
            throw new SubmissionRejected();
        }
    }

    void complete() {
        if (!isOpen() || !state.setCompleted(generation, true)) {
            throw new SubmissionRejected();
        }
    }

    void reportLimit(ChainPreviewState.TruncationReason reason) {
        state.reportTruncation(generation, reason, 0, state.getUniqueTargetCount());
    }

    boolean attach(PreviewSource next) {
        if (!isOpen() || source != null) {
            next.close();
            return false;
        }
        source = next;
        return true;
    }

    PreviewSource getSource() {
        return source;
    }

    void cancel() {
        cancelled = true;
    }

    void fail() {
        failed = true;
        cancelled = true;
        state.cancelPreview(generation, ChainPreviewState.CancelReason.NONE);
    }

    boolean hasFailed() {
        return failed;
    }

    /** worker 源由任务终止钩子在安全边界释放；主线程源可直接释放。 */
    void release() {
        PreviewSource owned = source;
        if (owned != null) {
            owned.close();
        }
    }

    static final class SubmissionRejected extends RuntimeException {
        private static final long serialVersionUID = 1L;

        SubmissionRejected() {
            super("preview target submission rejected");
        }
    }
}
