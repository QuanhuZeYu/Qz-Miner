package club.heiqi.qz_miner.chain.planner;

import club.heiqi.qz_miner.objectgroup.ModeExtensionSnapshot;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;

/** 服务端与预览共享的单任务冻结模式扩展谓词。 */
public final class FrozenModePredicate {
    private final ModeExtensionSnapshot snapshot;

    public FrozenModePredicate(ModeExtensionSnapshot snapshot) {
        this.snapshot = snapshot == null ? ModeExtensionSnapshot.EMPTY : snapshot;
    }

    public boolean matches(World world, ChainTarget target) {
        return matchesRead(RuleReadContext.live(world), target);
    }

    public boolean matchesRead(RuleReadContext reads, ChainTarget target) {
        if (reads == null || target == null || snapshot.isEmpty()) return false;
        RuleReadContext.BlockRead read = reads.read(target);
        Block block = read.block();
        if (block == null || block == Blocks.air) return false;
        return snapshot.matches(ObjectGroupBlockPredicate.registryName(block),
                read.metadata());
    }

    public ModeExtensionSnapshot snapshot() { return snapshot; }
}
