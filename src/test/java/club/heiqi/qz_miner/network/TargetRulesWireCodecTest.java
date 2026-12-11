package club.heiqi.qz_miner.network;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.objectrule.BlockSelector;
import club.heiqi.qz_miner.objectrule.ObjectRule;
import club.heiqi.qz_miner.objectrule.ObjectRuleParser;
import club.heiqi.qz_miner.objectrule.ObjectRuleSet;
import club.heiqi.qz_miner.objectrule.RuleOperation;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

/** 沿用既有规则正文往返、上下限、截断与尾随字节断言。 */
public class TargetRulesWireCodecTest {

    @Test
    public void roundTripKeepsFullStructuredMembers() {
        ObjectRuleSet rules = new ObjectRuleSet(Collections.singletonList(
                new ObjectRule("logs", ObjectRule.Effect.LINK,
                        new ObjectRule.Scope(RuleOperation.MINING, ObjectRule.ModeSelection.SELECTED,
                                Collections.singletonList("chain_logging")), Arrays.asList(
                                ObjectRuleParser.parseSelector("minecraft:log@0"),
                                ObjectRuleParser.parseSelector(
                                        "minecraft:log@[4,8,12,16,24902,65535,16777216,2147483647]")))));
        byte[] encoded = TargetRulesWireCodec.encodeRuleSection(rules);
        ObjectRuleSet decoded = TargetRulesWireCodec.decodeRuleSection(encoded, false);

        Assert.assertEquals("minecraft:log@[4,8,12,16,24902,65535,16777216,2147483647]",
                decoded.rules().get(0).members().get(1).canonical());
        ObjectRuleParser.ParseResult reparsed = ObjectRuleParser.parse(
                decoded.toConfig(), "player.objectRules", false);
        Assert.assertTrue(reparsed.isValid());
        Assert.assertEquals(2, reparsed.rules().rules().get(0).members().size());
        Assert.assertEquals("minecraft:log@0",
                reparsed.rules().rules().get(0).members().get(0).canonical());
        Assert.assertTrue(reparsed.rules().rules().get(0).matches("minecraft:log", Integer.MAX_VALUE));
        Assert.assertEquals(TargetRulesWireCodec.MAX_STRING_BYTES, BlockSelector.MAX_CANONICAL_LENGTH);
    }

    @Test
    public void oversizedAndTruncatedPayloadsAreInvalid() {
        assertInvalid(new byte[TargetRulesWireCodec.SECTION_MAX_BYTES + 1]);

        byte[] source = TargetRulesWireCodec.encodeRuleSection(ObjectRuleSet.EMPTY);
        assertInvalid(Arrays.copyOf(source, source.length - 1));
    }

    @Test
    public void countsAreRejectedAtWireBoundary() {
        ByteBuf badCount = Unpooled.buffer();
        try {
            badCount.writeInt(TargetRulesWireCodec.MAX_RULES + 1);
            byte[] bytes = new byte[badCount.readableBytes()];
            badCount.readBytes(bytes);
            assertInvalid(bytes);
        } finally {
            badCount.release();
        }
    }

    @Test
    public void trailingBytesAreRejected() {
        byte[] source = TargetRulesWireCodec.encodeRuleSection(ObjectRuleSet.EMPTY);
        assertInvalid(Arrays.copyOf(source, source.length + 1));
    }

    private static void assertInvalid(byte[] bytes) {
        try {
            TargetRulesWireCodec.decodeRuleSection(bytes, false);
            Assert.fail("非法规则正文必须拒绝");
        } catch (IllegalArgumentException expected) {
            // 保留旧解码失败断言。
        }
    }
}
