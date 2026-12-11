package club.heiqi.qz_miner.network;

import java.util.Arrays;
import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetworkManager;

/** 只组装有界 raw；不在 Netty 线程解析规则、读取权限或发布玩家策略。 */
final class TargetRulesRequestAssembler {
    private static final int MAX_CONNECTIONS = 256;
    private static final long TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(30L);
    private static final Map<NetworkManager, Assembly> PENDING = new WeakHashMap<NetworkManager, Assembly>();
    private static final Map<NetworkManager, Long> LATEST = new WeakHashMap<NetworkManager, Long>();

    private TargetRulesRequestAssembler() {}

    static void accept(EntityPlayerMP player, PacketTargetRulesRequest part) {
        if (player == null || player.playerNetServerHandler == null) {
            return;
        }
        NetworkManager manager = player.playerNetServerHandler.netManager;
        byte[] complete = null;
        synchronized (TargetRulesRequestAssembler.class) {
            expireLocked(System.nanoTime());
            Assembly current = PENDING.get(manager);
            if (part == null || !part.valid) {
                PENDING.remove(manager);
                if (current != null) {
                    reject(player, current.revision);
                }
                return;
            }
            Long latest = LATEST.get(manager);
            if (latest != null && part.revision < latest.longValue()) {
                return;
            }
            LATEST.put(manager, Long.valueOf(part.revision));
            if (current != null && part.revision < current.revision) {
                return;
            }
            if (current == null || part.revision > current.revision) {
                if (current == null && PENDING.size() >= MAX_CONNECTIONS) {
                    reject(player, part.revision);
                    return;
                }
                current = new Assembly(player, part);
                PENDING.put(manager, current);
            }
            if (current.totalBytes != part.totalBytes || current.checksum != part.checksum
                    || current.parts.length != part.count) {
                PENDING.remove(manager);
                reject(player, part.revision);
                return;
            }
            byte[] previous = current.parts[part.index];
            if (previous != null) {
                if (!Arrays.equals(previous, part.data)) {
                    PENDING.remove(manager);
                    reject(player, part.revision);
                }
                return;
            }
            current.parts[part.index] = part.data;
            current.received++;
            if (current.received == current.parts.length) {
                PENDING.remove(manager);
                complete = new byte[current.totalBytes];
                int offset = 0;
                for (byte[] data : current.parts) {
                    System.arraycopy(data, 0, complete, offset, data.length);
                    offset += data.length;
                }
                CRC32 crc = new CRC32();
                crc.update(complete);
                if ((int) crc.getValue() != current.checksum) {
                    complete = null;
                    reject(player, part.revision);
                }
            }
        }
        if (complete != null) {
            ServerTargetRulesRequestDispatch.submit(player, part.revision, complete);
        }
    }

    static synchronized void remove(NetworkManager manager) {
        PENDING.remove(manager);
        LATEST.remove(manager);
    }

    static synchronized void clear() {
        PENDING.clear();
        LATEST.clear();
    }

    static synchronized void expire() {
        expireLocked(System.nanoTime());
    }

    private static void expireLocked(long now) {
        Iterator<Assembly> iterator = PENDING.values().iterator();
        while (iterator.hasNext()) {
            Assembly current = iterator.next();
            if (now - current.startedNanos >= TIMEOUT_NANOS) {
                iterator.remove();
                reject(current.endpoint.get(), current.revision);
            }
        }
    }

    private static void reject(EntityPlayerMP player, long revision) {
        if (player != null) {
            ServerTargetRulesRequestDispatch.submit(player, revision, new byte[0]);
        }
    }

    private static final class Assembly {
        final long revision;
        final int totalBytes;
        final int checksum;
        final byte[][] parts;
        final long startedNanos = System.nanoTime();
        final WeakReference<EntityPlayerMP> endpoint;
        int received;

        Assembly(EntityPlayerMP player, PacketTargetRulesRequest part) {
            endpoint = new WeakReference<EntityPlayerMP>(player);
            revision = part.revision;
            totalBytes = part.totalBytes;
            checksum = part.checksum;
            parts = new byte[part.count][];
        }
    }
}
