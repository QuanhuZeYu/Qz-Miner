package club.heiqi.qz_miner.objectrule;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.chain.mode.ChainSubMode;

/** 既有种子解析、完整 metadata 域和冻结语义断言。 */
public class TargetPolicySnapshotTest {
    @Test
    public void resolvesSeedAndFreezesAllMembersAndMetadataIntervals() {
        ObjectRule group = new ObjectRule("mixed", ObjectRule.Effect.LINK,
                new ObjectRule.Scope(RuleOperation.MINING, ObjectRule.ModeSelection.SELECTED,
                        Collections.singletonList("chain_ore")),
                Arrays.asList(BlockSelector.set("minecraft:stone", Arrays.asList(1, 4, 8)),
                        BlockSelector.wildcard("minecraft:log")));
        ObjectRuleSet rules = new ObjectRuleSet(Collections.singletonList(group));
        TargetPolicySnapshot frozen = policy(rules).forSeed(ChainSubMode.CHAIN_ORE, "minecraft:stone", 4);
        Assert.assertTrue(frozen.matchesLinked("minecraft:stone", 1));
        Assert.assertTrue(frozen.matchesLinked("minecraft:stone", 8));
        Assert.assertFalse(frozen.matchesLinked("minecraft:stone", 2));
        Assert.assertTrue(frozen.matchesLinked("minecraft:log", 15));
        Assert.assertTrue(frozen.matchesLinked("minecraft:log", Integer.MAX_VALUE));

        ObjectRule replacement = new ObjectRule("new", ObjectRule.Effect.LINK,
                new ObjectRule.Scope(RuleOperation.MINING, ObjectRule.ModeSelection.SELECTED,
                        Collections.singletonList("chain_ore")),
                Collections.singletonList(BlockSelector.single("minecraft:dirt", 0)));
        rules = new ObjectRuleSet(Collections.singletonList(replacement));
        Assert.assertTrue(policy(rules).forSeed(ChainSubMode.CHAIN_ORE, "minecraft:dirt", 0).matchesLinked("minecraft:dirt", 0));
        Assert.assertTrue(frozen.matchesLinked("minecraft:log", 7));
    }

    @Test
    public void duplicateRegistryMembersUnionAcrossTheFullIntDomain() {
        ObjectRule group = new ObjectRule("extended", ObjectRule.Effect.LINK,
                new ObjectRule.Scope(RuleOperation.MINING, ObjectRule.ModeSelection.SELECTED,
                        Collections.singletonList("chain_base")),
                Arrays.asList(BlockSelector.single("test:block", 16),
                        BlockSelector.set("test:block", Arrays.asList(24902, 65535)),
                        BlockSelector.single("test:block", 16777216),
                        BlockSelector.single("test:block", Integer.MAX_VALUE)));

        TargetPolicySnapshot frozen = policy(new ObjectRuleSet(Collections.singletonList(group)))
                .forSeed(ChainSubMode.CHAIN_BASE, "test:block", 16);

        Assert.assertTrue(frozen.matchesLinked("test:block", 16));
        Assert.assertTrue(frozen.matchesLinked("test:block", 24902));
        Assert.assertTrue(frozen.matchesLinked("test:block", 65535));
        Assert.assertTrue(frozen.matchesLinked("test:block", 16777216));
        Assert.assertTrue(frozen.matchesLinked("test:block", Integer.MAX_VALUE));
        Assert.assertFalse(frozen.matchesLinked("test:block", -1));
        Assert.assertFalse(frozen.matchesLinked("test:block", 17));
    }

    @Test
    public void noModeOrSeedMatchReturnsEmptyExtension() {
        ObjectRule group = new ObjectRule("logs", ObjectRule.Effect.LINK,
                new ObjectRule.Scope(RuleOperation.MINING, ObjectRule.ModeSelection.SELECTED,
                        Collections.singletonList("chain_base")),
                Collections.singletonList(BlockSelector.wildcard("minecraft:log")));
        ObjectRuleSet rules = new ObjectRuleSet(Collections.singletonList(group));
        Assert.assertFalse(policy(rules).forSeed(ChainSubMode.CHAIN_ORE, "minecraft:log", 0).hasLinks());
        Assert.assertFalse(policy(rules).forSeed(ChainSubMode.CHAIN_BASE, "minecraft:stone", 0).hasLinks());
    }
    private static TargetPolicy policy(ObjectRuleSet rules) {
        return TargetPolicy.of(0L, 1L, ObjectRuleSet.EMPTY, rules);
    }
}
