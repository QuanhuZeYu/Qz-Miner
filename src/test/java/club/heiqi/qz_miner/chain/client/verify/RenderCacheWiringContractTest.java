package club.heiqi.qz_miner.chain.client.verify;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.chain.client.ChainPreviewMesh;
import club.heiqi.qz_miner.chain.client.ChainPreviewSceneUpdate;
import club.heiqi.qz_miner.chain.client.ChainPreviewState;
import club.heiqi.qz_miner.chain.planner.ChainTarget;

/** 驱动真实缓存，验证空间页、首次出现顺序、换代清理与确认背压。 */
public class RenderCacheWiringContractTest {

    private static void addTargets(ChainPreviewState state, int generation, int... xs) {
        for (int x : xs) {
            Assert.assertTrue(state.addPreviewTarget(generation, new ChainTarget(x, 0, 0)));
        }
    }

    private static ChainPreviewSceneUpdate next(VerifyRenderCacheHarness harness) {
        harness.runUntilSceneUpdate(8);
        ChainPreviewSceneUpdate update = harness.pollSceneUpdate();
        Assert.assertNotNull("必须交付场景事务", update);
        return update;
    }

    /** 消费至已接纳末端；页只按事务替换，不把增量页误当成整代网格。 */
    private static ChainPreviewSceneUpdate submit(VerifyRenderCacheHarness harness, Map<Integer, ChainPreviewMesh> pages) {
        for (int round = 0; round < 8; round++) {
            ChainPreviewSceneUpdate update = next(harness);
            if (update.getBaseRevision() == 0L) {
                pages.clear();
            }
            for (ChainPreviewSceneUpdate.Page page : update.getPages()) {
                if (page.getMesh().isEmpty()) {
                    pages.remove(page.getId());
                } else {
                    pages.put(page.getId(), page.getMesh());
                }
            }
            harness.acknowledgeScene(update);
            Assert.assertEquals(update.getTargetSequence(), harness.state().getSceneSubmittedSequence());
            if (update.getTargetSequence() == harness.state().getTargetSequence()) {
                return update;
            }
        }
        throw new AssertionError("有限目标场景必须在交接上限内追平");
    }

    private static int orderOf(Map<Integer, ChainPreviewMesh> pages, int x) {
        int order = Integer.MAX_VALUE;
        for (ChainPreviewMesh mesh : pages.values()) {
            float[] vertices = mesh.getVertices();
            byte[] aux = mesh.getAux();
            for (int vertex = 0; vertex < mesh.getVertexFloatCount() / 3; vertex++) {
                float worldX = mesh.getOriginX() + vertices[vertex * 3];
                float worldY = mesh.getOriginY() + vertices[vertex * 3 + 1];
                float worldZ = mesh.getOriginZ() + vertices[vertex * 3 + 2];
                if (worldX < x - 0.6F || worldX > x + 1.6F
                        || worldY < -0.6F || worldY > 1.6F || worldZ < -0.6F || worldZ > 1.6F) {
                    continue;
                }
                int current = (aux[vertex * 4 + 2] & 0xFF) | ((aux[vertex * 4 + 3] & 0xFF) << 8);
                order = Math.min(order, current);
            }
        }
        Assert.assertTrue("目标必须具有几何：" + x, order != Integer.MAX_VALUE);
        return order;
    }

    @Test
    public void cachePublishesMeshForStateTargets() {
        ChainPreviewState state = new ChainPreviewState();
        VerifyRenderCacheHarness harness = new VerifyRenderCacheHarness(state);
        harness.observe();
        int generation = state.begin(new ChainTarget(0, 0, 0));
        addTargets(state, generation, 0, 3);
        Map<Integer, ChainPreviewMesh> pages = new LinkedHashMap<Integer, ChainPreviewMesh>();
        ChainPreviewSceneUpdate update = submit(harness, pages);
        Assert.assertEquals(generation, update.getGeneration());
        Assert.assertEquals(2, update.getVisibleTargetCount());
        Assert.assertEquals(0, orderOf(pages, 0));
        Assert.assertEquals(1, orderOf(pages, 3));
    }

    @Test
    public void inGenerationAppendsKeepAnchorAndEarliestOrder() {
        ChainPreviewState state = new ChainPreviewState();
        VerifyRenderCacheHarness harness = new VerifyRenderCacheHarness(state);
        harness.observe();
        int generation = state.begin(new ChainTarget(0, 0, 0));
        Map<Integer, ChainPreviewMesh> pages = new LinkedHashMap<Integer, ChainPreviewMesh>();
        addTargets(state, generation, 0);
        submit(harness, pages);
        Integer firstPageId = pages.keySet().iterator().next();
        int anchorX = pages.get(firstPageId).getOriginX();
        Assert.assertEquals(0, orderOf(pages, 0));

        addTargets(state, generation, 3);
        submit(harness, pages);
        Assert.assertEquals("空间页锚点不得因追加漂移", anchorX, pages.get(firstPageId).getOriginX());
        Assert.assertEquals(0, orderOf(pages, 0));
        Assert.assertEquals(1, orderOf(pages, 3));

        addTargets(state, generation, 6);
        ChainPreviewSceneUpdate third = submit(harness, pages);
        Assert.assertEquals(anchorX, pages.get(firstPageId).getOriginX());
        Assert.assertEquals(0, orderOf(pages, 0));
        Assert.assertEquals(2, orderOf(pages, 6));
        Assert.assertEquals(3, third.getVisibleTargetCount());
    }

    @Test
    public void sceneHandoffKeepsTransactionUntilAcknowledgedWithoutIdling() {
        ChainPreviewState state = new ChainPreviewState();
        VerifyRenderCacheHarness harness = new VerifyRenderCacheHarness(state);
        harness.observe();
        int generation = state.begin(new ChainTarget(0, 0, 0));
        addTargets(state, generation, 0);
        ChainPreviewSceneUpdate first = next(harness);
        Assert.assertEquals(1, first.getTargetSequence());
        Assert.assertEquals(0, state.getSceneSubmittedSequence());

        int scheduledAfterFirst = harness.scheduledTotal();
        addTargets(state, generation, 3);
        harness.runScheduled();
        Assert.assertTrue("未确认不得阻止拓扑继续推进", harness.scheduledTotal() > scheduledAfterFirst);
        Assert.assertNull("未确认事务前不得交付下一事务", harness.peekSceneUpdate());
        addTargets(state, generation, 6);
        harness.runScheduled();
        Assert.assertNull(harness.pollSceneUpdate());
        Assert.assertEquals("取走事务不等于已提交", 0, state.getSceneSubmittedSequence());

        harness.acknowledgeScene(first);
        ChainPreviewSceneUpdate latest = next(harness);
        Assert.assertEquals(first.getSceneRevision(), latest.getBaseRevision());
        Assert.assertEquals("尚未交接的变化必须合并而不丢目标", 3, latest.getTargetSequence());
        Assert.assertEquals(3, latest.getVisibleTargetCount());
        Assert.assertNull("待交接槽取走后为空", harness.pollSceneUpdate());
        harness.acknowledgeScene(first);
        Assert.assertEquals("迟到确认不能确认下一事务", 1, state.getSceneSubmittedSequence());
        harness.acknowledgeScene(latest);
        Assert.assertEquals(3, state.getSceneSubmittedSequence());

        int scheduledAfterConsumption = harness.scheduledTotal();
        Assert.assertEquals("追平后不得空转", 0, harness.runUntilSceneUpdate(4));
        Assert.assertEquals(scheduledAfterConsumption, harness.scheduledTotal());
    }

    @Test
    public void generationChangeResetsGeometryAndLodHysteresis() {
        ChainPreviewState state = new ChainPreviewState();
        VerifyRenderCacheHarness harness = new VerifyRenderCacheHarness(state);
        harness.observe();
        int firstGeneration = state.begin(new ChainTarget(0, 0, 0));
        addTargets(state, firstGeneration, 0, 3);
        Map<Integer, ChainPreviewMesh> pages = new LinkedHashMap<Integer, ChainPreviewMesh>();
        Assert.assertEquals(2, submit(harness, pages).getVisibleTargetCount());

        int secondGeneration = state.begin(new ChainTarget(40, 0, 0));
        Assert.assertNotEquals(firstGeneration, secondGeneration);
        addTargets(state, secondGeneration, 40);
        ChainPreviewSceneUpdate second = submit(harness, pages);
        Assert.assertEquals(secondGeneration, second.getGeneration());
        Assert.assertEquals("新代从空场景建立基线", 0L, second.getBaseRevision());
        Assert.assertEquals(1, second.getVisibleTargetCount());
        Assert.assertEquals(0, orderOf(pages, 40));
        for (ChainPreviewMesh mesh : pages.values()) {
            Assert.assertTrue("新代不得保留旧空间页", mesh.getOriginX() > 0);
        }
    }

    @Test
    public void clearRetiresPendingSceneAndKeepsStateConsistent() {
        ChainPreviewState state = new ChainPreviewState();
        VerifyRenderCacheHarness harness = new VerifyRenderCacheHarness(state);
        harness.observe();
        int generation = state.begin(new ChainTarget(0, 0, 0));
        addTargets(state, generation, 0, 3);
        Map<Integer, ChainPreviewMesh> pages = new LinkedHashMap<Integer, ChainPreviewMesh>();
        Assert.assertEquals(2, submit(harness, pages).getVisibleTargetCount());

        state.clear();
        Assert.assertEquals(0, harness.runUntilSceneUpdate(8));
        Assert.assertNull("inactive 不构建空网格，旧场景由 renderer 淡出释放", harness.pollSceneUpdate());
        Assert.assertFalse(state.isActive());
        Assert.assertEquals(0, state.getSceneSubmittedSequence());

        int nextGeneration = state.begin(new ChainTarget(20, 0, 0));
        addTargets(state, nextGeneration, 20);
        ChainPreviewSceneUpdate restarted = submit(harness, pages);
        Assert.assertEquals(1, restarted.getVisibleTargetCount());
        Assert.assertEquals(nextGeneration, restarted.getGeneration());
        Assert.assertEquals(0, orderOf(pages, 20));
    }

    @Test
    public void repeatedAppendsDoNotGrowPendingTransactions() {
        ChainPreviewState state = new ChainPreviewState();
        VerifyRenderCacheHarness harness = new VerifyRenderCacheHarness(state);
        harness.observe();
        int generation = state.begin(new ChainTarget(0, 0, 0));
        addTargets(state, generation, 0);
        harness.runUntilSceneUpdate(8);
        ChainPreviewSceneUpdate pending = harness.peekSceneUpdate();
        Assert.assertNotNull(pending);
        for (int x = 1; x < 6; x++) {
            addTargets(state, generation, x * 3);
            harness.runScheduled();
            Assert.assertSame("未确认时不能替换已封口事务", pending, harness.peekSceneUpdate());
        }
        Map<Integer, ChainPreviewMesh> pages = new LinkedHashMap<Integer, ChainPreviewMesh>();
        Assert.assertEquals(6, submit(harness, pages).getVisibleTargetCount());
        for (int x = 0; x < 6; x++) {
            Assert.assertEquals(x, orderOf(pages, x * 3));
        }
    }
}
