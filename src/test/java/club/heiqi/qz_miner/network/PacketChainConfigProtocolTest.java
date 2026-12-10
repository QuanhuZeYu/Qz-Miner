package club.heiqi.qz_miner.network;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.chain.planner.TunnelDirectionSource;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

/** 5.6/v3 默认仅手持帧、旧帧读取与非法 framing。 */
public class PacketChainConfigProtocolTest {

    @Test
    public void c2sV3WithEmptyPoolIsThirtyTwoBytesAndKeepsLegacyPrefix() {
        PacketChainConfigRequest packet = new PacketChainConfigRequest(12, 345, TunnelDirectionSource.HIT_FACE);
        ByteBuf bytes = Unpooled.buffer();
        packet.toBytes(bytes);
        Assert.assertEquals(32, bytes.readableBytes());
        Assert.assertEquals(12, bytes.readInt());
        Assert.assertEquals(345, bytes.readInt());
        Assert.assertEquals(3, bytes.readInt());
        Assert.assertEquals(TunnelDirectionSource.HIT_FACE.wireCode(), bytes.readInt());
        Assert.assertEquals(0L, bytes.readLong());
        Assert.assertEquals(0, bytes.readInt());
        Assert.assertEquals(0, bytes.readInt());
        Assert.assertEquals(0, bytes.readableBytes());
    }

    @Test
    public void oldClientToNewServerDecodesEightBytesAsLook() {
        ByteBuf legacy = Unpooled.buffer();
        legacy.writeInt(7).writeInt(99);
        PacketChainConfigRequest decoded = new PacketChainConfigRequest();
        decoded.fromBytes(legacy);
        Assert.assertTrue(decoded.rawValid);
        Assert.assertEquals(PacketChainConfigRequest.LEGACY_PROTOCOL_VERSION, decoded.protocolVersion);
        Assert.assertEquals(TunnelDirectionSource.LOOK_DIRECTION.wireCode(), decoded.tunnelDirectionCode);
    }

    @Test
    public void s2cV3WithEmptyPoolIsThirtySixBytesAndKeepsLegacyPrefix() {
        PacketChainConfigSync packet = new PacketChainConfigSync(12, 345, 67, TunnelDirectionSource.HIT_FACE);
        ByteBuf bytes = Unpooled.buffer();
        packet.toBytes(bytes);
        Assert.assertEquals(36, bytes.readableBytes());
        Assert.assertEquals(12, bytes.readInt());
        Assert.assertEquals(345, bytes.readInt());
        Assert.assertEquals(67, bytes.readInt());
        Assert.assertEquals(3, bytes.readInt());
        Assert.assertEquals(TunnelDirectionSource.HIT_FACE.wireCode(), bytes.readInt());
        Assert.assertEquals(0L, bytes.readLong());
        Assert.assertEquals(0, bytes.readInt());
        Assert.assertEquals(0, bytes.readInt());
        Assert.assertEquals(0, bytes.readableBytes());
    }

    @Test
    public void oldServerToNewClientDecodesTwelveBytesAsLook() {
        ByteBuf legacy = Unpooled.buffer();
        legacy.writeInt(7).writeInt(99).writeInt(3);
        PacketChainConfigSync decoded = new PacketChainConfigSync();
        decoded.fromBytes(legacy);
        Assert.assertTrue(decoded.rawValid);
        Assert.assertEquals(PacketChainConfigSync.LEGACY_PROTOCOL_VERSION, decoded.protocolVersion);
        Assert.assertEquals(TunnelDirectionSource.LOOK_DIRECTION.wireCode(), decoded.tunnelDirectionCode);
    }

    @Test
    public void c2sRejectsTruncatedIntermediateAndTrailingLengthsWithoutThrowing() {
        ByteBuf fixture = Unpooled.buffer();
        fixture.writeInt(12).writeInt(345).writeInt(3).writeInt(1).writeLong(0L).writeInt(0).writeInt(0);
        for (int length : new int[] {0, 4, 7, 9, 12, 15, 17, 24, 31, 33}) {
            PacketChainConfigRequest decoded = new PacketChainConfigRequest();
            ByteBuf malformed = Unpooled.buffer(length);
            malformed.writeBytes(fixture, 0, Math.min(length, fixture.readableBytes()));
            if (length > fixture.readableBytes()) {
                malformed.writeZero(length - fixture.readableBytes());
            }
            decoded.fromBytes(malformed);
            Assert.assertFalse("length=" + length, decoded.rawValid);
        }
    }

    @Test
    public void s2cRejectsTruncatedIntermediateAndTrailingLengthsWithoutThrowing() {
        ByteBuf fixture = Unpooled.buffer();
        fixture.writeInt(12).writeInt(345).writeInt(67).writeInt(3).writeInt(1)
                .writeLong(0L).writeInt(0).writeInt(0);
        for (int length : new int[] {0, 4, 11, 13, 16, 19, 21, 28, 35, 37}) {
            PacketChainConfigSync decoded = new PacketChainConfigSync();
            ByteBuf malformed = Unpooled.buffer(length);
            malformed.writeBytes(fixture, 0, Math.min(length, fixture.readableBytes()));
            if (length > fixture.readableBytes()) {
                malformed.writeZero(length - fixture.readableBytes());
            }
            decoded.fromBytes(malformed);
            Assert.assertFalse("length=" + length, decoded.rawValid);
        }
    }
}
