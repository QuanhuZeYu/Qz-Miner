package club.heiqi.qz_miner.network;

import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.chain.state.TargetPolicyRoundAnchor;
import club.heiqi.qz_miner.chain.selection.CuboidBounds;
import club.heiqi.qz_miner.objectrule.TargetPolicySnapshot;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.IMessageHandler;
import cpw.mods.fml.common.network.simpleimpl.MessageContext;
import io.netty.buffer.ByteBuf;

/** 轮次只传冻结规则的引用与原种子，不重发完整规则。 */
public final class PacketTargetPolicyRoundBinding implements IMessage {
    public static final int ANCHOR_BASE_BYTES = 41;
    public static final int ANCHOR_MAX_BYTES = ANCHOR_BASE_BYTES + 28;
    public static final int MAX_PAYLOAD_BYTES = 44 + 2 * TargetRulesWireCodec.MAX_STRING_BYTES + ANCHOR_MAX_BYTES;
    public int generation;
    public long serverRoundId;
    public long serverRevision;
    public long playerRevision;
    public String mode;
    public String seedRegistry;
    public int seedMetadata;
    public TargetPolicyRoundAnchor anchor;
    public boolean valid;

    public PacketTargetPolicyRoundBinding() {}

    PacketTargetPolicyRoundBinding(int generation, long serverRoundId, TargetPolicySnapshot snapshot,
            TargetPolicyRoundAnchor anchor) {
        if (anchor == null) {
            throw new IllegalArgumentException("轮次绑定缺少空间锚点");
        }
        this.generation = generation;
        this.serverRoundId = serverRoundId;
        this.serverRevision = snapshot.policy().serverRevision();
        this.playerRevision = snapshot.policy().playerRevision();
        this.mode = snapshot.subMode().getRuleId();
        this.seedRegistry = snapshot.seedRegistry() == null ? "" : snapshot.seedRegistry();
        this.seedMetadata = snapshot.seedMetadata();
        this.anchor = anchor;
        this.valid = true;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        valid = false;
        if (buf.readableBytes() > MAX_PAYLOAD_BYTES || buf.readableBytes() < 44 + ANCHOR_BASE_BYTES) {
            return;
        }
        try {
            int protocol = buf.readInt();
            generation = buf.readInt();
            serverRoundId = buf.readLong();
            serverRevision = buf.readLong();
            playerRevision = buf.readLong();
            mode = TargetRulesWireCodec.readString(buf);
            seedRegistry = TargetRulesWireCodec.readString(buf);
            seedMetadata = buf.readInt();
            anchor = readAnchor(buf);
            valid = !buf.isReadable() && protocol == TargetRulesWireCodec.PROTOCOL_VERSION
                    && generation >= 0 && serverRoundId >= 0L && serverRevision >= 0L
                    && playerRevision >= 0L && seedMetadata >= 0;
        } catch (IllegalArgumentException failure) {
            valid = false;
        } catch (IndexOutOfBoundsException failure) {
            valid = false;
        }
    }

    @Override
    public void toBytes(ByteBuf buf) {
        if (!valid) {
            throw new IllegalArgumentException("轮次规则绑定非法");
        }
        buf.writeInt(TargetRulesWireCodec.PROTOCOL_VERSION);
        buf.writeInt(generation);
        buf.writeLong(serverRoundId);
        buf.writeLong(serverRevision);
        buf.writeLong(playerRevision);
        TargetRulesWireCodec.writeString(buf, mode);
        TargetRulesWireCodec.writeString(buf, seedRegistry);
        buf.writeInt(seedMetadata);
        writeAnchor(buf, anchor);
    }

    private static TargetPolicyRoundAnchor readAnchor(ByteBuf buf) {
        int dimension = buf.readInt();
        int x = buf.readInt();
        int y = buf.readInt();
        int z = buf.readInt();
        int face = buf.readInt();
        float hitX = buf.readFloat();
        float hitY = buf.readFloat();
        float hitZ = buf.readFloat();
        int radius = buf.readInt();
        int maxBlocks = buf.readInt();
        int hasBounds = buf.readUnsignedByte();
        if (hasBounds > 1) {
            throw new IllegalArgumentException("轮次选区标记非法");
        }
        CuboidBounds bounds = null;
        if (hasBounds == 1) {
            int boundsDimension = buf.readInt();
            int minX = buf.readInt();
            int minY = buf.readInt();
            int minZ = buf.readInt();
            int maxX = buf.readInt();
            int maxY = buf.readInt();
            int maxZ = buf.readInt();
            if (minX > maxX || minY > maxY || minZ > maxZ) {
                throw new IllegalArgumentException("轮次选区边界未归一化");
            }
            bounds = CuboidBounds.between(boundsDimension, minX, minY, minZ, maxX, maxY, maxZ);
        }
        return new TargetPolicyRoundAnchor(dimension, x, y, z, face, hitX, hitY, hitZ, radius, maxBlocks, bounds);
    }

    private static void writeAnchor(ByteBuf buf, TargetPolicyRoundAnchor anchor) {
        buf.writeInt(anchor.getDimensionId());
        buf.writeInt(anchor.getOriginX());
        buf.writeInt(anchor.getOriginY());
        buf.writeInt(anchor.getOriginZ());
        buf.writeInt(anchor.getInteractFace());
        buf.writeFloat(anchor.getInteractHitX());
        buf.writeFloat(anchor.getInteractHitY());
        buf.writeFloat(anchor.getInteractHitZ());
        buf.writeInt(anchor.getRequestedChainRadius());
        buf.writeInt(anchor.getRequestedChainMaxBlocks());
        CuboidBounds bounds = anchor.getCuboidBounds();
        buf.writeByte(bounds == null ? 0 : 1);
        if (bounds != null) {
            buf.writeInt(bounds.getDimensionId());
            buf.writeInt(bounds.getMinX());
            buf.writeInt(bounds.getMinY());
            buf.writeInt(bounds.getMinZ());
            buf.writeInt(bounds.getMaxX());
            buf.writeInt(bounds.getMaxY());
            buf.writeInt(bounds.getMaxZ());
        }
    }

    public static final class Handler implements IMessageHandler<PacketTargetPolicyRoundBinding, IMessage> {
        @Override
        public IMessage onMessage(PacketTargetPolicyRoundBinding message, MessageContext ctx) {
            MyMod.proxy.handleClientTargetPolicyRoundBinding(message, ctx.netHandler);
            return null;
        }
    }
}
