package club.heiqi.qz_miner.chain.client;


import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.chain.client.render.ChainPreviewScaleCounters;

/**
 * T34 / B4.2 峰值接线 headless 断言：{@link ChainPreviewRenderCache#publishCapacityInto} 的发布路径
 * 必须让消费者计数器峰值可读（构建产物 → 计数器通道），且无会话 / null 计数器时零副作用。
 */
public class ChainPreviewRenderCacheCapacityHandoffTest {

    @Test
    public void publishedGenerationPeaksBecomeReadableOnConsumerCounters() throws Exception {
        ChainPreviewRenderCacheTest.Fixture f = new ChainPreviewRenderCacheTest.Fixture();
        f.begin(0);
        f.drain();
        ChainPreviewScaleCounters counters = new ChainPreviewScaleCounters();
        f.cache.publishCapacityInto(counters);
        Assert.assertTrue("构建峰值必须可读", counters.getPeakVertexCount() > 0);
        Assert.assertTrue("峰值不得低于已提交页顶点总数", counters.getPeakVertexCount() >= f.vertices());
        Assert.assertTrue(counters.getPeakIndexCount() >= f.indices());
        Assert.assertTrue(counters.getPeakAuxBytes() > 0);
        Assert.assertTrue(counters.getPeakGenerationCacheEntries() > 0);
        Assert.assertTrue(counters.describe().contains("preview.peakVertices="));
        Assert.assertTrue(counters.describe().contains("preview.peakGenerationCacheEntries="));
    }

    @Test
    public void handoffIsNullSafeAndNoOpWithoutSession() {
        ChainPreviewRenderCacheTest.Fixture f = new ChainPreviewRenderCacheTest.Fixture();
        ChainPreviewScaleCounters counters = new ChainPreviewScaleCounters();
        f.cache.publishCapacityInto(null);
        f.cache.publishCapacityInto(counters);
        Assert.assertEquals("无会话不得写入峰值", 0L, counters.getPeakVertexCount());
        Assert.assertEquals(0L, counters.getPeakIndexCount());
        Assert.assertEquals(0L, counters.getPeakAuxBytes());
        Assert.assertEquals(0L, counters.getPeakGenerationCacheEntries());
        Assert.assertEquals("交接不得改动既有计数", 0L, counters.getRebuilds());
        Assert.assertEquals(0L, counters.getUploads());
        Assert.assertTrue(f.scheduler.tasks.isEmpty());
    }

}
