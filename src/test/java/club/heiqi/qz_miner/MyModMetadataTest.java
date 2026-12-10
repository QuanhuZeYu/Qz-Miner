package club.heiqi.qz_miner;

import org.junit.Assert;
import org.junit.Test;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.versioning.DefaultArtifactVersion;
import cpw.mods.fml.common.versioning.VersionRange;

/** Forge 必须拒绝不满足当前设置与 HUD 运行基线的旧宿主。 */
public class MyModMetadataTest {
    @Test
    public void runtimeDependencyRequiresUilibFive() throws Exception {
        Mod metadata = MyMod.class.getAnnotation(Mod.class);
        String declaration = metadata.dependencies();
        String prefix = "required-after:qz_uilib@";
        Assert.assertTrue(declaration.startsWith(prefix));
        String range = declaration.substring(prefix.length()).replace(";", "");
        VersionRange versions = VersionRange.createFromVersionSpec(range);
        String resolvedVersion = System.getProperty("qz.uilib.version");
        Assert.assertNotNull("Gradle 必须传入实际解析的 UILib 版本", resolvedVersion);
        Assert.assertTrue("运行声明必须接受构建使用的 UILib 组合",
                versions.containsVersion(new DefaultArtifactVersion("qz_uilib", resolvedVersion)));
        Assert.assertFalse("缺少当前设置 API 的旧 5.0 宿主必须被拒绝",
                versions.containsVersion(new DefaultArtifactVersion("qz_uilib", "5.0.0-beta5")));
        Assert.assertFalse(versions.containsVersion(new DefaultArtifactVersion("qz_uilib", "4.11.0")));
        Assert.assertFalse(versions.containsVersion(new DefaultArtifactVersion("qz_uilib", "6.0.0")));
        Assert.assertEquals("配置工厂只用字符串声明，FML 在客户端按需加载",
                "club.heiqi.qz_miner.client.settings.MinerConfigGuiFactory", metadata.guiFactory());
    }
}
