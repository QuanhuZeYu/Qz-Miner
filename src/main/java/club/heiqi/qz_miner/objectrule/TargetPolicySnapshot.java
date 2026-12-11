package club.heiqi.qz_miner.objectrule;

import java.util.Collections;
import java.util.Map;

import club.heiqi.qz_miner.chain.mode.ChainSubMode;

/** 单轮冻结的只读策略，没有世界或玩家引用。 */
public final class TargetPolicySnapshot {
    public static final TargetPolicySnapshot EMPTY = new TargetPolicySnapshot(TargetPolicy.EMPTY, null, null, 0,
            Collections.<String, MetadataDomain>emptyMap(), Collections.<String, MetadataDomain>emptyMap());

    private final TargetPolicy policy;
    private final ChainSubMode subMode;
    private final String seedRegistry;
    private final int seedMetadata;
    private final Map<String, MetadataDomain> linked;
    private final Map<String, MetadataDomain> excluded;

    TargetPolicySnapshot(TargetPolicy policy, ChainSubMode subMode, String seedRegistry, int seedMetadata,
            Map<String, MetadataDomain> linked, Map<String, MetadataDomain> excluded) {
        this.policy = policy;
        this.subMode = subMode;
        this.seedRegistry = seedRegistry;
        this.seedMetadata = seedMetadata;
        this.linked = linked;
        this.excluded = excluded;
    }

    public TargetPolicy policy() {
        return policy;
    }

    public ChainSubMode subMode() {
        return subMode;
    }

    public String seedRegistry() {
        return seedRegistry;
    }

    public int seedMetadata() {
        return seedMetadata;
    }

    public boolean matchesLinked(String registry, int meta) {
        return TargetPolicy.matches(linked, registry, meta) && !isExcluded(registry, meta);
    }

    public boolean isExcluded(String registry, int meta) {
        return TargetPolicy.matches(excluded, registry, meta);
    }

    public boolean hasLinks() {
        return !linked.isEmpty();
    }
}
