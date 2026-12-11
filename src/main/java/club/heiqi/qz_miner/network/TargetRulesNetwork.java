package club.heiqi.qz_miner.network;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.CRC32;

import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.chain.state.ChainPlayerState;
import club.heiqi.qz_miner.chain.state.ChainRequest;
import club.heiqi.qz_miner.chain.state.TargetPolicyRoundAnchor;
import club.heiqi.qz_miner.config.CommittedSnapshot;
import club.heiqi.qz_miner.objectrule.ObjectRuleSet;
import club.heiqi.qz_miner.objectrule.TargetPolicy;
import club.heiqi.qz_miner.objectrule.TargetPolicySnapshot;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.INetHandler;

/** 既有配置事务之后的主线程规则发布及确认，不拥有第二份持久化权威。 */
public final class TargetRulesNetwork {
    private static final int UPLOAD = 0;
    private static final int RESYNC = 1;
    private static final Map<UUID, EndpointState> ENDPOINTS = new HashMap<UUID, EndpointState>();
    private static CommittedSnapshot appliedCommitted;
    private static ObjectRuleSet serverRules = ObjectRuleSet.EMPTY;
    private static long serverRevision;

    private TargetRulesNetwork() {}

    public static void serverStarting(CommittedSnapshot committed) {
        clearServer();
        publishServerPolicy(committed);
    }

    public static void clearServer() {
        ENDPOINTS.clear();
        appliedCommitted = null;
        serverRules = ObjectRuleSet.EMPTY;
        serverRevision = 0L;
        TargetRulesRequestAssembler.clear();
    }

    /** 只接受已应用事务令牌；无关配置变更不更新规则代际或重发正文。 */
    public static void publishServerPolicy(CommittedSnapshot committed) {
        if (committed == null || (appliedCommitted != null && committed.epoch <= appliedCommitted.epoch)) {
            return;
        }
        boolean changed = appliedCommitted == null
                || !serverRules.toConfig().equals(committed.snapshot.serverObjectRules().toConfig());
        appliedCommitted = committed;
        if (!changed) {
            return;
        }
        serverRules = committed.snapshot.serverObjectRules();
        serverRevision = committed.epoch;
        if (MyMod.chainStateService == null) {
            return;
        }
        for (ChainPlayerState state : MyMod.chainStateService.getPlayerStates()) {
            TargetPolicy previous = state.getTargetPolicy();
            state.setTargetPolicy(TargetPolicy.of(serverRevision, previous.playerRevision(),
                    serverRules, previous.playerRules()), state.hasAcceptedTargetRules());
            EntityPlayer player = MyMod.playerManager == null ? null
                    : MyMod.playerManager.getPlayer(state.getPlayerUUID());
            if (player instanceof EntityPlayerMP && state.hasAcceptedTargetRules()) {
                sendSync((EntityPlayerMP) player, PacketTargetRulesSync.PUSH, -1L, true, -1, null);
            }
        }
    }

    static void consume(EntityPlayerMP player, long revision, byte[] document) {
        if (appliedCommitted == null || MyMod.chainStateService == null) {
            return;
        }
        ByteBuf in = Unpooled.wrappedBuffer(document);
        try {
            int kind = in.readInt();
            if (in.readLong() != revision) {
                throw new IllegalArgumentException("规则分片与文档revision不一致");
            }
            if (kind == RESYNC) {
                int generation = in.readInt();
                if (in.isReadable()) {
                    throw new IllegalArgumentException("重同步文档存在尾随内容");
                }
                EndpointState endpoint = endpoint(player);
                if (endpoint.binding != null && endpoint.anchor != null && endpoint.generation == generation) {
                    sendStoredRoundBinding(player, endpoint);
                    sendSync(player, PacketTargetRulesSync.BOUND, -1L, true, generation, endpoint.binding.policy());
                }
                sendSync(player, PacketTargetRulesSync.PUSH, -1L, true, -1, null);
                return;
            }
            if (kind != UPLOAD) {
                throw new IllegalArgumentException("未知规则请求类型");
            }
            ObjectRuleSet rules = TargetRulesWireCodec.decodeRuleSection(TargetRulesWireCodec.readSection(in), false);
            if (in.isReadable()) {
                throw new IllegalArgumentException("规则文档存在尾随内容");
            }
            endpoint(player);
            ChainPlayerState state = MyMod.chainStateService.getOrCreatePlayerState(player.getUniqueID());
            TargetPolicy previous = state.getTargetPolicy();
            if (state.hasAcceptedTargetRules() && (revision < previous.playerRevision()
                    || (revision == previous.playerRevision()
                        && !rules.toConfig().equals(previous.playerRules().toConfig())))) {
                sendSync(player, PacketTargetRulesSync.ACK, revision, false, -1, null);
                return;
            }
            state.setTargetPolicy(TargetPolicy.of(serverRevision, revision, serverRules, rules), true);
            sendSync(player, PacketTargetRulesSync.ACK, revision, true, -1, null);
        } catch (IllegalArgumentException failure) {
            sendSync(player, PacketTargetRulesSync.ACK, revision, false, -1, null);
        } catch (IndexOutOfBoundsException failure) {
            sendSync(player, PacketTargetRulesSync.ACK, revision, false, -1, null);
        } finally {
            in.release();
        }
    }

    public static void sendPlayerRules(CommittedSnapshot committed) {
        if (committed == null) {
            return;
        }
        ByteBuf out = Unpooled.buffer(256, TargetRulesWireCodec.LOGICAL_MAX_BYTES);
        try {
            out.writeInt(UPLOAD);
            out.writeLong(committed.epoch);
            TargetRulesWireCodec.writeSection(out, committed.snapshot.playerObjectRules());
            sendDocument(committed.epoch, out);
        } finally {
            out.release();
        }
    }

    public static void requestResync(int generation) {
        if (MyMod.networkMain != null && MyMod.proxy.isBusinessNetworkReady()) {
            MyMod.networkMain.network.sendToServer(new PacketTargetPolicyResyncRequest(generation));
        }
    }

    private static void sendDocument(long revision, ByteBuf source) {
        if (MyMod.networkMain == null || !MyMod.proxy.isBusinessNetworkReady()) {
            return;
        }
        byte[] bytes = new byte[source.readableBytes()];
        source.readBytes(bytes);
        CRC32 crc = new CRC32();
        crc.update(bytes);
        int count = (bytes.length + TargetRulesWireCodec.FRAGMENT_DATA_MAX_BYTES - 1)
                / TargetRulesWireCodec.FRAGMENT_DATA_MAX_BYTES;
        for (int i = 0; i < count; i++) {
            int offset = i * TargetRulesWireCodec.FRAGMENT_DATA_MAX_BYTES;
            byte[] data = Arrays.copyOfRange(bytes, offset,
                    Math.min(bytes.length, offset + TargetRulesWireCodec.FRAGMENT_DATA_MAX_BYTES));
            MyMod.networkMain.network.sendToServer(new PacketTargetRulesRequest(
                    revision, bytes.length, i, count, (int) crc.getValue(), data));
        }
    }

    /** 调用方已经登记规划context；只读同一个请求快照，不从当前配置重组。 */
    public static void sendRoundBinding(EntityPlayerMP player, int generation, long serverRoundId,
            ChainRequest request, int dimensionId) {
        if (player == null || request == null || request.getTargetPolicy().subMode() == null
                || MyMod.playerManager == null || MyMod.playerManager.getPlayer(player.getUniqueID()) != player) {
            return;
        }
        try {
            TargetPolicyRoundAnchor anchor = TargetPolicyRoundAnchor.fromRequest(dimensionId, request);
            EndpointState endpoint = endpoint(player);
            endpoint.binding = request.getTargetPolicy();
            endpoint.anchor = anchor;
            endpoint.generation = generation;
            endpoint.serverRoundId = serverRoundId;
            sendStoredRoundBinding(player, endpoint);
        } catch (RuntimeException failure) {
            MyMod.LOG.warn("[TargetRules] 轮次空间绑定捕获失败，不用当前全局补造", failure);
        } catch (LinkageError failure) {
            MyMod.LOG.warn("[TargetRules] 轮次空间绑定不可用，规划仍由原context收口", failure);
        }
    }

    /** 补发只消费该轮已保存的策略与锚点，不持有或回读旧请求的世界对象。 */
    private static void sendStoredRoundBinding(EntityPlayerMP player, EndpointState endpoint) {
        if (MyMod.networkMain == null || !BusinessNetworkGate.allows(player.playerNetServerHandler)
                || endpoint.binding == null || endpoint.anchor == null) {
            return;
        }
        try {
            MyMod.networkMain.network.sendTo(new PacketTargetPolicyRoundBinding(endpoint.generation,
                    endpoint.serverRoundId, endpoint.binding, endpoint.anchor), player);
        } catch (RuntimeException failure) {
            MyMod.LOG.warn("[TargetRules] 轮次绑定发送失败，保留冻结事实供补同步", failure);
        } catch (LinkageError failure) {
            MyMod.LOG.warn("[TargetRules] 轮次绑定传输不可用，规划仍由原context收口", failure);
        }
    }

    private static void sendSync(EntityPlayerMP player, int kind, long requestedRevision, boolean accepted,
            int generation, TargetPolicy bound) {
        if (MyMod.networkMain == null || MyMod.chainStateService == null
                || !BusinessNetworkGate.allows(player.playerNetServerHandler)) {
            return;
        }
        EndpointState endpoint = endpoint(player);
        ChainPlayerState state = MyMod.chainStateService.getOrCreatePlayerState(player.getUniqueID());
        TargetPolicy policy = bound == null ? state.getTargetPolicy() : bound;
        if (bound == null && !state.hasAcceptedTargetRules()) {
            policy = TargetPolicy.of(serverRevision, 0L, serverRules, ObjectRuleSet.EMPTY);
        }
        try {
            MyMod.networkMain.network.sendTo(new PacketTargetRulesSync(kind, ++endpoint.sequence,
                    requestedRevision, accepted, state.hasAcceptedTargetRules(), generation, policy), player);
        } catch (RuntimeException failure) {
            MyMod.LOG.warn("[TargetRules] 确认发送失败，保留已接受策略", failure);
        } catch (LinkageError failure) {
            MyMod.LOG.warn("[TargetRules] 确认传输不可用，保留已接受策略", failure);
        }
    }

    private static EndpointState endpoint(EntityPlayerMP player) {
        UUID uuid = player.getUniqueID();
        EndpointState state = ENDPOINTS.get(uuid);
        if (state == null || state.handler.get() != player.playerNetServerHandler) {
            state = new EndpointState(player.playerNetServerHandler);
            ENDPOINTS.put(uuid, state);
            if (MyMod.chainStateService != null) {
                MyMod.chainStateService.getOrCreatePlayerState(uuid).clearTargetRules();
            }
        }
        return state;
    }

    public static void clearPlayer(UUID uuid) {
        ENDPOINTS.remove(uuid);
    }

    public static void clearRoundBinding(UUID uuid) {
        EndpointState state = ENDPOINTS.get(uuid);
        if (state != null) {
            state.binding = null;
            state.anchor = null;
            state.generation = -1;
            state.serverRoundId = 0L;
        }
    }

    private static final class EndpointState {
        final WeakReference<INetHandler> handler;
        long sequence;
        TargetPolicySnapshot binding;
        TargetPolicyRoundAnchor anchor;
        int generation = -1;
        long serverRoundId;

        EndpointState(INetHandler handler) {
            this.handler = new WeakReference<INetHandler>(handler);
        }
    }
}
