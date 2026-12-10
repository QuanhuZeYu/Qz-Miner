package club.heiqi.qz_miner.mixins;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;
import org.spongepowered.asm.mixin.injection.Inject;

import com.google.gson.JsonObject;

import club.heiqi.qz_miner.mixins.early.MixinNetHandlerPlayServer;
import club.heiqi.qz_miner.testsupport.JsonResources;

/** 生命周期 Mixin 的实际加载清单与原版方法重映射元数据。 */
public class ServerConfigurationManagerLifecycleMixinStructureTest {

    private static final String EARLY_CONFIG = "mixins.qz_miner.early.json";
    private static final String MIXIN_NAME = "MixinServerConfigurationManager";

    @Test
    public void earlyLoaderAndConfigBothRegisterLifecycleMixin() throws Exception {
        List<String> loaded = new QzMinerEarlyMixinLoader().getMixins(Collections.<String>emptySet());
        Assert.assertTrue("early loader 必须注册 " + MIXIN_NAME + ": " + loaded,
                loaded.contains(MIXIN_NAME));

        JsonObject config = JsonResources.readResource(EARLY_CONFIG);
        Assert.assertTrue("early mixin 清单必须包含 mixins 数组", JsonResources.hasArray(config, "mixins"));
        Set<String> declared = JsonResources.arrayEntrySet(config, "mixins");
        Assert.assertTrue("early mixin 配置必须声明 " + MIXIN_NAME + ": " + declared,
                declared.contains(MIXIN_NAME));
    }

    @Test
    public void disconnectMixinAlsoRemapsVanillaMethodNames() throws Exception {
        int injections = 0;
        for (Method method : MixinNetHandlerPlayServer.class.getDeclaredMethods()) {
            Inject inject = method.getAnnotation(Inject.class);
            if (inject == null) {
                continue;
            }
            injections++;
            Assert.assertTrue("原版目标必须走 refmap 重映射（remap 显式关闭后 SRG selector 不会被映射）: "
                    + method.getName(), inject.remap());
        }
        Assert.assertTrue("断开注入点必须存在", injections > 0);
    }

}
