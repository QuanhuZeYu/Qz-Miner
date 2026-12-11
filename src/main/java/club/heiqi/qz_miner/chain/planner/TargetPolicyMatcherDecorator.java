package club.heiqi.qz_miner.chain.planner;

import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import club.heiqi.qz_miner.objectrule.RuleOperation;
import club.heiqi.qz_miner.objectrule.TargetPolicySnapshot;

/** 硬目标域不能被联动放宽；排除统一否决原相似匹配与联动匹配。 */
public final class TargetPolicyMatcherDecorator {

    private TargetPolicyMatcherDecorator() {}

    public static ChainBlockMatcher decorateMatcher(ChainSubMode subMode, ChainBlockMatcher base,
            TargetPolicySnapshot snapshot) {
        return decorateMatcher(subMode, base, new TargetPolicyBlockPredicate(snapshot), null);
    }

    static ChainBlockMatcher decorateMatcher(ChainSubMode subMode, ChainBlockMatcher base,
            TargetPolicyBlockPredicate policy, RuleReadContext reads) {
        if (base == null || policy == null || !policy.hasRules() || !usesPerTargetPolicy(subMode)) {
            return base;
        }
        return (player, target) -> {
            if (player == null || player.worldObj == null || target == null) {
                return false;
            }
            RuleReadContext source = reads == null ? RuleReadContext.live(player.worldObj) : reads;
            RuleReadContext.BlockRead read = source.read(target);
            if (!read.isAvailable() || policy.isExcluded(read) || !base.matchesDomain(player, target)) {
                return false;
            }
            return base.matchesSimilarity(player, target) || policy.matchesLinked(read);
        };
    }

    /** 候选门只扩展模式相似性；最终 matcher 的硬门决定 CHAIN 是否继续扩展。 */
    static ChainCandidateFilter decorateCandidateFilter(ChainSubMode subMode, ChainCandidateFilter base,
            TargetPolicyBlockPredicate policy, RuleReadContext reads) {
        if (base == null || policy == null || !policy.hasRules() || !usesPerTargetPolicy(subMode)) {
            return base;
        }
        return target -> {
            RuleReadContext.BlockRead read = reads.read(target);
            return read.isAvailable() && !policy.isExcluded(read)
                    && (base.canTraverse(target) || policy.matchesLinked(read));
        };
    }

    private static boolean usesPerTargetPolicy(ChainSubMode subMode) {
        if (subMode == null) {
            return false;
        }
        RuleOperation operation = subMode.getRuleOperation();
        // REPLACEMENT 必须保留完整连通链路，排除留给主线程整批预检，不能先裁掉节点。
        return operation == RuleOperation.MINING || operation == RuleOperation.INTERACTION;
    }
}
