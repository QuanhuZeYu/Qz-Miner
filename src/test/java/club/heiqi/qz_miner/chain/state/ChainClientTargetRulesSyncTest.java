package club.heiqi.qz_miner.chain.state;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.config.CommittedSnapshot;
import club.heiqi.qz_miner.config.CommittedSnapshotTestFactory;
import club.heiqi.qz_miner.objectrule.TargetPolicy;
import club.heiqi.qz_miner.objectrule.ObjectRuleSet;

/** 既有确认快照、乱序、正文来源和重连断言。 */
public class ChainClientTargetRulesSyncTest {

    @Test
    public void ackForRevisionNUsesNRequestWhenGlobalConfigurationHasMovedOn() {
        ChainClientState state = new ChainClientState();
        CommittedSnapshot n = snapshot(5L, rules("logs", "minecraft:log@*"));
        CommittedSnapshot nPlusOne = snapshot(6L, rules("ores", "minecraft:iron_ore@0"));
        state.beginTargetRulesSync(1L);
        state.registerTargetRulesRequest(1L, n, true);
        state.registerTargetRulesRequest(1L, nPlusOne, false);

        Assert.assertTrue(state.applyTargetRulesSync(1L, 5L, 5L, true, true, policy(n)));
        Assert.assertSame(n.snapshot.playerObjectRules(), state.getConfirmedTargetPolicy().playerRules());
        Assert.assertNotSame(nPlusOne.snapshot.playerObjectRules(), state.getConfirmedTargetPolicy().playerRules());
        Assert.assertEquals("新请求仍保持待确认状态", TargetRulesStatus.PENDING, state.getTargetRulesStatus());
        Assert.assertTrue(state.applyTargetRulesSync(1L, 6L, 6L, true, true, policy(nPlusOne)));
        Assert.assertTrue(state.hasConfirmedTargetPolicy());
    }

    @Test
    public void reloadRetainsConfirmedRulesUntilLatestRequestIsConfirmed() {
        ChainClientState state = new ChainClientState();
        CommittedSnapshot old = snapshot(5L, rules("logs", "minecraft:log@*"));
        state.beginTargetRulesSync(1L);
        state.registerTargetRulesRequest(1L, old, true);
        Assert.assertTrue(state.applyTargetRulesSync(1L, 5L, 5L, true, true, policy(old)));
        Assert.assertTrue(state.hasConfirmedTargetPolicy());
        ObjectRuleSet frozen = state.getConfirmedTargetPolicy().playerRules();

        CommittedSnapshot cleared = snapshot(6L, Collections.<Map<String, Object>>emptyList());
        state.registerTargetRulesRequest(1L, cleared, false);
        Assert.assertEquals(TargetRulesStatus.PENDING, state.getTargetRulesStatus());
        Assert.assertSame("已冻结规则仍是原不可变值", old.snapshot.playerObjectRules(), frozen);
        Assert.assertTrue(state.applyTargetRulesSync(1L, 6L, 6L, true, true, policy(cleared)));
        Assert.assertTrue(state.hasConfirmedTargetPolicy());
        Assert.assertSame(cleared.snapshot.playerObjectRules(), state.getConfirmedTargetPolicy().playerRules());
        Assert.assertTrue(state.getConfirmedTargetPolicy().playerRules().rules().isEmpty());
    }

    @Test
    public void oldAckIsIgnoredAfterNewerAck() {
        ChainClientState state = new ChainClientState();
        CommittedSnapshot n = snapshot(5L, rules("logs", "minecraft:log@*"));
        CommittedSnapshot nPlusOne = snapshot(6L, rules("ores", "minecraft:iron_ore@0"));
        state.beginTargetRulesSync(1L);
        state.registerTargetRulesRequest(1L, n, true);
        state.registerTargetRulesRequest(1L, nPlusOne, false);

        Assert.assertTrue(state.applyTargetRulesSync(1L, 6L, 6L, true, true, policy(nPlusOne)));
        Assert.assertFalse(state.applyTargetRulesSync(1L, 5L, 5L, true, true, policy(n)));
        Assert.assertSame(nPlusOne.snapshot.playerObjectRules(), state.getConfirmedTargetPolicy().playerRules());
    }

    @Test
    public void confirmationUsesReceivedRulesInsteadOfUnrelatedCurrentConfiguration() {
        ChainClientState state = new ChainClientState();
        CommittedSnapshot requested = snapshot(5L, rules("requested", "minecraft:log@0"));
        CommittedSnapshot differentCurrent = snapshot(6L, rules("current", "minecraft:stone@0"));
        state.beginTargetRulesSync(1L);
        state.registerTargetRulesRequest(1L, requested, true);

        Assert.assertTrue(state.applyTargetRulesSync(1L, 5L, 5L, true, true, policy(requested)));
        Assert.assertSame(requested.snapshot.playerObjectRules(), state.getConfirmedTargetPolicy().playerRules());
        Assert.assertNotSame(differentCurrent.snapshot.playerObjectRules(), state.getConfirmedTargetPolicy().playerRules());
    }

    @Test
    public void reconnectClearsPendingAndRejectsOldConnectionAck() {
        ChainClientState state = new ChainClientState();
        CommittedSnapshot old = snapshot(5L, rules("old", "minecraft:log@*"));
        CommittedSnapshot newer = snapshot(6L, rules("new", "minecraft:stone@0"));
        state.beginTargetRulesSync(1L);
        state.registerTargetRulesRequest(1L, old, true);
        state.clearTargetRulesSync();
        state.beginTargetRulesSync(2L);
        state.registerTargetRulesRequest(2L, newer, true);

        Assert.assertFalse(state.applyTargetRulesSync(1L, 5L, 5L, true, true, policy(old)));
        Assert.assertTrue(state.applyTargetRulesSync(2L, 6L, 6L, true, true, policy(newer)));
        Assert.assertSame(newer.snapshot.playerObjectRules(), state.getConfirmedTargetPolicy().playerRules());
    }

    private static TargetPolicy policy(CommittedSnapshot committed) {
        return TargetPolicy.of(1L, committed.epoch, ObjectRuleSet.EMPTY, committed.snapshot.playerObjectRules());
    }

    private static CommittedSnapshot snapshot(long epoch, List<Map<String, Object>> groups) {
        return CommittedSnapshotTestFactory.create(epoch, groups);
    }

    private static List<Map<String, Object>> rules(String id, String selector) {
        Map<String, Object> group = new LinkedHashMap<String, Object>();
        group.put("id", id);
        group.put("effect", "link");
        Map<String, Object> scope = new LinkedHashMap<String, Object>();
        scope.put("operation", "mining");
        scope.put("modeSelection", "selected");
        scope.put("modes", Collections.singletonList("chain_base"));
        group.put("scope", scope);
        group.put("members", Collections.singletonList(selector));
        return Collections.singletonList(group);
    }
}
