package club.heiqi.qz_miner.compat.adapter.gregtech;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

/** GT 反射能力档案的 headless 边界测试。 */
public class GregTechCableCompatAdapterTest {

    /** GT 核心类型不存在属于正常未安装，不产生降级 WARN。 */
    @Test
    public void missingGregTechCoreIsNormalAbsence() {
        CountingDiagnostic diagnostic = new CountingDiagnostic();
        GregTechCableCompatAdapter.CapabilityProfile profile =
            GregTechCableCompatAdapter.CapabilityProfile.resolve(name -> null, diagnostic);
        assertFalse(new GregTechCableCompatAdapter(profile).isAvailable());
        assertEquals("NO_GT", profile.selectedProfile);
        assertTrue(profile.missingCapabilities.isEmpty());
        assertEquals(0, diagnostic.warningCount);
    }

    /** GT 核心存在但必需类型缺失时，初始化只汇总告警一次。 */
    @Test
    public void missingRequiredTypesWarnOnceDuringInitialization() {
        CountingDiagnostic diagnostic = new CountingDiagnostic();
        GregTechCableCompatAdapter.CapabilityProfile profile = GregTechCableCompatAdapter.CapabilityProfile.resolve(
            name -> name.equals("gregtech.api.GregTechAPI") ? Object.class : null, diagnostic);
        assertFalse(profile.complete);
        assertEquals("GT_REFLECTION_DEGRADED", profile.selectedProfile);
        assertFalse(profile.missingCapabilities.isEmpty());
        assertEquals(1, diagnostic.warningCount);
        assertEquals(profile.missingCapabilities, diagnostic.missingCapabilities);
    }

    /** 成员签名不匹配时报告缺失能力，返回的清单不可变。 */
    @Test(expected = UnsupportedOperationException.class)
    public void missingMembersAreReportedByImmutableCapabilityList() {
        CountingDiagnostic diagnostic = new CountingDiagnostic();
        GregTechCableCompatAdapter.CapabilityProfile profile = GregTechCableCompatAdapter.CapabilityProfile.resolve(
            name -> Object.class, diagnostic);
        assertEquals(1, diagnostic.warningCount);
        assertFalse(profile.missingCapabilities.isEmpty());
        assertEquals("降级诊断必须报告档案中的缺失能力",
            profile.missingCapabilities, diagnostic.missingCapabilities);
        profile.missingCapabilities.add("unexpected");
    }

    private static final class CountingDiagnostic implements GregTechCableCompatAdapter.ProfileDiagnostic {
        int warningCount;
        List<String> missingCapabilities;

        @Override
        public void degraded(String selectedProfile, List<String> missingCapabilities) {
            warningCount++;
            this.missingCapabilities = missingCapabilities;
        }
    }
}
