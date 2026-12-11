package club.heiqi.qz_miner.objectrule;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import club.heiqi.qz_miner.chain.mode.ChainSubMode;

/** 已接受的来源组合；只在来源变化时编译各模式有界索引。 */
public final class TargetPolicy {
    public static final TargetPolicy EMPTY = new TargetPolicy(0L, 0L, ObjectRuleSet.EMPTY, ObjectRuleSet.EMPTY);

    private final long serverRevision;
    private final long playerRevision;
    private final ObjectRuleSet serverRules;
    private final ObjectRuleSet playerRules;
    private final Map<ChainSubMode, ModeIndex> modes;

    private TargetPolicy(long serverRevision, long playerRevision, ObjectRuleSet serverRules,
            ObjectRuleSet playerRules) {
        this.serverRevision = serverRevision;
        this.playerRevision = playerRevision;
        this.serverRules = serverRules;
        this.playerRules = playerRules;
        Map<ChainSubMode, ModeIndex> indexes = new EnumMap<ChainSubMode, ModeIndex>(ChainSubMode.class);
        for (ChainSubMode mode : ChainSubMode.values()) {
            if (mode.getRuleOperation() != RuleOperation.NONE) {
                indexes.put(mode, new ModeIndex(mode, serverRules, playerRules));
            }
        }
        modes = Collections.unmodifiableMap(indexes);
    }

    public static TargetPolicy of(long serverRevision, long playerRevision, ObjectRuleSet serverRules,
            ObjectRuleSet playerRules) {
        if (serverRevision < 0L || playerRevision < 0L || serverRules == null || playerRules == null) {
            throw new IllegalArgumentException("策略 revision 必须非负，来源规则不能为空");
        }
        for (ObjectRule rule : serverRules.rules()) {
            if (rule.effect() != ObjectRule.Effect.EXCLUDE) {
                throw new IllegalArgumentException("服务器规则仅接受 exclude");
            }
        }
        if (serverRevision == 0L && playerRevision == 0L
                && serverRules.rules().isEmpty() && playerRules.rules().isEmpty()) {
            return EMPTY;
        }
        return new TargetPolicy(serverRevision, playerRevision, serverRules, playerRules);
    }

    public long serverRevision() {
        return serverRevision;
    }

    public long playerRevision() {
        return playerRevision;
    }

    public ObjectRuleSet serverRules() {
        return serverRules;
    }

    public ObjectRuleSet playerRules() {
        return playerRules;
    }

    /** 只使用原始种子命中的联动规则；合并成员后不再递归解析。 */
    public TargetPolicySnapshot forSeed(ChainSubMode mode, String registry, int meta) {
        ModeIndex index = mode == null ? null : modes.get(mode);
        if (index == null) {
            return new TargetPolicySnapshot(this, mode, registry, meta,
                    Collections.<String, MetadataDomain>emptyMap(),
                    Collections.<String, MetadataDomain>emptyMap());
        }
        Map<String, MetadataDomain> linked = new LinkedHashMap<String, MetadataDomain>();
        List<ObjectRule> candidates = registry == null ? null : index.links.get(registry);
        if (meta >= 0 && candidates != null && !matches(index.excluded, registry, meta)) {
            for (ObjectRule rule : candidates) {
                if (rule.matches(registry, meta)) {
                    merge(linked, rule.domains());
                }
            }
        }
        return new TargetPolicySnapshot(this, mode, registry, meta,
                Collections.unmodifiableMap(linked), index.excluded);
    }

    static boolean matches(Map<String, MetadataDomain> domains, String registry, int meta) {
        MetadataDomain domain = registry == null ? null : domains.get(registry);
        return domain != null && domain.matches(meta);
    }

    private static void merge(Map<String, MetadataDomain> target, Map<String, MetadataDomain> source) {
        for (Map.Entry<String, MetadataDomain> entry : source.entrySet()) {
            MetadataDomain previous = target.get(entry.getKey());
            target.put(entry.getKey(), previous == null ? entry.getValue() : previous.union(entry.getValue()));
        }
    }

    private static final class ModeIndex {
        private final Map<String, MetadataDomain> excluded;
        private final Map<String, List<ObjectRule>> links;

        ModeIndex(ChainSubMode mode, ObjectRuleSet server, ObjectRuleSet player) {
            Map<String, MetadataDomain> exclusions = new LinkedHashMap<String, MetadataDomain>();
            Map<String, List<ObjectRule>> candidates = new LinkedHashMap<String, List<ObjectRule>>();
            for (ObjectRule rule : server.rules()) {
                if (rule.scope().matches(mode)) {
                    merge(exclusions, rule.domains());
                }
            }
            for (ObjectRule rule : player.rules()) {
                if (!rule.scope().matches(mode)) {
                    continue;
                }
                if (rule.effect() == ObjectRule.Effect.EXCLUDE) {
                    merge(exclusions, rule.domains());
                    continue;
                }
                for (String registry : rule.domains().keySet()) {
                    List<ObjectRule> rules = candidates.get(registry);
                    if (rules == null) {
                        rules = new ArrayList<ObjectRule>();
                        candidates.put(registry, rules);
                    }
                    rules.add(rule);
                }
            }
            Map<String, List<ObjectRule>> frozen = new LinkedHashMap<String, List<ObjectRule>>();
            for (Map.Entry<String, List<ObjectRule>> entry : candidates.entrySet()) {
                frozen.put(entry.getKey(), Collections.unmodifiableList(entry.getValue()));
            }
            excluded = Collections.unmodifiableMap(exclusions);
            links = Collections.unmodifiableMap(frozen);
        }
    }
}
