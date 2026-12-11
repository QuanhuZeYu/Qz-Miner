package club.heiqi.qz_miner.network;

import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.objectrule.TargetPolicy;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.IMessageHandler;
import cpw.mods.fml.common.network.simpleimpl.MessageContext;
import io.netty.buffer.ByteBuf;

/** 真实完整 S2C：服务器约束与已接受个人规则来自同一次主线程捕获。 */
public final class PacketTargetRulesSync implements IMessage {
    public static final int ACK = 0;
    public static final int PUSH = 1;
    public static final int BOUND = 2;
    public int protocol;
    public int kind;
    public long sequence;
    public long requestedRevision;
    public long serverRevision;
    public long playerRevision;
    public boolean accepted;
    public boolean hasAccepted;
    public int generation;
    public byte[] serverRules;
    public byte[] playerRules;
    public boolean valid;

    public PacketTargetRulesSync() {}

    PacketTargetRulesSync(int kind, long sequence, long requestedRevision, boolean accepted,
            boolean hasAccepted, int generation, TargetPolicy policy) {
        this.protocol = TargetRulesWireCodec.PROTOCOL_VERSION;
        this.kind = kind;
        this.sequence = sequence;
        this.requestedRevision = requestedRevision;
        this.accepted = accepted;
        this.hasAccepted = hasAccepted;
        this.generation = generation;
        this.serverRevision = policy.serverRevision();
        this.playerRevision = policy.playerRevision();
        this.serverRules = TargetRulesWireCodec.encodeRuleSection(policy.serverRules());
        this.playerRules = TargetRulesWireCodec.encodeRuleSection(policy.playerRules());
        this.valid = true;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        valid = false;
        if (buf.readableBytes() > TargetRulesWireCodec.LOGICAL_MAX_BYTES) {
            return;
        }
        try {
            protocol = buf.readInt();
            kind = buf.readInt();
            sequence = buf.readLong();
            requestedRevision = buf.readLong();
            serverRevision = buf.readLong();
            playerRevision = buf.readLong();
            int acceptedByte = buf.readUnsignedByte();
            int hasAcceptedByte = buf.readUnsignedByte();
            generation = buf.readInt();
            serverRules = TargetRulesWireCodec.readSection(buf);
            playerRules = TargetRulesWireCodec.readSection(buf);
            valid = !buf.isReadable() && protocol == TargetRulesWireCodec.PROTOCOL_VERSION
                    && kind >= ACK && kind <= BOUND && sequence >= 0L && requestedRevision >= -1L
                    && serverRevision >= 0L && playerRevision >= 0L
                    && acceptedByte <= 1 && hasAcceptedByte <= 1
                    && (kind != BOUND || generation >= 0);
            accepted = acceptedByte == 1;
            hasAccepted = hasAcceptedByte == 1;
        } catch (IllegalArgumentException failure) {
            valid = false;
        } catch (IndexOutOfBoundsException failure) {
            valid = false;
        }
    }

    @Override
    public void toBytes(ByteBuf buf) {
        if (!valid) {
            throw new IllegalArgumentException("规则同步非法");
        }
        int start = buf.writerIndex();
        buf.writeInt(protocol);
        buf.writeInt(kind);
        buf.writeLong(sequence);
        buf.writeLong(requestedRevision);
        buf.writeLong(serverRevision);
        buf.writeLong(playerRevision);
        buf.writeByte(accepted ? 1 : 0);
        buf.writeByte(hasAccepted ? 1 : 0);
        buf.writeInt(generation);
        buf.writeInt(serverRules.length);
        buf.writeBytes(serverRules);
        buf.writeInt(playerRules.length);
        buf.writeBytes(playerRules);
        if (buf.writerIndex() - start > TargetRulesWireCodec.LOGICAL_MAX_BYTES) {
            throw new IllegalArgumentException("规则同步文档超限");
        }
    }

    public static final class Handler implements IMessageHandler<PacketTargetRulesSync, IMessage> {
        @Override
        public IMessage onMessage(PacketTargetRulesSync message, MessageContext ctx) {
            MyMod.proxy.handleClientTargetRulesSync(message, ctx.netHandler);
            return null;
        }
    }
}
