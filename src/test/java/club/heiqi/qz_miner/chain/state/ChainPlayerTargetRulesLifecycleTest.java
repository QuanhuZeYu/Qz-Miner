package club.heiqi.qz_miner.chain.state;

import java.util.Collections;
import java.util.UUID;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.objectrule.ObjectRule;
import club.heiqi.qz_miner.objectrule.ObjectRuleParser;
import club.heiqi.qz_miner.objectrule.ObjectRuleSet;
import club.heiqi.qz_miner.objectrule.RuleOperation;
import club.heiqi.qz_miner.objectrule.TargetPolicy;

/** 既有玩家状态移除时规则及版本清理断言。 */
public class ChainPlayerTargetRulesLifecycleTest {

    @Test
    public void explicitPlayerStateCleanupClearsRulesAndRevision() {
        ChainPlayerState state = new ChainPlayerState(UUID.randomUUID());
        ObjectRuleSet rules = new ObjectRuleSet(Collections.singletonList(new ObjectRule(
                "logs", ObjectRule.Effect.LINK,
                new ObjectRule.Scope(RuleOperation.MINING, ObjectRule.ModeSelection.SELECTED,
                        Collections.singletonList("chain_base")),
                Collections.singletonList(ObjectRuleParser.parseSelector("minecraft:log@*")))));
        state.setTargetPolicy(TargetPolicy.of(0L, 9L, ObjectRuleSet.EMPTY, rules), true);
        state.clearTargetRules();
        Assert.assertTrue(state.getTargetPolicy().playerRules().rules().isEmpty());
        Assert.assertEquals(0L, state.getTargetPolicy().playerRevision());
    }
}
