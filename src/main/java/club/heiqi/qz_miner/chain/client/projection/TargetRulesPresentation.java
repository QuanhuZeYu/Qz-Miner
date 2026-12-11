package club.heiqi.qz_miner.chain.client.projection;

import club.heiqi.qz_miner.chain.state.TargetRulesStatus;
import club.heiqi.qz_miner.objectrule.TargetPolicy;

/** 规则更新状态与展示轮实际采用版本的有界标量快照，不持有规则正文或世界引用。 */
final class TargetRulesPresentation {
    static final TargetRulesPresentation UNAVAILABLE =
            new TargetRulesPresentation(TargetRulesStatus.UNAVAILABLE, null, false);

    private final TargetRulesStatus status;
    private final boolean confirmed;
    private final boolean bindingPending;
    private final long serverRevision;
    private final long playerRevision;

    TargetRulesPresentation(TargetRulesStatus status, TargetPolicy policy, boolean bindingPending) {
        this.status = status == null ? TargetRulesStatus.UNAVAILABLE : status;
        this.confirmed = policy != null;
        this.bindingPending = bindingPending;
        this.serverRevision = policy == null ? -1L : policy.serverRevision();
        this.playerRevision = policy == null ? -1L : policy.playerRevision();
    }

    TargetRulesStatus status() {
        return status;
    }

    boolean isConfirmed() {
        return confirmed;
    }

    boolean isBindingPending() {
        return bindingPending;
    }

    long serverRevision() {
        return serverRevision;
    }

    long playerRevision() {
        return playerRevision;
    }

    boolean matches(TargetRulesStatus nextStatus, TargetPolicy policy, boolean nextBindingPending) {
        TargetRulesStatus normalized = nextStatus == null ? TargetRulesStatus.UNAVAILABLE : nextStatus;
        return status == normalized && confirmed == (policy != null) && bindingPending == nextBindingPending
                && serverRevision == (policy == null ? -1L : policy.serverRevision())
                && playerRevision == (policy == null ? -1L : policy.playerRevision());
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof TargetRulesPresentation)) {
            return false;
        }
        TargetRulesPresentation that = (TargetRulesPresentation) other;
        return status == that.status && confirmed == that.confirmed && bindingPending == that.bindingPending
                && serverRevision == that.serverRevision && playerRevision == that.playerRevision;
    }

    @Override
    public int hashCode() {
        int result = status.hashCode();
        result = 31 * result + (confirmed ? 1 : 0);
        result = 31 * result + (bindingPending ? 1 : 0);
        result = 31 * result + (int) (serverRevision ^ (serverRevision >>> 32));
        result = 31 * result + (int) (playerRevision ^ (playerRevision >>> 32));
        return result;
    }
}
