package club.heiqi.qz_miner.chain;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/** 挖掘与掉落各自保留上次服务的玩家，在本轮候选中从其后继开始。 */
public final class ChainPlayerOrder {

    private ChainPlayerOrder() {
    }

    /** 仅重排调用者持有的候选列表，不保留跨 tick 的会话或玩家引用。 */
    public static <T> void startAfter(List<T> candidates, Function<T, UUID> playerId, UUID previous) {
        if (candidates.size() < 2) {
            return;
        }
        candidates.sort(Comparator.comparing(playerId));
        if (previous == null) {
            return;
        }
        int split = 0;
        while (split < candidates.size() && playerId.apply(candidates.get(split)).compareTo(previous) <= 0) {
            split++;
        }
        if (split > 0 && split < candidates.size()) {
            Collections.rotate(candidates, -split);
        }
    }
}
