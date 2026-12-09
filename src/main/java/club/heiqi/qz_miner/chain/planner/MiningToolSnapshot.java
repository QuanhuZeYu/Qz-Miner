package club.heiqi.qz_miner.chain.planner;

import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.toolswap.MiningToolPolicy;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;

/** 动作窗口冻结的工具授权与只读能力；真实工具实例只留在服务端库存事务中。 */
public final class MiningToolSnapshot {

    private final long authorizationId;
    private final MiningToolPolicy policy;
    private final PlanningToolCapabilitySnapshot capabilities;

    private MiningToolSnapshot(long authorizationId, MiningToolPolicy policy,
            PlanningToolCapabilitySnapshot capabilities) {
        this.authorizationId = authorizationId;
        this.policy = policy;
        this.capabilities = capabilities;
    }

    /** 必须在原版首块消耗工具之前由服务端主线程调用。 */
    public static MiningToolSnapshot capture(EntityPlayerMP player, MiningToolPolicy acceptedPolicy, long tick) {
        if (player == null || MyMod.autoToolSwapServerBatchService == null) {
            return null;
        }
        MiningToolPolicy policy = normalize(acceptedPolicy);
        long id = MyMod.autoToolSwapServerBatchService.captureAuthorization(player, policy, tick);
        if (id <= 0L) {
            return null;
        }
        return new MiningToolSnapshot(id, policy, PlanningToolCapabilitySnapshot.capture(
                player, java.util.Collections.emptyList(), policy));
    }

    /** 预览只使用服务端已确认的策略，不创建库存事务或服务端授权。 */
    public static MiningToolSnapshot preview(EntityPlayer player, MiningToolPolicy acceptedPolicy) {
        MiningToolPolicy policy = normalize(acceptedPolicy);
        return new MiningToolSnapshot(0L, policy, PlanningToolCapabilitySnapshot.capture(
                player, java.util.Collections.emptyList(), policy));
    }

    private static MiningToolPolicy normalize(MiningToolPolicy policy) {
        return policy == null ? MiningToolPolicy.heldOnly() : policy;
    }

    public long getAuthorizationId() {
        return authorizationId;
    }

    public MiningToolPolicy getPolicy() {
        return policy;
    }

    public PlanningToolCapabilitySnapshot getCapabilities() {
        return capabilities;
    }
}
