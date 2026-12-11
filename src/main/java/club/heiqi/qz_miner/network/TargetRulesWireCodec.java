package club.heiqi.qz_miner.network;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import club.heiqi.qz_miner.objectrule.ObjectRuleParser;
import club.heiqi.qz_miner.objectrule.ObjectRuleSet;
import club.heiqi.qz_miner.objectrule.ObjectRule;
import club.heiqi.qz_miner.objectrule.BlockSelector;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

/** 统一规则的有界结构编码；正文只在所属主线程解析为业务规则。 */
public final class TargetRulesWireCodec {
    public static final int PROTOCOL_VERSION = 1;
    public static final int SECTION_MAX_BYTES = 32 * 1024;
    public static final int LOGICAL_MAX_BYTES = 128 * 1024;
    public static final int FRAGMENT_DATA_MAX_BYTES = 16 * 1024;
    public static final int FRAGMENT_HEADER_BYTES = 32;
    public static final int MAX_RULES = ObjectRuleSet.MAX_RULES;
    public static final int MAX_MEMBERS = ObjectRule.MAX_MEMBERS;
    public static final int MAX_TOTAL_MEMBERS = ObjectRuleSet.MAX_TOTAL_MEMBERS;
    public static final int MAX_STRING_BYTES = BlockSelector.MAX_CANONICAL_LENGTH;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private TargetRulesWireCodec() {}

    /** 配置提交使用实际生产编码验证容量，不另维护近似估算。 */
    public static void validateRuleSection(ObjectRuleSet rules) {
        encodeRuleSection(rules);
    }

    public static byte[] encodeRuleSection(ObjectRuleSet rules) {
        if (rules == null) {
            throw new IllegalArgumentException("规则不可为空");
        }
        ByteBuf out = Unpooled.buffer(256, SECTION_MAX_BYTES);
        try {
            List<?> values = rules.toConfig();
            if (values.size() > MAX_RULES) {
                throw new IllegalArgumentException("规则数量超限");
            }
            out.writeInt(values.size());
            int totalMembers = 0;
            for (Object value : values) {
                Map<?, ?> rule = (Map<?, ?>) value;
                Map<?, ?> scope = (Map<?, ?>) rule.get("scope");
                writeString(out, (String) rule.get("id"));
                writeString(out, (String) rule.get("effect"));
                writeString(out, (String) scope.get("operation"));
                writeString(out, (String) scope.get("modeSelection"));
                writeStrings(out, (List<?>) scope.get("modes"), MAX_MEMBERS);
                List<?> members = (List<?>) rule.get("members");
                totalMembers += members.size();
                if (totalMembers > MAX_TOTAL_MEMBERS) {
                    throw new IllegalArgumentException("规则成员总数超限");
                }
                writeStrings(out, members, MAX_MEMBERS);
            }
            byte[] bytes = new byte[out.readableBytes()];
            out.readBytes(bytes);
            return bytes;
        } catch (IndexOutOfBoundsException failure) {
            throw new IllegalArgumentException("规则节超过32KiB", failure);
        } finally {
            out.release();
        }
    }

    public static ObjectRuleSet decodeRuleSection(byte[] bytes, boolean serverConstraints) {
        if (bytes == null || bytes.length > SECTION_MAX_BYTES) {
            throw new IllegalArgumentException("规则节容量非法");
        }
        ByteBuf in = Unpooled.wrappedBuffer(bytes);
        try {
            int count = readCount(in, MAX_RULES);
            int totalMembers = 0;
            List<Map<String, Object>> rules = new ArrayList<Map<String, Object>>(count);
            for (int i = 0; i < count; i++) {
                Map<String, Object> rule = new LinkedHashMap<String, Object>();
                rule.put("id", readString(in));
                rule.put("effect", readString(in));
                Map<String, Object> scope = new LinkedHashMap<String, Object>();
                scope.put("operation", readString(in));
                scope.put("modeSelection", readString(in));
                scope.put("modes", readStrings(in, MAX_MEMBERS));
                rule.put("scope", scope);
                List<String> members = readStrings(in, MAX_MEMBERS);
                totalMembers += members.size();
                if (totalMembers > MAX_TOTAL_MEMBERS) {
                    throw new IllegalArgumentException("规则成员总数超限");
                }
                rule.put("members", members);
                rules.add(rule);
            }
            if (in.isReadable()) {
                throw new IllegalArgumentException("规则节存在尾随内容");
            }
            ObjectRuleParser.ParseResult result = ObjectRuleParser.parse(rules,
                    serverConstraints ? "server.objectRules" : "player.objectRules", serverConstraints);
            if (!result.isValid()) {
                throw new IllegalArgumentException(String.valueOf(result.errors()));
            }
            return result.rules();
        } catch (IndexOutOfBoundsException failure) {
            throw new IllegalArgumentException("规则节被截断", failure);
        } finally {
            in.release();
        }
    }

    static void writeSection(ByteBuf out, ObjectRuleSet rules) {
        byte[] bytes = encodeRuleSection(rules);
        out.writeInt(bytes.length);
        out.writeBytes(bytes);
    }

    public static byte[] readSection(ByteBuf in) {
        int length = readCount(in, SECTION_MAX_BYTES);
        if (length > in.readableBytes()) {
            throw new IllegalArgumentException("规则节被截断");
        }
        byte[] bytes = new byte[length];
        in.readBytes(bytes);
        return bytes;
    }

    public static void writeString(ByteBuf out, String value) {
        if (value == null) {
            throw new IllegalArgumentException("文本不可为空");
        }
        byte[] bytes = value.getBytes(UTF8);
        if (bytes.length > MAX_STRING_BYTES) {
            throw new IllegalArgumentException("文本容量超限");
        }
        out.writeInt(bytes.length);
        out.writeBytes(bytes);
    }

    public static String readString(ByteBuf in) {
        int length = readCount(in, MAX_STRING_BYTES);
        return readUtf8(in, length);
    }

    /** 工具策略既有帧使用 unsigned-short 长度，独立于规则节的 int 长度。 */
    public static void writeShortString(ByteBuf out, String value) {
        if (value == null) {
            throw new IllegalArgumentException("文本不可为空");
        }
        byte[] bytes = value.getBytes(UTF8);
        if (bytes.length > MAX_STRING_BYTES) {
            throw new IllegalArgumentException("文本容量超限");
        }
        out.writeShort(bytes.length);
        out.writeBytes(bytes);
    }

    public static String readShortString(ByteBuf in) {
        int length = in.readUnsignedShort();
        if (length > MAX_STRING_BYTES) {
            throw new IllegalArgumentException("文本容量超限");
        }
        return readUtf8(in, length);
    }

    private static String readUtf8(ByteBuf in, int length) {
        if (length > in.readableBytes()) {
            throw new IllegalArgumentException("文本被截断");
        }
        byte[] bytes = new byte[length];
        in.readBytes(bytes);
        try {
            return UTF8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException failure) {
            throw new IllegalArgumentException("非法UTF-8", failure);
        }
    }

    private static void writeStrings(ByteBuf out, List<?> values, int limit) {
        if (values == null || values.size() > limit) {
            throw new IllegalArgumentException("列表容量非法");
        }
        out.writeInt(values.size());
        for (Object value : values) {
            writeString(out, (String) value);
        }
    }

    private static List<String> readStrings(ByteBuf in, int limit) {
        int count = readCount(in, limit);
        List<String> values = new ArrayList<String>(count);
        for (int i = 0; i < count; i++) {
            values.add(readString(in));
        }
        return values;
    }

    private static int readCount(ByteBuf in, int limit) {
        int count = in.readInt();
        if (count < 0 || count > limit) {
            throw new IllegalArgumentException("列表或文本长度非法");
        }
        return count;
    }
}
