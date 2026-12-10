package club.heiqi.qz_miner.network;

import java.lang.reflect.Method;
import java.util.ArrayList;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.CommonProxy;
import club.heiqi.qz_miner.chain.planner.ChainTarget;
import net.minecraft.network.INetHandler;

/** 实际调用 common 网络入口，验证公共签名与空处理行为。 */
public class CommonNetworkClassBoundaryTest {

    @Test
    public void commonProxyMethodsAcceptINetHandlerAndNoOpOnDedicated() {
        CommonProxy proxy = new CommonProxy();
        proxy.handleClientChainConfigSync(12, 345, 0, null);
        proxy.handleClientChainPhaseSnapshot(0, 1, 2L, null);
        proxy.handleClientObjectGroupConfigSync(1, 5L, 4L, 0, 0, true, null);
        proxy.handleClientAutoToolSwapRoundResult(1, 2L, 3L, 4, 5, 6L, 7L, true, null);
        proxy.handleClientAutoToolSwapActionResult(1, 2L, 3L, 4, 5, 6, 7, 8, 9L, 10L, true, null);
        proxy.handleClientAutoToolSwapRoundPhase(1, 2L, 3L, 4, 5, 6L, true, null);
        proxy.handleClientCuboidSelectionSync(1, 2L, 1, 0, 3,
                0, 1, 2, 3, 0, 4, 5, 6, true, null);
        proxy.handleClientLootGamesMinesweeperPreview(
                1, new ChainTarget(0, 0, 0), new ArrayList<ChainTarget>(), null);

        Method config = findMethod(CommonProxy.class, "handleClientChainConfigSync");
        Method phase = findMethod(CommonProxy.class, "handleClientChainPhaseSnapshot");
        Method objectGroup = findMethod(CommonProxy.class, "handleClientObjectGroupConfigSync");
        Method autoToolRound = findMethod(CommonProxy.class, "handleClientAutoToolSwapRoundResult");
        Method autoToolAction = findMethod(CommonProxy.class, "handleClientAutoToolSwapActionResult");
        Method autoToolPhase = findMethod(CommonProxy.class, "handleClientAutoToolSwapRoundPhase");
        Method cuboidSelection = findMethod(CommonProxy.class, "handleClientCuboidSelectionSync");
        Method preview = findMethod(CommonProxy.class, "handleClientLootGamesMinesweeperPreview");
        assertLastParamIsINetHandler(config);
        assertLastParamIsINetHandler(phase);
        assertLastParamIsINetHandler(objectGroup);
        assertLastParamIsINetHandler(autoToolRound);
        assertLastParamIsINetHandler(autoToolAction);
        assertLastParamIsINetHandler(autoToolPhase);
        assertLastParamIsINetHandler(cuboidSelection);
        assertLastParamIsINetHandler(preview);
    }

    private static Method findMethod(Class<?> type, String name) {
        for (Method method : type.getDeclaredMethods()) {
            if (name.equals(method.getName())) {
                return method;
            }
        }
        Assert.fail("缺少方法 " + name + "，类 " + type.getName());
        return null;
    }

    private static void assertLastParamIsINetHandler(Method method) {
        Class<?>[] params = method.getParameterTypes();
        Assert.assertTrue(params.length > 0);
        Assert.assertEquals(
                "末参应使用公共 INetHandler",
                INetHandler.class,
                params[params.length - 1]);
        for (Class<?> param : params) {
            String n = param.getName();
            Assert.assertFalse("签名含客户端类型：" + n, n.startsWith("net.minecraft.client."));
            Assert.assertFalse("签名含 LWJGL 类型：" + n, n.startsWith("org.lwjgl."));
        }
    }
}
