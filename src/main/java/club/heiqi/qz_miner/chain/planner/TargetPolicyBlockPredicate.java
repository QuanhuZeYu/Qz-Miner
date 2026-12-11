package club.heiqi.qz_miner.chain.planner;

import club.heiqi.qz_miner.objectrule.TargetPolicySnapshot;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;

/** 单次请求冻结的目标规则；只按同一次读取中的 registry 与完整 metadata 判定。 */
public final class TargetPolicyBlockPredicate {

    private final TargetPolicySnapshot snapshot;
    private final boolean hasRules;

    public TargetPolicyBlockPredicate(TargetPolicySnapshot snapshot) {
        this.snapshot = snapshot == null ? TargetPolicySnapshot.EMPTY : snapshot;
        this.hasRules = !this.snapshot.policy().serverRules().rules().isEmpty()
                || !this.snapshot.policy().playerRules().rules().isEmpty();
    }

    boolean hasRules() {
        return hasRules;
    }

    public boolean matchesLinked(RuleReadContext.BlockRead read) {
        return hasIdentity(read) && snapshot.matchesLinked(registryName(read.block()), read.metadata());
    }

    public boolean isExcluded(RuleReadContext.BlockRead read) {
        return hasIdentity(read) && snapshot.isExcluded(registryName(read.block()), read.metadata());
    }

    /** 执行主线程逐目标读取当前身份，未知身份不取得执行授权。 */
    public static boolean allowsTarget(TargetPolicySnapshot snapshot, World world, ChainTarget target) {
        if (world == null || target == null) {
            return false;
        }
        try {
            if (!world.blockExists(target.getX(), target.getY(), target.getZ())) {
                return false;
            }
            RuleReadContext.BlockRead read = RuleReadContext.live(world).read(target);
            return hasIdentity(read) && (snapshot == null
                    || !snapshot.isExcluded(registryName(read.block()), read.metadata()));
        } catch (RuntimeException | LinkageError failure) {
            return false;
        }
    }

    private static boolean hasIdentity(RuleReadContext.BlockRead read) {
        return read != null && read.isAvailable() && read.block() != Blocks.air && read.metadata() >= 0;
    }

    /** 动作窗口与执行重验共用同一 registry 名称解析。 */
    public static String registryName(Block block) {
        Object name = block == null ? null : Block.blockRegistry.getNameForObject(block);
        return name instanceof String ? (String) name : null;
    }
}
