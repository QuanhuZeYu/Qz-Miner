package club.heiqi.qz_miner.network;

import java.lang.ref.WeakReference;
import java.util.UUID;

import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.thread.KeyedLatestTaskLane;
import club.heiqi.qz_miner.thread.ServerMainThreadDispatcher;
import net.minecraft.entity.player.EntityPlayerMP;

/** 完整 raw 文档才进入既有 keyed 泳道；主线程按真实 endpoint 再校验身份。 */
final class ServerTargetRulesRequestDispatch {
    private ServerTargetRulesRequestDispatch() {}

    static boolean submitResync(EntityPlayerMP player, int generation) {
        byte[] raw = java.nio.ByteBuffer.allocate(16).putInt(1).putLong(0L).putInt(generation).array();
        return submit(player, 0L, raw);
    }

    static boolean submit(EntityPlayerMP player, final long revision, final byte[] document) {
        final UUID uuid = player.getUniqueID();
        final WeakReference<EntityPlayerMP> endpoint = new WeakReference<EntityPlayerMP>(player);
        // 补同步与上传分槽，避免同revision的补同步覆盖尚未确认的上传。
        int kind = document.length >= 4 && document[0] == 0 && document[1] == 0
                && document[2] == 0 && document[3] == 1 ? 1 : 0;
        return ServerMainThreadDispatcher.tryRunLatest(new EndpointKey(uuid, player, kind), new Runnable() {
            @Override
            public void run() {
                EntityPlayerMP captured = endpoint.get();
                if (captured == null || MyMod.playerManager == null
                        || MyMod.playerManager.getPlayer(uuid) != captured
                        || !BusinessNetworkGate.allows(captured.playerNetServerHandler)) {
                    return;
                }
                TargetRulesNetwork.consume(captured, revision, document);
            }
        });
    }

    private static final class EndpointKey implements KeyedLatestTaskLane.StaleDetectableKey {
        private final UUID uuid;
        private final WeakReference<Object> endpoint;
        private final int identityHash;
        private final int kind;

        EndpointKey(UUID uuid, Object endpoint, int kind) {
            this.uuid = uuid;
            this.kind = kind;
            this.endpoint = new WeakReference<Object>(endpoint);
            identityHash = System.identityHashCode(endpoint);
        }

        @Override
        public boolean isStale() {
            return endpoint.get() == null;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof EndpointKey)) {
                return false;
            }
            EndpointKey key = (EndpointKey) other;
            Object value = endpoint.get();
            return value != null && value == key.endpoint.get() && uuid.equals(key.uuid) && kind == key.kind;
        }

        @Override
        public int hashCode() {
            return 31 * (31 * uuid.hashCode() + identityHash) + kind;
        }
    }
}
