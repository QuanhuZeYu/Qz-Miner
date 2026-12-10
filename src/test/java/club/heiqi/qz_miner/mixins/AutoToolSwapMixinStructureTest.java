package club.heiqi.qz_miner.mixins;

import java.util.LinkedHashSet;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

import com.google.gson.JsonObject;

import club.heiqi.qz_miner.testsupport.JsonResources;

/** 按构建资源核对客户端 Mixin 注册归属。 */
public class AutoToolSwapMixinStructureTest {

    private static final String MIXIN_CONFIG = "mixins.qz_miner.json";
    private static final String CLIENT_MIXIN = "client.MixinPlayerControllerMPToolSwap";

    /** 核对 mixin 的 client 归属，并验证注册表仅保留当前入口。 */
    @Test
    public void clientMixinListDoesNotRegisterVanillaNetworkPath() throws Exception {
        JsonObject config = JsonResources.readResource(MIXIN_CONFIG);
        Set<String> clientEntries = JsonResources.arrayEntrySet(config, "client");

        Assert.assertTrue("client mixin 必须注册在 client 数组: " + clientEntries,
                clientEntries.contains(CLIENT_MIXIN));
        Assert.assertFalse("客户端 mixin 不得注册进通用 mixins 数组（会在服务端侧加载）",
                JsonResources.arrayEntrySet(config, "mixins").contains(CLIENT_MIXIN));
        Assert.assertFalse("客户端 mixin 不得注册进 server 数组",
                JsonResources.arrayEntrySet(config, "server").contains(CLIENT_MIXIN));

        Set<String> registered = new LinkedHashSet<String>();
        registered.addAll(JsonResources.arrayEntrySet(config, "mixins"));
        registered.addAll(clientEntries);
        registered.addAll(JsonResources.arrayEntrySet(config, "server"));
        for (String entry : registered) {
            Assert.assertFalse("已删除的网络 mixin 不得重新注册: " + entry,
                    entry.contains("MixinNetHandlerPlayClientToolSwap"));
        }
    }
}
