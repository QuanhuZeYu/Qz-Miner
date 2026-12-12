package club.heiqi.qz_miner.chain.client.verify;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.chain.client.ChainPreviewMesh;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.VisualParameters;
import club.heiqi.qz_miner.chain.client.ChainPreviewState;
import club.heiqi.qz_miner.chain.planner.ChainTarget;

/** 命中计数保留重复次数，目标日志按首次接纳去重且不重复消耗几何配额。 */
public class DuplicateTargetSemanticsContractTest {

    private static final VisualParameters VISUALS =
        new VisualParameters(0.5D, 0.5D, 0.5D, 2.0D, 6.0D, 0.8F, 0.2F, 0.045F);

    private static List<ChainTarget> collect(ChainPreviewState.TargetBatch batch) {
        List<ChainTarget> list = new ArrayList<ChainTarget>();
        for (ChainPreviewState.TargetRecord record : batch.getRecords()) {
            list.add(record.getTarget());
        }
        return list;
    }

    @Test
    public void upstreamCountsIncludeDuplicatesWhileGeometryDedups() {
        ChainTarget repeated = new ChainTarget(7, 8, 9);
        ChainTarget other = new ChainTarget(12, 8, 9);
        ChainPreviewState state = new ChainPreviewState();
        int generation = state.begin(repeated);
        Assert.assertTrue(state.addPreviewTarget(generation, repeated));
        Assert.assertTrue(state.addPreviewTarget(generation, repeated));
        Assert.assertTrue(state.addPreviewTarget(generation, other));

        Assert.assertEquals("HUD 计数口径：收到的每个目标（含重复）都计入", 3, state.getMatchedCount());
        List<ChainTarget> accepted = collect(state.readTargets(generation, 0, ChainPreviewState.MAX_TARGETS_PER_BATCH));
        Assert.assertEquals("重复命中不得追加目标日志", 2, accepted.size());
        Assert.assertEquals(Arrays.asList(repeated, other), accepted);
        Assert.assertEquals(2, state.getUniqueTargetCount());

        // 参考构建器接收逆时间序；生产日志保持首次接纳时间序。
        ChainPreviewMesh mesh = new ChainPreviewMeshBuilder().build(
            VerifyFeeds.snapshot(accepted), VISUALS, 0.045F, null);
        Assert.assertEquals("几何必须去重为唯一位置数", 2, mesh.getBlockCount());
        Assert.assertFalse("重复输入不得触发容量截断（去重先于配额）", mesh.isTruncated());
    }

    @Test
    public void duplicatesDoNotConsumeGeometryQuotaEvenWhenUpstreamCountExceedsLimit() {
        List<ChainTarget> many = new ArrayList<ChainTarget>();
        int duplicates = ChainPreviewMeshBuilder.MAX_RENDER_TARGETS + 256;
        for (int index = 0; index < duplicates; index++) {
            many.add(new ChainTarget(1, 2, 3));
        }
        ChainPreviewMesh mesh = new ChainPreviewMeshBuilder().build(many, VISUALS, 0.045F, null);
        Assert.assertEquals(1, mesh.getBlockCount());
        Assert.assertFalse("重复不得消耗配额", mesh.isTruncated());
    }

    @Test
    public void targetLogKeepsFirstAcceptanceOrderWithDuplicates() {
        ChainTarget first = new ChainTarget(0, 0, 0);
        ChainTarget second = new ChainTarget(3, 0, 0);
        ChainPreviewState state = new ChainPreviewState();
        int generation = state.begin(first);
        state.addPreviewTarget(generation, first);
        state.addPreviewTarget(generation, second);
        state.addPreviewTarget(generation, second);
        ChainPreviewState.TargetBatch batch = state.readTargets(generation, 0, ChainPreviewState.MAX_TARGETS_PER_BATCH);
        Assert.assertEquals(Arrays.asList(first, second), collect(batch));
        Assert.assertEquals(0, batch.getRecords().get(0).getSequence());
        Assert.assertEquals(1, batch.getRecords().get(1).getSequence());
        Assert.assertEquals(2, batch.getToSequence());
    }
}
