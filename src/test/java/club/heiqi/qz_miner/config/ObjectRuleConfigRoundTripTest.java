package club.heiqi.qz_miner.config;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import club.heiqi.qz_miner.objectrule.TargetPolicySnapshot;
import club.heiqi.qz_miner.objectrule.ObjectRule;
import club.heiqi.qz_miner.objectrule.RuleOperation;
import club.heiqi.qz_miner.objectrule.TargetPolicy;
import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import club.heiqi.qz_miner.objectrule.ObjectRuleParser;
import club.heiqi.qz_miner.objectrule.ObjectRuleSet;
import club.heiqi.qz_miner.objectrule.BlockSelector;
import club.heiqi.uilib.ui.config.ConfigDocument;

/** 沿用既有 canonical、不可变、语义提交与 UTF-8 往返断言，夹具改为显式玩家规则。 */
public class ObjectRuleConfigRoundTripTest {

    private static final String PATH = "player.objectRules";

    /** #183/#251 的回归输入：红石矿石本体与点燃态 registry（同名跨 registry 桥接）。 */
    private static final String REDSTONE_ORE = "minecraft:redstone_ore";
    private static final String LIT_REDSTONE_ORE = "minecraft:lit_redstone_ore";

    /** #183/#251 的可选 mod 变体成员（mod 未安装时只是不命中，不影响配置合法性）。 */
    private static final String ETFR_DEEPSLATE_REDSTONE_ORE = "etfuturum:deepslate_redstone_ore";
    private static final String ETFR_DEEPSLATE_LIT_REDSTONE_ORE = "etfuturum:deepslate_lit_redstone_ore";

    /** #249 的回归输入：暮色森林极光方块 registry（metadata 为位置相位，必须整体忽略 meta）。 */
    private static final String AURORA_BLOCK = "TwilightForest:tile.TFAuroraBrick";

    private File tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("qz-miner-rule-roundtrip-").toFile();
        ConfigTestSupport.reset();
    }

    @After
    public void tearDown() {
        ConfigTestSupport.reset();
        delete(tempDir);
    }

    // ==================================================================
    // 1. 结构：只断言「可用性」，不冻结组数/成员数
    // ==================================================================

    @Test
    public void ruleFixturesAreCompleteParsableAndImmutable() {
        List<Map<String, Object>> groups = configuredRules();
        Assert.assertFalse("显式规则夹具须含既有成员", groups.isEmpty());
        Assert.assertTrue("组数不得超过 ObjectRuleSet.MAX_RULES",
                groups.size() <= ObjectRuleSet.MAX_RULES);

        Set<String> ids = new HashSet<String>();
        int totalMembers = 0;
        for (int index = 0; index < groups.size(); index++) {
            Map<String, Object> group = groups.get(index);
            Assert.assertEquals("第 " + index + " 组必须且只有 id/effect/scope/members 四键（保序）",
                    Arrays.asList("id", "effect", "scope", "members"), new ArrayList<Object>(group.keySet()));

            String id = String.valueOf(group.get("id"));
            Assert.assertFalse("组 id 不得为空: 第 " + index + " 组", id.isEmpty());
            Assert.assertTrue("组 id 必须满足 ObjectRule.MAX_ID_LENGTH（实测 " + id.length() + "）",
                    id.length() <= ObjectRule.MAX_ID_LENGTH);
            Assert.assertTrue("组 id 必须唯一: " + id, ids.add(id));

            List<?> modes = (List<?>) ((Map<?, ?>) group.get("scope")).get("modes");
            Assert.assertFalse("selected 规则夹具须声明模式: " + id,
                    modes.isEmpty());
            List<?> members = (List<?>) group.get("members");
            Assert.assertFalse("members 不得为空：空成员的组永不命中: " + id, members.isEmpty());
            Assert.assertTrue("单组成员数不得超过 ObjectRule.MAX_MEMBERS: " + id,
                    members.size() <= ObjectRule.MAX_MEMBERS);
            for (Object member : members) {
                Assert.assertTrue("成员必须是字符串 selector: " + member, member instanceof String);
                Assert.assertFalse("成员不得为空串: " + id, String.valueOf(member).isEmpty());
            }
            totalMembers += members.size();

            assertUnmodifiableList(groups);
            assertUnmodifiableList(modes);
            assertUnmodifiableList(members);
            assertUnmodifiableMap(group);
        }
        Assert.assertTrue("成员总数不得超过 ObjectRuleSet.MAX_TOTAL_MEMBERS",
                totalMembers <= ObjectRuleSet.MAX_TOTAL_MEMBERS);
    }

    // ==================================================================
    // 2. 每个声明模式下每条成员都必须真的命中（否则是死配置）
    // ==================================================================

    @Test
    public void everyFixtureMemberResolvesUnderEveryDeclaredMode() {
        ObjectRuleSet rules = parseConfiguredRules();
        Assert.assertEquals("解析结果必须与显式规则夹具组数一致",
                configuredRules().size(), rules.rules().size());

        for (ObjectRule group : rules.rules()) {
            for (BlockSelector selector : group.members()) {
                Assert.assertEquals("selector canonical round-trip 必须与配置原文一致: "
                        + selector.canonical(), selector.canonical(),
                        ObjectRuleParser.parseSelector(selector.canonical()).canonical());
                int probeMeta = probeMetadata(selector);
                for (String mode : group.scope().modes()) {
                    ChainSubMode subMode = ChainSubMode.valueOf(mode.toUpperCase(java.util.Locale.ROOT));
                    TargetPolicySnapshot frozen = TargetPolicy.of(0L, 1L, ObjectRuleSet.EMPTY, rules)
                            .forSeed(subMode, selector.registry(), probeMeta);
                    Assert.assertFalse("成员在声明模式下必须真的命中（否则是死配置）: group=" + group.id()
                            + " mode=" + mode + " selector=" + selector.canonical(), !frozen.hasLinks());
                    Assert.assertTrue("冻结快照必须允许该成员自身: " + selector.canonical(),
                            frozen.matchesLinked(selector.registry(), probeMeta));
                }
            }
        }
    }

    // ==================================================================
    // 5. 语义校验：零错误 + 提交快照逐组等于显式规则夹具（不是未配置态）
    // ==================================================================

    @Test
    public void ruleFixturesPassSemanticValidatorAndCommitActiveRules() throws Exception {
        ConfigBootstrap.bootstrap(tempDir, null);
        ConfigBootstrap.commit(ConfigTestSupport.changes(PATH, configuredRules()));
        ConfigDocument document = ConfigBootstrap.document();

        ConfigSemanticValidator.ParseOutcome outcome = ConfigSemanticValidator.validate(document);
        Assert.assertTrue("显式规则夹具必须通过 ConfigSemanticValidator（零错误）: "
                + outcome.result.summary(), outcome.isValid());
        Assert.assertTrue("校验结果不得含任何字段错误", outcome.result.errors().isEmpty());

        ObjectRuleSet rules = outcome.snapshot.playerObjectRules();
        Assert.assertNotNull("快照必须含已解析对象规则集", rules);
        Assert.assertFalse("快照不得是未配置态（空规则集）", rules.rules().isEmpty());
        for (ObjectRule group : rules.rules()) {
            Assert.assertFalse("提交快照里不得有永不命中的组: " + group.id(), group.members().isEmpty());
        }
        Assert.assertEquals("启动提交快照必须逐组等于显式规则夹具（不是未配置态）",
                signature(rules), signature(ConfigBootstrap.currentValidatedSnapshot().playerObjectRules()));
    }

    // ==================================================================
    // 6. 中文 id / 全量成员 的 UTF-8 写盘 + 读回 round-trip
    // ==================================================================

    @Test
    public void ruleFixturesWriteAndReloadEveryRuleAsUtf8() throws Exception {
        ConfigBootstrap.bootstrap(tempDir, null);
        ConfigBootstrap.commit(ConfigTestSupport.changes(PATH, configuredRules()));
        File yaml = new File(tempDir, ConfigBootstrap.YAML_FILE_NAME);
        Assert.assertTrue("默认配置必须落盘: " + yaml.getAbsolutePath(), yaml.isFile());

        byte[] bytes = Files.readAllBytes(yaml.toPath());
        String text = strictUtf8(bytes);
        for (Map<String, Object> group : configuredRules()) {
            String id = String.valueOf(group.get("id"));
            Assert.assertTrue("落盘 YAML 必须原样含组 id: " + id, text.contains(id));
            Assert.assertTrue("组 id 必须按 UTF-8 字节序列原样落盘: " + id,
                    indexOf(bytes, id.getBytes(StandardCharsets.UTF_8)) >= 0);
            for (Object member : (List<?>) group.get("members")) {
                String selector = String.valueOf(member);
                Assert.assertTrue("落盘 YAML 必须原样含成员 selector: " + selector, text.contains(selector));
            }
        }

        // 证据输出（进 test-results system-out，供报告引用真实落盘内容）
        String firstId = String.valueOf(configuredRules().get(0).get("id"));
        int at = text.indexOf(firstId);
        System.out.println("[object-rule][utf8] yaml=" + yaml.getAbsolutePath()
                + " bytes=" + bytes.length
                + " utf8SeqOffset=" + indexOf(bytes, firstId.getBytes(StandardCharsets.UTF_8))
                + " snippet=\n"
                + text.substring(Math.max(0, at - 160), Math.min(text.length(), at + 320)));

        ConfigTestSupport.reset();
        ConfigDocument reloaded = ConfigBootstrap.bootstrap(tempDir, null);
        Object raw = reloaded.get(QzMinerConfigSchema.PLAYER_OBJECT_RULES);
        Assert.assertEquals("读回值必须与显式规则夹具全等（顺序/modes/members）",
                configuredRules(), raw);

        ObjectRuleParser.ParseResult parsed = ObjectRuleParser.parse(raw, PATH, false);
        Assert.assertTrue("读回值必须仍可解析: " + parsed.error(), parsed.isValid());
        Assert.assertEquals("读回后每组 id 与成员必须原样（中文无乱码）",
                signature(parseConfiguredRules()), signature(parsed.rules()));
    }

    // ==================================================================
    // helpers
    // ==================================================================

    /** @return 显式规则夹具解析后的不可变规则集；默认配置非法时直接失败 */
    private static List<Map<String, Object>> configuredRules() {
        ObjectRule.Scope scope = new ObjectRule.Scope(RuleOperation.MINING, ObjectRule.ModeSelection.SELECTED,
                Arrays.asList("chain_base", "chain_ore", "area_same_block", "area_ore"));
        ObjectRule redstone = new ObjectRule("红石矿石", ObjectRule.Effect.LINK, scope, Arrays.asList(
                BlockSelector.wildcard(REDSTONE_ORE), BlockSelector.wildcard(LIT_REDSTONE_ORE),
                BlockSelector.wildcard(ETFR_DEEPSLATE_REDSTONE_ORE),
                BlockSelector.wildcard(ETFR_DEEPSLATE_LIT_REDSTONE_ORE)));
        ObjectRule aurora = new ObjectRule("极光方块", ObjectRule.Effect.LINK, scope,
                Collections.singletonList(BlockSelector.wildcard(AURORA_BLOCK)));
        return new ObjectRuleSet(Arrays.asList(redstone, aurora)).toConfig();
    }

    private static ObjectRuleSet parseConfiguredRules() {
        ObjectRuleParser.ParseResult parsed = ObjectRuleParser.parse(configuredRules(), PATH, false);
        Assert.assertTrue("显式规则夹具必须解析为有效规则集（含对象与范围校验）: " + parsed.error(),
                parsed.isValid());
        return parsed.rules();
    }

    /** @return 逐组签名（id + modes 顺序 + members canonical 顺序），用于跨表示形式比较同一配置 */
    private static List<String> signature(ObjectRuleSet rules) {
        List<String> signature = new ArrayList<String>();
        Assert.assertNotNull("规则集不得为 null", rules);
        for (ObjectRule group : rules.rules()) {
            StringBuilder row = new StringBuilder(group.id()).append('|').append(group.scope().modes());
            for (BlockSelector selector : group.members()) {
                row.append('|').append(selector.canonical());
            }
            signature.add(row.toString());
        }
        return signature;
    }

    /** @return selector 自描述的一个可命中 metadata（通配取非零值，证明不依赖具体相位） */
    private static int probeMetadata(BlockSelector selector) {
        if (selector.specificity() == BlockSelector.Specificity.WILDCARD) {
            return 7;
        }
        return selector.metadata().get(0).intValue();
    }

    /** 严格 UTF-8 解码：遇到非法字节直接失败（用于证明文件确实是 UTF-8，而非平台默认编码）。 */
    private static String strictUtf8(byte[] bytes) throws Exception {
        java.nio.charset.CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        return decoder.decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    @SuppressWarnings("unchecked")
    private static void assertUnmodifiableList(List<?> list) {
        try {
            ((List<Object>) list).add("mutated");
            Assert.fail("默认值列表必须不可变");
        } catch (UnsupportedOperationException expected) {
            // ok
        }
    }

    @SuppressWarnings("unchecked")
    private static void assertUnmodifiableMap(Map<?, ?> map) {
        try {
            ((Map<Object, Object>) map).put("mutated", "mutated");
            Assert.fail("默认值组必须不可变");
        } catch (UnsupportedOperationException expected) {
            // ok
        }
    }

    private static void delete(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                delete(child);
            }
        }
        file.delete();
    }
}
