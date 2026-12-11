package club.heiqi.qz_miner.objectrule;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import club.heiqi.qz_miner.chain.mode.ChainSubMode;

/** 规则层只读解释；结论来自原策略，证据保留来源顺序和原始成员路径。 */
public final class TargetPolicyExplanation {
    public enum Outcome {
        EXCLUDED,
        LINKED,
        BASE_UNCHANGED
    }

    public enum Source {
        SERVER("server.objectRules"),
        PLAYER("player.objectRules");

        private final String path;

        Source(String path) {
            this.path = path;
        }

        public String path() {
            return path;
        }
    }

    private final TargetPolicySnapshot snapshot;
    private final BlockSelector candidate;
    private final Outcome outcome;
    private final List<RuleMatch> rules;

    private TargetPolicyExplanation(TargetPolicySnapshot snapshot, BlockSelector candidate) {
        this.snapshot = snapshot;
        this.candidate = candidate;
        int meta = metadata(candidate);
        if (snapshot.isExcluded(candidate.registry(), meta)) {
            outcome = Outcome.EXCLUDED;
        } else if (snapshot.matchesLinked(candidate.registry(), meta)) {
            outcome = Outcome.LINKED;
        } else {
            outcome = Outcome.BASE_UNCHANGED;
        }
        List<RuleMatch> matches = new ArrayList<RuleMatch>();
        collect(Source.SERVER, snapshot.policy().serverRules(), matches);
        collect(Source.PLAYER, snapshot.policy().playerRules(), matches);
        rules = Collections.unmodifiableList(matches);
    }

    /** 输入是两个具体对象，不把通配或集合误当成实际种子；不读取注册表或世界。 */
    public static TargetPolicyExplanation of(TargetPolicy policy, ChainSubMode mode,
            BlockSelector seed, BlockSelector candidate) {
        if (policy == null || mode == null) {
            throw new IllegalArgumentException("解释需要完整策略和具体模式");
        }
        int seedMeta = metadata(seed);
        metadata(candidate);
        return new TargetPolicyExplanation(policy.forSeed(mode, seed.registry(), seedMeta), candidate);
    }

    public TargetPolicySnapshot snapshot() {
        return snapshot;
    }

    public BlockSelector candidate() {
        return candidate;
    }

    public Outcome outcome() {
        return outcome;
    }

    public boolean seedExcluded() {
        return snapshot.isExcluded(snapshot.seedRegistry(), snapshot.seedMetadata());
    }

    /** 只保留至少命中一个输入的规则；作用域不符仍是可解释的证据，不参与结论。 */
    public List<RuleMatch> rules() {
        return rules;
    }

    private void collect(Source source, ObjectRuleSet set, List<RuleMatch> result) {
        for (int i = 0; i < set.rules().size(); i++) {
            ObjectRule rule = set.rules().get(i);
            boolean seedMatch = rule.matches(snapshot.seedRegistry(), snapshot.seedMetadata());
            boolean targetMatch = rule.matches(candidate.registry(), metadata(candidate));
            if (seedMatch || targetMatch) {
                result.add(new RuleMatch(source, i, rule, seedMatch, targetMatch));
            }
        }
    }

    private static int metadata(BlockSelector object) {
        if (object == null || object.specificity() != BlockSelector.Specificity.SINGLE) {
            throw new IllegalArgumentException("试算输入必须是单一 registry@metadata 对象");
        }
        return object.metadata().get(0).intValue();
    }

    public final class RuleMatch {
        private final Source source;
        private final String path;
        private final ObjectRule rule;
        private final boolean scopeMatched;
        private final boolean seedMatched;
        private final boolean targetMatched;
        private final boolean linkActivated;
        private final List<MemberMatch> members;

        private RuleMatch(Source source, int index, ObjectRule rule, boolean seedMatch, boolean targetMatch) {
            this.source = source;
            path = source.path() + "[" + index + "]";
            this.rule = rule;
            scopeMatched = rule.scope().matches(snapshot.subMode());
            seedMatched = seedMatch;
            targetMatched = targetMatch;
            // 与原策略共用已解析的 scope/matches；此标记只解释激活原因，不求值目标许可。
            linkActivated = rule.effect() == ObjectRule.Effect.LINK && scopeMatched
                    && seedMatched && !seedExcluded();
            List<MemberMatch> matches = new ArrayList<MemberMatch>();
            for (int i = 0; i < rule.members().size(); i++) {
                BlockSelector member = rule.members().get(i);
                boolean seed = member.matches(snapshot.seedRegistry(), snapshot.seedMetadata());
                boolean target = member.matches(candidate.registry(), metadata(candidate));
                if (seed || target) {
                    matches.add(new MemberMatch(path, i, member, seed, target));
                }
            }
            members = Collections.unmodifiableList(matches);
        }

        public Source source() {
            return source;
        }

        public String path() {
            return path;
        }

        public ObjectRule rule() {
            return rule;
        }

        public boolean scopeMatched() {
            return scopeMatched;
        }

        public boolean seedMatched() {
            return seedMatched;
        }

        public boolean targetMatched() {
            return targetMatched;
        }

        public boolean linkActivated() {
            return linkActivated;
        }

        public List<MemberMatch> members() {
            return members;
        }
    }

    public static final class MemberMatch {
        private final String path;
        private final int index;
        private final BlockSelector selector;
        private final boolean seedMatched;
        private final boolean targetMatched;

        private MemberMatch(String rulePath, int index, BlockSelector selector,
                boolean seedMatched, boolean targetMatched) {
            path = rulePath + ".members[" + index + "]";
            this.index = index;
            this.selector = selector;
            this.seedMatched = seedMatched;
            this.targetMatched = targetMatched;
        }

        public String path() {
            return path;
        }

        public int index() {
            return index;
        }

        public BlockSelector selector() {
            return selector;
        }

        public boolean seedMatched() {
            return seedMatched;
        }

        public boolean targetMatched() {
            return targetMatched;
        }
    }
}
