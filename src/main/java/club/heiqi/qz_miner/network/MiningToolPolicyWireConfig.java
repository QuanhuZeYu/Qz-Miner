package club.heiqi.qz_miner.network;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import club.heiqi.qz_miner.toolswap.MiningToolMode;
import club.heiqi.qz_miner.toolswap.MiningToolPolicy;
import club.heiqi.qz_miner.toolswap.ToolSelector;
import club.heiqi.qz_miner.toolswap.ToolSelectorParser;
import io.netty.buffer.ByteBuf;

/** 配置帧中的有界原始工具授权；业务解析由所属主线程完成。 */
public final class MiningToolPolicyWireConfig {

    public static final int MAX_SELECTORS = 128;
    public static final int MAX_PAYLOAD_BYTES = TargetRulesWireCodec.SECTION_MAX_BYTES;
    private static final int CONFIG_HEADER_BYTES = 20;

    private final int modeCode;
    private final long revision;
    private final List<String> selectors;
    private final boolean valid;

    private MiningToolPolicyWireConfig(long revision, int modeCode, List<String> selectors, boolean valid) {
        this.revision = revision;
        this.modeCode = modeCode;
        this.selectors = Collections.unmodifiableList(new ArrayList<String>(selectors));
        this.valid = valid;
    }

    public static MiningToolPolicyWireConfig fromPolicy(MiningToolPolicy policy) {
        return fromPolicy(0L, policy);
    }

    public static MiningToolPolicyWireConfig fromPolicy(long revision, MiningToolPolicy policy) {
        if (policy == null || revision < 0L) {
            throw new IllegalArgumentException("工具策略及 revision 必须有效");
        }
        List<String> values = new ArrayList<String>();
        for (ToolSelector selector : policy.selectors()) {
            values.add(selector.canonicalText());
        }
        if (values.size() > MAX_SELECTORS) {
            throw new IllegalArgumentException("工具池最多允许 " + MAX_SELECTORS + " 项");
        }
        MiningToolPolicyWireConfig wire = new MiningToolPolicyWireConfig(
                revision, policy.mode().wireCode(), values, true);
        if (wire.encodedSize() + CONFIG_HEADER_BYTES > MAX_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("工具策略配置帧超过 32KiB");
        }
        for (String value : values) {
            if (value.getBytes(java.nio.charset.Charset.forName("UTF-8")).length > TargetRulesWireCodec.MAX_STRING_BYTES) {
                throw new IllegalArgumentException("工具选择器超过 1024 UTF-8 bytes");
            }
        }
        return wire;
    }

    public static MiningToolPolicyWireConfig read(ByteBuf buf) {
        if (buf == null || buf.readableBytes() > MAX_PAYLOAD_BYTES - CONFIG_HEADER_BYTES) {
            return invalid();
        }
        try {
            long revision = buf.readLong();
            int modeCode = buf.readInt();
            int count = buf.readInt();
            if (revision < 0L || count < 0 || count > MAX_SELECTORS) {
                return invalid();
            }
            List<String> values = new ArrayList<String>(count);
            for (int i = 0; i < count; i++) {
                String value = TargetRulesWireCodec.readShortString(buf);
                if (value == null) {
                    return invalid();
                }
                values.add(value);
            }
            if (buf.isReadable()) {
                return invalid();
            }
            return new MiningToolPolicyWireConfig(revision, modeCode, values, true);
        } catch (IllegalArgumentException failure) {
            return invalid();
        } catch (IndexOutOfBoundsException failure) {
            return invalid();
        }
    }

    public void write(ByteBuf buf) {
        if (!valid || encodedSize() + CONFIG_HEADER_BYTES > MAX_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("无效的工具策略配置帧");
        }
        buf.writeLong(revision);
        buf.writeInt(modeCode);
        buf.writeInt(selectors.size());
        for (String selector : selectors) {
            TargetRulesWireCodec.writeShortString(buf, selector);
        }
    }

    /** 主线程整包校验，未知模式、重复或非法 selector 均拒绝。 */
    public MiningToolPolicy toPolicy() {
        if (!valid) {
            return null;
        }
        MiningToolMode mode = MiningToolMode.fromWireCode(modeCode);
        ToolSelectorParser.ParseResult parsed = ToolSelectorParser.parseList(
                selectors, "client.miningToolPoolSelectors");
        return mode == null || !parsed.isValid() ? null : MiningToolPolicy.of(mode, parsed.selectors());
    }

    public boolean isValid() {
        return valid;
    }

    public long revision() {
        return revision;
    }

    public int encodedSize() {
        int size = 16;
        for (String selector : selectors) {
            size += 2 + selector.getBytes(java.nio.charset.Charset.forName("UTF-8")).length;
        }
        return size;
    }

    private static MiningToolPolicyWireConfig invalid() {
        return new MiningToolPolicyWireConfig(-1L, -1, Collections.<String>emptyList(), false);
    }
}
