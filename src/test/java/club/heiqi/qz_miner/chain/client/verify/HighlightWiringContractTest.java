package club.heiqi.qz_miner.chain.client.verify;

import java.lang.reflect.Constructor;

import org.junit.Assert;
import org.junit.Test;

import com.google.gson.JsonObject;

import club.heiqi.qz_miner.ClientProxy;
import club.heiqi.qz_miner.Config;
import club.heiqi.qz_miner.chain.client.ChainPreviewController;
import club.heiqi.qz_miner.chain.client.ChainPreviewRenderer;
import club.heiqi.qz_miner.chain.client.ChainPreviewState;
import club.heiqi.qz_miner.chain.client.ChainPreviewVisualSettings;
import club.heiqi.qz_miner.chain.planner.ChainTarget;
import club.heiqi.qz_miner.testsupport.JsonResources;

/**
 * 驱动 renderer 验证高亮抑制条件，并解析资源清单核对客户端 mixin 的注册归属。
 */
public class HighlightWiringContractTest {

    private static final String MIXIN_CLASS = "MixinRenderGlobalVanillaHighlight";

    @Test
    public void defaultOffNeverSuppressesRegardlessOfAiming() {
        // 默认档（clientPreviewSuppressVanillaHighlight=off）：任何坐标都不得抑制
        ChainPreviewRenderer renderer = new ChainPreviewRenderer(new ChainPreviewState());
        Assert.assertFalse("默认关闭档不得抑制",
            renderer.shouldSuppressVanillaHighlight(0, 0, 0));
        Assert.assertFalse(renderer.shouldSuppressVanillaHighlight(5, 64, -3));
        Assert.assertFalse(renderer.shouldSuppressVanillaHighlight(Integer.MIN_VALUE, 0, 0));
    }

    @Test
    public void suppressionRequiresFlagActiveAndOriginMatch() throws Exception {
        ChainPreviewController controller = new ChainPreviewController();
        ChainPreviewState state = controller.getPreviewState();
        VerifyRenderCacheHarness harness = new VerifyRenderCacheHarness(state);
        harness.observe();
        Object renderer = newRenderer(harness.cache());

        boolean savedFlag = Config.clientPreviewSuppressVanillaHighlight;
        Object savedController = ClientProxy.chainPreviewController;
        try {
            ClientProxy.chainPreviewController = controller;

            // 预览未激活 + 开关开启 -> 不抑制
            Config.clientPreviewSuppressVanillaHighlight = true;
            harness.setVisualSettings(ChainPreviewVisualSettings.fromConfig());
            Assert.assertFalse("预览未激活不得抑制",
                suppress(renderer, 5, 64, -3));

            // 激活但瞄准其它方块 -> 不抑制；瞄准 origin -> 抑制
            int generation = state.begin(new ChainTarget(5, 64, -3));
            Assert.assertTrue(state.addPreviewTarget(generation, new ChainTarget(5, 64, -3)));
            harness.runUntilPublication(8);
            Assert.assertFalse("瞄准非 origin 不得抑制", suppress(renderer, 6, 64, -3));
            Assert.assertFalse("瞄准非 origin（Y 轴差 1）不得抑制", suppress(renderer, 5, 65, -3));
            Assert.assertFalse("瞄准非 origin（Z 轴差 1）不得抑制", suppress(renderer, 5, 64, -2));
            Assert.assertTrue("开关开 + 激活 + 命中 origin 必须抑制", suppress(renderer, 5, 64, -3));

            // 预览结束 -> 恢复不抑制
            state.clear();
            harness.runUntilPublication(8);
            Assert.assertFalse("预览结束后不得抑制", suppress(renderer, 5, 64, -3));

            // 开关关闭 -> 即使激活且命中 origin 也不抑制
            Config.clientPreviewSuppressVanillaHighlight = false;
            harness.setVisualSettings(ChainPreviewVisualSettings.fromConfig());
            int next = state.begin(new ChainTarget(5, 64, -3));
            state.addPreviewTarget(next, new ChainTarget(5, 64, -3));
            harness.runUntilPublication(8);
            Assert.assertFalse("开关关闭档必须短路不抑制", suppress(renderer, 5, 64, -3));
        } finally {
            Config.clientPreviewSuppressVanillaHighlight = savedFlag;
            ClientProxy.chainPreviewController = (ChainPreviewController) savedController;
        }
    }

    /**
     * 高亮 mixin 归属客户端清单，避免公共或服务端加载路径装载客户端实现。
     */
    @Test
    public void highlightMixinIsRegisteredInClientArray() throws Exception {
        JsonObject config = JsonResources.readResource("mixins.qz_miner.json");
        for (String arrayName : new String[] { "client", "mixins", "server" }) {
            Assert.assertTrue("mixin 清单必须包含数组: " + arrayName,
                JsonResources.hasArray(config, arrayName));
        }

        Assert.assertTrue("client mixin 必须注册在 client 数组: " + MIXIN_CLASS,
            JsonResources.simpleNameSet(config, "client").contains(MIXIN_CLASS));
        Assert.assertFalse("client mixin 不得注册在通用 mixins 数组",
            JsonResources.simpleNameSet(config, "mixins").contains(MIXIN_CLASS));
        Assert.assertFalse("client mixin 不得注册在 server 数组",
            JsonResources.simpleNameSet(config, "server").contains(MIXIN_CLASS));
    }

    private static boolean suppress(Object renderer, int x, int y, int z) throws Exception {
        java.lang.reflect.Method method = renderer.getClass().getMethod(
            "shouldSuppressVanillaHighlight", int.class, int.class, int.class);
        return ((Boolean) method.invoke(renderer, Integer.valueOf(x), Integer.valueOf(y),
            Integer.valueOf(z))).booleanValue();
    }

    private static Object newRenderer(Object cache) throws Exception {
        Class<?> cacheType = Class.forName("club.heiqi.qz_miner.chain.client.ChainPreviewRenderCache");
        Constructor<?> constructor =
            ChainPreviewRenderer.class.getDeclaredConstructor(cacheType);
        constructor.setAccessible(true);
        return constructor.newInstance(cache);
    }
}
