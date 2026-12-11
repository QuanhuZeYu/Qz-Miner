package club.heiqi.qz_miner.network;

import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.IMessageHandler;
import cpw.mods.fml.common.network.simpleimpl.MessageContext;
import io.netty.buffer.ByteBuf;

/** 逻辑规则文档的单片纯值；每片含 discriminator 后仍低于原生 C2S 上限。 */
public final class PacketTargetRulesRequest implements IMessage {
    int protocol;
    long revision;
    int totalBytes;
    int index;
    int count;
    int checksum;
    byte[] data;
    boolean valid;

    public PacketTargetRulesRequest() {}

    PacketTargetRulesRequest(long revision, int totalBytes, int index, int count, int checksum, byte[] data) {
        this.protocol = TargetRulesWireCodec.PROTOCOL_VERSION;
        this.revision = revision;
        this.totalBytes = totalBytes;
        this.index = index;
        this.count = count;
        this.checksum = checksum;
        this.data = data.clone();
        this.valid = true;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        valid = false;
        if (buf.readableBytes() < TargetRulesWireCodec.FRAGMENT_HEADER_BYTES
                || buf.readableBytes() > TargetRulesWireCodec.FRAGMENT_HEADER_BYTES
                    + TargetRulesWireCodec.FRAGMENT_DATA_MAX_BYTES) {
            return;
        }
        try {
            protocol = buf.readInt();
            revision = buf.readLong();
            totalBytes = buf.readInt();
            index = buf.readInt();
            count = buf.readInt();
            int length = buf.readInt();
            checksum = buf.readInt();
            int expectedCount = (totalBytes + TargetRulesWireCodec.FRAGMENT_DATA_MAX_BYTES - 1)
                    / TargetRulesWireCodec.FRAGMENT_DATA_MAX_BYTES;
            if (protocol != TargetRulesWireCodec.PROTOCOL_VERSION || revision < 0L
                    || totalBytes <= 0 || totalBytes > TargetRulesWireCodec.LOGICAL_MAX_BYTES
                    || count != expectedCount || index < 0 || index >= count
                    || length <= 0 || length > TargetRulesWireCodec.FRAGMENT_DATA_MAX_BYTES
                    || length != Math.min(TargetRulesWireCodec.FRAGMENT_DATA_MAX_BYTES,
                        totalBytes - index * TargetRulesWireCodec.FRAGMENT_DATA_MAX_BYTES)
                    || buf.readableBytes() != length) {
                return;
            }
            data = new byte[length];
            buf.readBytes(data);
            valid = true;
        } catch (IndexOutOfBoundsException failure) {
            valid = false;
        }
    }

    @Override
    public void toBytes(ByteBuf buf) {
        if (!valid || data == null) {
            throw new IllegalArgumentException("规则分片非法");
        }
        buf.writeInt(protocol);
        buf.writeLong(revision);
        buf.writeInt(totalBytes);
        buf.writeInt(index);
        buf.writeInt(count);
        buf.writeInt(data.length);
        buf.writeInt(checksum);
        buf.writeBytes(data);
    }

    public static final class Handler implements IMessageHandler<PacketTargetRulesRequest, IMessage> {
        @Override
        public IMessage onMessage(PacketTargetRulesRequest message, MessageContext ctx) {
            if (BusinessNetworkGate.allows(ctx.netHandler)) {
                TargetRulesRequestAssembler.accept(ctx.getServerHandler().playerEntity, message);
            }
            return null;
        }
    }
}
