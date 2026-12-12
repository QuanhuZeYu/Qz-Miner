package club.heiqi.qz_miner.chain.client.verify;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.chain.client.ChainPreviewMesh;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.GenerationSession;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.StreamingGeneration;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.VisualParameters;
import club.heiqi.qz_miner.chain.client.ChainPreviewState;
import club.heiqi.qz_miner.chain.planner.ChainTarget;

/**
 * 容量边界用等于/超过上限双侧断言；参考会话和生产流式拓扑分别验证安全点回收。
 */
public class CapacityReclamationContractTest {

    private static final VisualParameters VISUALS =
        new VisualParameters(0.5D, 0.5D, 0.5D, 2.0D, 6.0D, 0.8F, 0.2F, 0.045F);
    private static final float THICKNESS = 0.045F;
    private static final int LIMIT = ChainPreviewMeshBuilder.MAX_RENDER_TARGETS;

    private static List<ChainTarget> newestFirst(List<ChainTarget> chronological) {
        List<ChainTarget> copy = new ArrayList<ChainTarget>(chronological);
        java.util.Collections.reverse(copy);
        return copy;
    }

    private static ChainPreviewMesh extend(GenerationSession session, List<ChainTarget> chronological) {
        return session.extend(newestFirst(chronological), null, VISUALS, THICKNESS);
    }

    private static Object field(Object owner, String name) {
        Class<?> type = owner.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(owner);
            } catch (NoSuchFieldException missing) {
                type = type.getSuperclass();
            } catch (IllegalAccessException denied) {
                throw new IllegalStateException("无法读取字段 " + name, denied);
            }
        }
        return null;
    }

    @Test
    public void capacityBoundaryIsExactAtUniqueLimit() {
        GenerationSession atLimit = new ChainPreviewMeshBuilder().beginGeneration();
        List<ChainTarget> exactly = VerifyShapes.scatteredX(LIMIT, 3);
        ChainPreviewMesh exactMesh = extend(atLimit, exactly);
        Assert.assertFalse("正好 " + LIMIT + " 个唯一目标不得置截断", exactMesh.isTruncated());
        Assert.assertEquals(LIMIT, exactMesh.getBlockCount());
        Assert.assertEquals(LIMIT, atLimit.getGenerationTargetCount());

        GenerationSession beyond = new ChainPreviewMeshBuilder().beginGeneration();
        List<ChainTarget> over = new ArrayList<ChainTarget>(exactly);
        over.add(new ChainTarget(LIMIT * 3, 0, 0));
        ChainPreviewMesh overMesh = extend(beyond, over);
        Assert.assertTrue("超过上限必须置截断", overMesh.isTruncated());
        Assert.assertEquals("超过上限必须保留上限个唯一目标", LIMIT, overMesh.getBlockCount());
        Assert.assertTrue("累积必须有界: " + beyond.getGenerationTargetCount(),
            beyond.getGenerationTargetCount() <= LIMIT + 1);
    }

    @Test
    public void duplicatesNeverConsumeQuota() {
        GenerationSession session = new ChainPreviewMeshBuilder().beginGeneration();
        List<ChainTarget> many = new ArrayList<ChainTarget>();
        for (int index = 0; index < LIMIT + 500; index++) {
            many.add(new ChainTarget(7, 64, -3));
        }
        ChainPreviewMesh mesh = extend(session, many);
        Assert.assertFalse("重复目标不得触发截断（去重先于配额）", mesh.isTruncated());
        Assert.assertEquals(1, mesh.getBlockCount());
        Assert.assertEquals(1, session.getGenerationTargetCount());
    }

    @Test
    public void sessionDisposeReleasesIncrementalCaches() {
        ChainPreviewMeshBuilder builder = new ChainPreviewMeshBuilder();
        GenerationSession session = builder.beginGeneration();
        extend(session, VerifyShapes.plane(4));
        Assert.assertTrue("构建后必须持有缓存条目", session.getCacheEntryTotal() > 0);

        session.dispose();
        try {
            extend(session, VerifyShapes.plane(4));
            Assert.fail("dispose 后再次使用必须被拒绝");
        } catch (IllegalStateException expected) {
            Assert.assertNotNull(expected);
        }
        Assert.assertEquals("dispose 回收后缓存条目必须为 0", 0, session.getCacheEntryTotal());
        Assert.assertEquals(0, session.getGenerationTargetCount());
        Assert.assertNull(session.getMesh());
        Assert.assertEquals(0, session.getAnchorX());
    }

    @Test
    public void cacheClearAndGenerationChangeReleaseDisposedSessions() {
        ChainPreviewState state = new ChainPreviewState();
        VerifyRenderCacheHarness harness = new VerifyRenderCacheHarness(state);
        harness.observe();
        int generation = state.begin(new ChainTarget(0, 0, 0));
        for (int x = 0; x < 3; x++) {
            state.addPreviewTarget(generation, new ChainTarget(x * 3, 0, 0));
        }
        harness.runUntilSceneUpdate(8);
        Assert.assertNotNull(harness.pollSceneUpdate());

        Object firstPipeline = field(harness.cache(), "pipeline");
        Assert.assertNotNull("构建后必须持有流水线", firstPipeline);
        StreamingGeneration firstSession = (StreamingGeneration) field(firstPipeline, "topology");
        Assert.assertNotNull(firstSession);
        Assert.assertEquals(3, firstSession.getGenerationTargetCount());

        // 回收路径 A：失活断开流水线，原拥有者在下一安全点释放数据。
        state.clear();
        harness.runScheduled();
        Assert.assertNull("清理后缓存不得持有旧流水线", field(harness.cache(), "pipeline"));
        assertReleasedAtSafePoint(firstSession);

        // 回收路径 B：新代使用独立流水线，直接换代同样释放旧拥有者。
        int next = state.begin(new ChainTarget(40, 0, 0));
        state.addPreviewTarget(next, new ChainTarget(40, 0, 0));
        harness.runUntilSceneUpdate(8);
        Object nextPipeline = field(harness.cache(), "pipeline");
        Assert.assertNotNull(nextPipeline);
        StreamingGeneration nextSession = (StreamingGeneration) field(nextPipeline, "topology");
        Assert.assertNotNull("新代必须新建代会话", nextSession);
        Assert.assertNotSame("世代重建必须换会话", firstSession, nextSession);
        Assert.assertEquals(1, nextSession.getGenerationTargetCount());
        int third = state.begin(new ChainTarget(80, 0, 0));
        state.addPreviewTarget(third, new ChainTarget(80, 0, 0));
        harness.runScheduled();
        Assert.assertNotSame(nextPipeline, field(harness.cache(), "pipeline"));
        assertReleasedAtSafePoint(nextSession);
    }

    private static void assertReleasedAtSafePoint(StreamingGeneration session) {
        Assert.assertTrue("旧拓扑必须标记失效", session.isDisposed());
        try {
            session.beginUpdate(VISUALS, THICKNESS);
            Assert.fail("已释放拓扑不能继续构建");
        } catch (RuntimeException expected) {
            Assert.assertTrue(session.isDisposed());
        }
        Assert.assertEquals("取消安全点必须断开所有目标数据", 0, session.getGenerationTargetCount());
    }
}
