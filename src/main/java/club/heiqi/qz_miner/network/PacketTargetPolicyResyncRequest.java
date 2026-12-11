package club.heiqi.qz_miner.network;

import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.IMessageHandler;
import cpw.mods.fml.common.network.simpleimpl.MessageContext;
import io.netty.buffer.ByteBuf;

/** 补同步不进入上传组装槽，避免新偏好上传阻止旧轮引用恢复。 */
public final class PacketTargetPolicyResyncRequest implements IMessage {
    private int generation;
    private boolean valid;

    public PacketTargetPolicyResyncRequest() {}

    PacketTargetPolicyResyncRequest(int generation) {
        this.generation = generation;
        this.valid = generation >= 0;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        valid = false;
        if (buf.readableBytes() != 8) {
            return;
        }
        int protocol = buf.readInt();
        generation = buf.readInt();
        valid = protocol == TargetRulesWireCodec.PROTOCOL_VERSION && generation >= 0;
    }

    @Override
    public void toBytes(ByteBuf buf) {
        if (!valid) {
            throw new IllegalArgumentException("规则补同步请求非法");
        }
        buf.writeInt(TargetRulesWireCodec.PROTOCOL_VERSION);
        buf.writeInt(generation);
    }

    public static final class Handler implements IMessageHandler<PacketTargetPolicyResyncRequest, IMessage> {
        @Override
        public IMessage onMessage(PacketTargetPolicyResyncRequest message, MessageContext ctx) {
            if (message != null && message.valid && BusinessNetworkGate.allows(ctx.netHandler)) {
                ServerTargetRulesRequestDispatch.submitResync(ctx.getServerHandler().playerEntity, message.generation);
            }
            return null;
        }
    }
}
