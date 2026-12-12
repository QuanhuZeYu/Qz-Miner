package club.heiqi.qz_miner.chain.client;

import java.util.ArrayList;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.chain.client.render.ChainPreviewAnimationClock;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewDepthPass;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewDrawPlan;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewFadeController;
import club.heiqi.qz_miner.chain.planner.ChainTarget;

/**
 * 真机阻断缺陷排查探针：默认档（xray / lod=off / animation=off / minScreenWidthPx=0 / outline=0）
 * 下，61 目标链路是否一路走到「完整索引范围 + 全可见参数」的 draw plan。
 *
 * <p>覆盖：state → cache 发布网格（目标数/索引数/顶点数）→ plan 各字段 → 深度 pass 只画一遍
 * → 时钟/淡入淡出默认返回值。任一层截断都会在此断言失败。</p>
 */
public class ChainPreviewSixtyOneTargetPlanTest {

    @Test
    public void sixtyOneTargetsReachFullRangePlanInDefaultMode() throws Exception {
        ChainPreviewRenderCacheTest.Fixture f = new ChainPreviewRenderCacheTest.Fixture();
        ChainTarget origin = new ChainTarget(0, 64, 0);
        int generation = f.state.begin(origin);
        f.state.addPreviewTarget(generation, origin);
        f.drain();
        int singleIndexCount = f.indices();
        Assert.assertTrue(singleIndexCount > 0);
        List<ChainTarget> targets = new ArrayList<ChainTarget>();
        targets.add(origin);
        outer:
        for (int x = 0; x < 5; x++) {
            for (int y = 0; y < 5; y++) {
                for (int z = 0; z < 5; z++) {
                    ChainTarget target = new ChainTarget(x, 64 + y, z);
                    if (target.equals(origin)) {
                        continue;
                    }
                    Assert.assertTrue(f.state.addPreviewTarget(generation, target));
                    targets.add(target);
                    if (targets.size() == 61) {
                        break outer;
                    }
                }
            }
        }
        Assert.assertEquals(61, f.state.getMatchedCount());
        Assert.assertEquals(61, f.state.getUniqueTargetCount());
        ChainPreviewSceneUpdate full = f.drain();
        Assert.assertEquals(61, full.getTargetSequence());
        Assert.assertEquals(61, f.state.getSceneSubmittedSequence());
        ChainPreviewMeshBuilder.StreamingGeneration control = new ChainPreviewMeshBuilder().beginStreamingGeneration();
        for (int index = 0; index < targets.size(); index++) {
            Assert.assertTrue(control.append(targets.get(index), ChainPreviewSemanticClass.UNDEFINED, index));
        }
        ChainPreviewMeshBuilder.StreamingUpdate built = control.beginUpdate(
            f.cache.getVisualSettings().meshParameters(0.0D, 0.0D, 0.0D),
            f.cache.getVisualSettings().getBarThickness());
        Assert.assertTrue(built.advance(() -> false));
        Assert.assertEquals(built.getVertexCount(), f.vertices());
        Assert.assertEquals(built.getIndexCount(), f.indices());
        Assert.assertEquals(built.getVisibleTargetCount(), full.getVisibleTargetCount());
        Assert.assertEquals(built.getCulledTargetCount(), full.getCulledTargetCount());
        Assert.assertTrue(f.indices() > singleIndexCount);
        java.util.Map<Integer, ChainPreviewMesh> controlPages = new java.util.TreeMap<Integer, ChainPreviewMesh>();
        for (ChainPreviewSceneUpdate.Page page : built.getChangedPages()) {
            if (!page.getMesh().isEmpty()) {
                controlPages.put(page.getId(), page.getMesh());
            }
        }
        int pages = 0;
        for (club.heiqi.qz_miner.chain.client.render.ChainPreviewScene.Page page : f.scene.pages()) {
            ChainPreviewMesh mesh = page.getMesh();
            ChainPreviewMesh expected = controlPages.get(page.getId());
            Assert.assertNotNull(expected);
            ChainPreviewRenderCacheTest.assertPageEquivalent(expected, mesh);
            Assert.assertTrue(mesh.indexArray().length >= mesh.getIndexCount());
            Assert.assertTrue(mesh.getVertexCount() > 0);
            ChainPreviewDrawPlan plan = ChainPreviewDrawPlan.derive(
                mesh,
                0,
                mesh.getIndexCount(),
                null,
                ChainPreviewDrawPlan.Visuals.BASELINE,
                ChainPreviewDrawPlan.SEMANTIC_MASK_ALL,
                0,
                64,
                0,
                0L,
                0L);

            Assert.assertEquals("indexOffset 必须为 0", 0, plan.getIndexOffset());
            Assert.assertEquals("indexCount 必须是全量", mesh.getIndexCount(), plan.getIndexCount());
            Assert.assertEquals(
                "lod=off 时可见索引必须等于全量（不得被剔断）",
                mesh.getIndexCount(),
                plan.getVisibleIndexCount());
            Assert.assertEquals("animation=off 时 animationU 必须恒 1", 1.0F, plan.getAnimationU(), 0.0F);
            Assert.assertEquals("fadeAlpha 必须为 1", 1.0F, plan.getFadeAlpha(), 0.0F);
            Assert.assertEquals("minScreenWidthPx 必须为 0", 0.0F, plan.getMinScreenWidthPx(), 0.0F);
            Assert.assertFalse("默认档不得是描边壳段", plan.isOutlineShell());
            Assert.assertEquals("默认档 outlineWidthPx 必须为 0", 0.0F, plan.getOutlineWidthPx(), 0.0F);
            Assert.assertEquals(ChainPreviewDrawPlan.DepthChannel.XRAY, plan.getDepthChannel());
            Assert.assertNull("waveEnds 必须为 null（生长走 shader 逐顶点）", plan.getWaveEnds());
            Assert.assertEquals(0, plan.getWaveVisible());
            Assert.assertEquals("lod=off 不得剔除任何目标", 0, plan.getCulledTargetCount());

            Assert.assertEquals(
                ChainPreviewDepthPass.Pass.XRAY,
                ChainPreviewDepthPass.select(plan.getDepthChannel()));
            Assert.assertEquals("XRAY 必须只画一遍", 1,
                ChainPreviewDepthPass.stageCount(ChainPreviewDepthPass.Pass.XRAY));
            Assert.assertFalse(
                ChainPreviewDepthPass.isOutlineShellStage(ChainPreviewDepthPass.Pass.XRAY, 0));

            Assert.assertEquals("时钟 off 档必须返回 1", 1.0F,
                new ChainPreviewAnimationClock().advance(generation, "off", 120, 123456789L), 0.0F);
            Assert.assertFalse("animation=off 不得启用过渡",
                ChainPreviewFadeController.isFadeEnabled("off", 120));
            Assert.assertEquals("未启用过渡且激活必须返回 1", 1.0F,
                new ChainPreviewFadeController().advance(true, generation, false, 120, 123456789L), 0.0F);
            pages++;
        }
        Assert.assertEquals(controlPages.size(), pages);
        ChainPreviewVisualSettings settings = ChainPreviewVisualSettings.fromConfig();
        Assert.assertEquals("off", settings.getAnimationId());
        Assert.assertEquals(0.0F, settings.getMinScreenWidthPx(), 0.0F);
        Assert.assertEquals("off", settings.getLodId());
        Assert.assertEquals("auto", settings.getRenderBackendId());
        Assert.assertEquals("xray", settings.getDepthModeId());
        Assert.assertFalse(settings.isSuppressVanillaHighlight());
    }

    /**
     * 目标逐步到达时，renderer 的逐页上传链（场景事务 → 页准备 →
     * ScaleCounters）是否随修订推进，且最终上传的是含全部目标的那一份网格。
     *
     * <p>通过生产 ChainPreviewScene 的逐页准备、提交和计数路径，shader 档
     * （usesCpuColors=false）局部拓扑修订必须继续上传。</p>
     */
    @Test
    public void incrementalArrivalKeepsUploadingEveryRevisionUntilFullMesh() throws Exception {
        ChainPreviewRenderCacheTest.Fixture f = new ChainPreviewRenderCacheTest.Fixture();
        int generation = f.begin(0);
        long uploads = 0L;
        long revision = 0L;
        for (int index = 0; index < 61; index++) {
            if (index > 0) {
                f.state.addPreviewTarget(generation, new ChainTarget(index * 3, 0, 0));
            }
            ChainPreviewSceneUpdate update = f.drain();
            Assert.assertTrue(update.getSceneRevision() > revision);
            Assert.assertEquals(revision, update.getBaseRevision());
            Assert.assertEquals(index + 1, update.getTargetSequence());
            Assert.assertEquals(index + 1, update.getVisibleTargetCount());
            Assert.assertTrue("每次局部拓扑变化都必须上传页", f.counters.getUploads() > uploads);
            revision = update.getSceneRevision();
            uploads = f.counters.getUploads();
        }
        Assert.assertEquals(generation, f.scene.getMetadata().getGeneration());
        Assert.assertEquals(61, f.state.getSceneSubmittedSequence());
        Assert.assertTrue(f.indices() > 0);
        Assert.assertTrue(f.counters.getRebuilds() >= 61L);
    }

}
