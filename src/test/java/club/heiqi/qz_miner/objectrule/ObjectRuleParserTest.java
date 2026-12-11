package club.heiqi.qz_miner.objectrule;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

/** 既有 selector 规范化、成员顺序和不可变快照断言。 */
public class ObjectRuleParserTest {

    @Test
    public void parsesAllSelectorFormsAndCanonicalizesSetOrder() {
        Assert.assertEquals("minecraft:log@0", ObjectRuleParser.parseSelector("minecraft:log@0").canonical());
        Assert.assertEquals("minecraft:log@*", ObjectRuleParser.parseSelector("minecraft:log@*").canonical());
        Assert.assertEquals("minecraft:log@[0,4,8,12]",
                ObjectRuleParser.parseSelector("minecraft:log@[12,0,8,4]").canonical());
        Assert.assertEquals("minecraft:log@[16,24902,65535,16777216,2147483647]",
                ObjectRuleParser.parseSelector(
                        "minecraft:log@[2147483647,16,16777216,65535,24902]").canonical());
        Assert.assertTrue(ObjectRuleParser.parseSelector("minecraft:log@2147483647")
                .matches("minecraft:log", Integer.MAX_VALUE));
    }

    @Test
    public void mixedCaseRegistryIsPreservedAndMatchedCaseSensitively() {
        BlockSelector selector = ObjectRuleParser.parseSelector("GalaxySpace:barnardaCleaves@*");

        Assert.assertEquals("GalaxySpace:barnardaCleaves", selector.registry());
        Assert.assertEquals("GalaxySpace:barnardaCleaves@*", selector.canonical());
        Assert.assertTrue(selector.matches("GalaxySpace:barnardaCleaves", 0));
        Assert.assertFalse(selector.matches("galaxyspace:barnardacleaves", 0));
    }

    @Test
    public void registrySyntaxStillRejectsExtraColonUnicodeAndUnlistedPunctuation() {
        assertInvalidSelector("GalaxySpace:barnarda:Cleaves@*");
        assertInvalidSelector("GaláxySpace:barnardaCleaves@*");
        assertInvalidSelector("GalaxySpace:barnardaCleaves!@*");
    }

    @Test
    public void sameGroupSelectorsKeepInputOrderAndCanonicalMemberBoundaries() {
        ObjectRuleParser.ParseResult parsed = parse(Arrays.asList(
                groupMap("logs", modes("chain_base"),
                        "minecraft:log@0", "minecraft:log@[4,8]", "minecraft:stone@0")));

        Assert.assertTrue(parsed.isValid());
        Assert.assertEquals(3, parsed.rules().rules().get(0).members().size());
        Assert.assertEquals("minecraft:log@0",
                parsed.rules().rules().get(0).members().get(0).canonical());
        Assert.assertEquals("minecraft:log@[4,8]",
                parsed.rules().rules().get(0).members().get(1).canonical());
        Assert.assertEquals("minecraft:stone@0",
                parsed.rules().rules().get(0).members().get(2).canonical());
    }

    @Test
    public void disjointSelectorsAndSeparateScopesRemainValid() {
        Assert.assertTrue(parse(Arrays.asList(
                groupMap("a", modes("chain_base"), "minecraft:log@*"),
                groupMap("b", modes("chain_ore"), "minecraft:log@0"))).isValid());
        Assert.assertTrue(parse(Arrays.asList(
                groupMap("a", modes("chain_base"), "minecraft:log@0"),
                groupMap("b", modes("chain_base"), "minecraft:log@4"))).isValid());
        Assert.assertTrue(parse(Arrays.asList(
                groupMap("a", modes("chain_base"), "minecraft:log@16777216"),
                groupMap("b", modes("chain_base"), "minecraft:log@65535"))).isValid());
    }

    @Test
    public void invalidIdsEmptyGroupsAndSelectorsAreRejected() {
        Assert.assertFalse(parse(Arrays.asList(groupMap("", "minecraft:log@0"))).isValid());
        Assert.assertFalse(parse(Collections.singletonList(groupMap("a"))).isValid());
        Assert.assertFalse(parse(Arrays.asList(groupMap("a", "minecraft:log@-1"))).isValid());
        Assert.assertFalse(parse(Arrays.asList(
                groupMap("a", "minecraft:log@2147483648"))).isValid());
        Assert.assertFalse(parse(Arrays.asList(
                groupMap("a", "minecraft:log@0"), groupMap("a", "minecraft:stone@0"))).isValid());
    }

    @Test
    public void metadataUsesOnlyAsciiDecimalAndSelectorLengthRemainsBounded() {
        assertInvalidSelector("minecraft:log@-1");
        assertInvalidSelector("minecraft:log@+1");
        assertInvalidSelector("minecraft:log@2147483648");
        assertInvalidSelector("minecraft:log@١");

        StringBuilder within = new StringBuilder("minecraft:log@[");
        int value = 0;
        while (within.length() + (value > 0 ? 1 : 0)
                + Integer.toString(value).length() + 1 <= BlockSelector.MAX_CANONICAL_LENGTH) {
            if (value > 0) {
                within.append(',');
            }
            within.append(value++);
        }
        within.append(']');
        Assert.assertTrue(within.length() <= BlockSelector.MAX_CANONICAL_LENGTH);
        Assert.assertEquals(within.toString(), ObjectRuleParser.parseSelector(within.toString()).canonical());

        StringBuilder oversized = new StringBuilder(within);
        while (oversized.length() <= BlockSelector.MAX_CANONICAL_LENGTH) {
            oversized.append('0');
        }
        assertInvalidSelector(oversized.toString());
    }

    @Test
    public void ruleSetAndMembersAreImmutable() {
        ObjectRuleSet rules = new ObjectRuleSet(Collections.singletonList(
                group("logs", "minecraft:log@[0,4]")));
        try {
            rules.rules().add(null);
            Assert.fail("规则集必须不可变");
        } catch (UnsupportedOperationException expected) {
            // 预期拒绝修改或非法输入
        }
        try {
            rules.rules().get(0).members().clear();
            Assert.fail("成员必须不可变");
        } catch (UnsupportedOperationException expected) {
            // 预期拒绝修改或非法输入
        }
        try {
            rules.rules().get(0).scope().modes().add("chain_base");
            Assert.fail("模式列表必须不可变");
        } catch (UnsupportedOperationException expected) {
            // 预期拒绝修改或非法输入
        }
    }

    private static ObjectRule group(String id, String... members) {
        List<BlockSelector> selectors = new ArrayList<BlockSelector>();
        for (String member : members) {
            selectors.add(ObjectRuleParser.parseSelector(member));
        }
        return new ObjectRule(id, ObjectRule.Effect.LINK,
                new ObjectRule.Scope(RuleOperation.MINING, ObjectRule.ModeSelection.SELECTED,
                        Collections.singletonList("chain_base")), selectors);
    }

    private static void assertInvalidSelector(String selector) {
        try {
            ObjectRuleParser.parseSelector(selector);
            Assert.fail("selector must be rejected: " + selector);
        } catch (IllegalArgumentException expected) {
            // 预期拒绝修改或非法输入
        }
    }

    private static Map<String, Object> groupMap(String id, String... members) {
        Map<String, Object> group = new LinkedHashMap<String, Object>();
        group.put("id", id);
        group.put("effect", "link");
        Map<String, Object> scope = new LinkedHashMap<String, Object>();
        scope.put("operation", "mining");
        scope.put("modeSelection", "selected");
        scope.put("modes", Collections.singletonList("chain_base"));
        group.put("scope", scope);
        group.put("members", new ArrayList<String>(Arrays.asList(members)));
        return group;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> groupMap(String id, List<String> modes, String... members) {
        Map<String, Object> group = groupMap(id, members);
        ((Map<String, Object>) group.get("scope")).put("modes", modes);
        return group;
    }

    private static ObjectRuleParser.ParseResult parse(Object raw) {
        return ObjectRuleParser.parse(raw, "player.objectRules", false);
    }

    private static List<String> modes(String... modes) {
        return new ArrayList<String>(Arrays.asList(modes));
    }
}
