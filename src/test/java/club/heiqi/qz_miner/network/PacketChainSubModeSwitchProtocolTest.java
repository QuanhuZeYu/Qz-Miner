package club.heiqi.qz_miner.network;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

/**
 * 子模式 ordinal 单 int wire framing 与边界解码回归。
 *
 * <p>framing 由真实 round-trip 守（写 4 字节、读回后必须恰好读完 4 字节），越界回退语义由
 * {@link PacketChainSubModeSwitch#resolveSubMode(int)} 按值守——两者都不再读源码文本比对。</p>
 */
public class PacketChainSubModeSwitchProtocolTest {

    @Test
    public void allLegacyAndAppendedOrdinalsRoundTripAsExactlyFourBytes() {
        for (ChainSubMode mode : ChainSubMode.values()) {
            PacketChainSubModeSwitch source = new PacketChainSubModeSwitch(mode);
            ByteBuf buffer = Unpooled.buffer(4);
            source.toBytes(buffer);

            Assert.assertEquals(mode.name(), 4, buffer.readableBytes());
            PacketChainSubModeSwitch decoded = new PacketChainSubModeSwitch();
            decoded.fromBytes(buffer);
            Assert.assertEquals(mode.name() + " 的 fromBytes 必须恰好消费 4 字节 framing",
                    0, buffer.readableBytes());
            Assert.assertEquals(mode.name(), mode.ordinal(), decoded.subModeOrdinal);
            Assert.assertSame(mode.name(), mode, ChainSubMode.values()[decoded.subModeOrdinal]);
        }
    }

    @Test
    public void packetKeepsSingleIntAndBoundsCheckedUnknownOrdinalFallback() {
        ChainSubMode[] values = ChainSubMode.values();
        for (int ordinal = 0; ordinal < values.length; ordinal++) {
            Assert.assertSame("合法 ordinal 必须命中对应枚举: " + ordinal,
                    values[ordinal], PacketChainSubModeSwitch.resolveSubMode(ordinal));
        }
        Assert.assertNull("负 ordinal 必须回退 null", PacketChainSubModeSwitch.resolveSubMode(-1));
        Assert.assertNull("等于枚举长度的越界 ordinal 必须回退 null",
                PacketChainSubModeSwitch.resolveSubMode(values.length));
        Assert.assertNull("Integer.MIN_VALUE 必须回退 null",
                PacketChainSubModeSwitch.resolveSubMode(Integer.MIN_VALUE));
        Assert.assertNull("Integer.MAX_VALUE 必须回退 null",
                PacketChainSubModeSwitch.resolveSubMode(Integer.MAX_VALUE));
    }

}
