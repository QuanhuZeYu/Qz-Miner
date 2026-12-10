package club.heiqi.qz_miner.mixins;

import static org.junit.Assert.assertFalse;

import java.io.File;
import java.io.IOException;

import org.junit.Test;

import club.heiqi.qz_miner.testsupport.CompiledClasses;

/** legacy 自然矿 Mixin 的制品不静态链接可选第三方类型。 */
public class LegacyNaturalMixinStructureTest {

    /** GT Mixin 不产生第三方类型 Class 常量。 */
    @Test
    public void gtMixinDoesNotLinkOptionalClasses() throws Exception {
        assertNoOptionalClassLinks(MixinTileEntityOresLegacy.class, "gregtech/");
    }

    /** BW Mixin 不产生第三方类型 Class 常量。 */
    @Test
    public void bwMixinDoesNotLinkOptionalClasses() throws Exception {
        assertNoOptionalClassLinks(MixinBWTileEntityMetaGeneratedOreLegacy.class, "bartworks/");
    }

    private static void assertNoOptionalClassLinks(Class<?> mixin, String thirdPartyPrefix)
            throws IOException {
        File produced = CompiledClasses.forInternalName(mixin.getName().replace('.', '/'));
        for (String reference : CompiledClasses.classRefs(produced)) {
            assertFalse("不得静态链接可选第三方类型: " + reference,
                    reference.startsWith(thirdPartyPrefix));
        }
    }
}
