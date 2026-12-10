package club.heiqi.qz_miner.chain.client.render;

import java.lang.reflect.Field;

import org.junit.Assert;
import org.junit.Test;

/**
 * 按数值验证 plan 原点换基与相机扭曲判据，按真实调用验证矩阵失败锁存、诊断和 ensureReady 后果链。
 * RenderManager 的 lwjgl3ify 初始化及 GL 上下文使完整读回、相乘、上传链在离线环境不可达，该链另经实机确认。
 */
public class ChainPreviewShaderMatrixSourceTest {

    /** 自检失败（一次性 unavailable）之后 ensureReady 必须一直返回 false，renderer 据此永久回退。 */
    @Test
    public void unavailableSelfCheckResultKeepsEnsureReadyFalse() throws Exception {
        ChainPreviewShaderBackend backend = new ChainPreviewShaderBackend();
        setField(backend, "initialized", Boolean.TRUE);
        setField(backend, "unavailable", Boolean.TRUE);
        setField(backend, "failureReason", "FFP 矩阵栈平移列模长 0.0 与期望 4.079 不符");
        setField(backend, "matrixSourceFailure", "FFP 矩阵栈平移列模长 0.0 与期望 4.079 不符");

        Assert.assertFalse("自检失败后必须恒返回 false（不每帧重试）", backend.ensureReady());
        Assert.assertFalse("重复调用必须仍为 false", backend.ensureReady());

        String described = backend.describe();
        Assert.assertTrue("失败原因必须进 describe: " + described, described.contains("failure="));
        Assert.assertTrue("矩阵来源必须是可读诊断: " + described, described.contains("matrix=untrusted("));
    }

    /** 未自检前 describe 必须显式标出「未检查」，不得让读者误以为矩阵已验证。 */
    @Test
    public void describeMarksMatrixSourceUncheckedBeforeFirstDraw() {
        ChainPreviewShaderBackend backend = new ChainPreviewShaderBackend();
        Assert.assertTrue("未自检时必须标 unchecked: " + backend.describe(),
                backend.describe().contains("matrix=unchecked"));
    }

    /**
     * 相机相对 origin 必须取 plan 的 origin，且在 double 域相减。
     *
     * <p>断言打在 {@link ChainPreviewShaderBackend#originRelativeTo} 的<b>数值</b>上：函数的入参只有
     * plan 与相机世界坐标，源码里不再存在「上传期缓存的 origin」这条岔路（T48c-A 的语义分叉根因）；
     * 「上传期缓存」的回归表现为「换 plan 而 uniform 值不变」——本用例用两个 origin 不同的 plan
     * 证明取值确实跟着 plan 走。</p>
     *
     * <p>double 域不是形式主义：float 在 3e7 处的间距是 4，30M 级坐标下相减会把 0.75 格算成 0
     * （表型是整链相对方块抖动）。</p>
     */
    @Test
    public void originRelativeComesFromPlanOriginInDoubleDomain() {
        double[] out = new double[3];

        ChainPreviewShaderBackend.originRelativeTo(planWithOrigin(10, 64, -3), 1.5D, 2.5D, 3.5D, out);
        Assert.assertEquals(8.5D, out[0], 0.0D);
        Assert.assertEquals(61.5D, out[1], 0.0D);
        Assert.assertEquals(-6.5D, out[2], 0.0D);

        ChainPreviewDrawPlan moved = planWithOrigin(11, 64, -3);
        ChainPreviewShaderBackend.originRelativeTo(moved, 1.5D, 2.5D, 3.5D, out);
        Assert.assertEquals("取值必须跟着 plan 的 origin 走（不得来自任何缓存）", 9.5D, out[0], 0.0D);
        Assert.assertEquals(61.5D, out[1], 0.0D);
        Assert.assertEquals(-6.5D, out[2], 0.0D);

        // 大世界坐标：差值必须精确（float 域相减会把 -0.75 / 1.5 算成 0.0 / 2.0）
        ChainPreviewShaderBackend.originRelativeTo(planWithOrigin(30000000, -30000000, 30000000),
                30000000.75D, -29999999.25D, 29999998.5D, out);
        Assert.assertEquals("不得丢掉亚格精度", -0.75D, out[0], 0.0D);
        Assert.assertEquals(-0.75D, out[1], 0.0D);
        Assert.assertEquals(1.5D, out[2], 0.0D);
    }

    /** 调用矩阵失败出口，验证锁存原因、describe 诊断与后续 ensureReady=false 的真实结果。 */
    @Test
    public void matrixFailureLatchMakesBackendUnavailableAndObservable() throws Exception {
        ChainPreviewShaderBackend backend = new ChainPreviewShaderBackend();
        java.lang.reflect.Method latch = ChainPreviewShaderBackend.class
                .getDeclaredMethod("markMatrixSourceUntrusted", String.class);
        latch.setAccessible(true);
        String reason = "FFP 矩阵栈平移列模长 0.0 与期望 4.079 不符";
        latch.invoke(backend, reason);

        String described = backend.describe();
        Assert.assertTrue("矩阵来源必须标成不可信并带原因: " + described,
                described.contains("matrix=untrusted(" + reason + ")"));
        Assert.assertTrue("失败原因必须同时进 failure（describe 可观测）: " + described,
                described.contains("failure="));
        Assert.assertFalse("一次性不可用后 ensureReady() 必须返回 false（renderer 据此回退 legacy）",
                backend.ensureReady());
        Assert.assertFalse("重复调用必须仍为 false（不每帧重试）", backend.ensureReady());
    }

    /** 指定 origin 的 plan（已 sanitize：可见索引范围 = 索引数）。 */
    private static ChainPreviewDrawPlan planWithOrigin(int originX, int originY, int originZ) {
        return new ChainPreviewDrawPlan(
                0, 12, null, ChainPreviewDrawPlan.Visuals.BASELINE,
                ChainPreviewDrawPlan.SEMANTIC_MASK_ALL,
                originX, originY, originZ, 8, false, 0, 0L, 0L).sanitized();
    }

    /**
     * T48c-C 第 1 条：必备 uniform 缺失必须让程序不可用，而不是静默拿零矩阵绘制。
     *
     * <p>真机后果：{@code uModelViewProjection} 若缺失，shader 用默认零矩阵把顶点全塌到原点，
     * 而后端的自检读的是<b>驱动矩阵</b>（不是 uniform 值）⇒ 自检照样通过 ⇒「自检通过、画面全错」。</p>
     */
    @Test
    public void unlinkedProgramRejectsMissingRequiredUniforms() throws Exception {
        String[] required = ChainPreviewShaderProgram.requiredUniforms();
        ChainPreviewShaderProgram unlinked = new ChainPreviewShaderProgram();
        java.lang.reflect.Method verify = ChainPreviewShaderProgram.class
                .getDeclaredMethod("verifyRequiredUniforms");
        verify.setAccessible(true);
        try {
            verify.invoke(unlinked);
            Assert.fail("必备 uniform 全部缺失时必须抛异常（静默通过 ⇒ 零矩阵绘制且自检仍绿）");
        } catch (java.lang.reflect.InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            Assert.assertTrue("缺失必须收敛为 IllegalStateException（ensureReady 的 catch 按此收敛为不可用），实际 "
                    + cause, cause instanceof IllegalStateException);
            String message = String.valueOf(cause.getMessage());
            for (String name : required) {
                Assert.assertTrue("失败原因必须点名缺失的 " + name + "（实际：" + message + "）",
                        message.contains(name));
            }
        }
    }

    /**
     * 矩阵上传必须返回成功与否，且 location&lt;0 时不得伪装成功（T48c-C 第 1 条）。
     *
     * <p>断言打在<b>实际调用结果</b>上：非法入参（null / 长度不足）任何环境都必须 false；
     * 无 GL 上下文时 location 查不到 ⇒ 必须 false 且把「矩阵 uniform 缺失」记进诊断，
     * 而不是静默跳过让 shader 拿零矩阵绘制。</p>
     */
    @Test
    public void matrixUploadReportsFailureInsteadOfSilentSkip() {
        ChainPreviewShaderProgram program = new ChainPreviewShaderProgram();
        boolean ready = program.ensureReady();

        Assert.assertFalse("null 入参不得伪装成功", program.setModelViewProjection(null));
        Assert.assertFalse("null modelview 不得伪装成功", program.setModelView(null));
        Assert.assertFalse("长度不足不得伪装成功", program.setModelView(new float[15]));
        Assert.assertFalse("长度不足不得伪装成功（MVP）", program.setModelViewProjection(new float[3]));

        if (ready) {
            // 真机开发环境（GL 上下文可用）：必备 uniform 齐全 ⇒ 上传必须真的成功
            Assert.assertTrue("就绪后 MVP 必须上传成功", program.setModelViewProjection(new float[16]));
            Assert.assertTrue("就绪后 modelview 必须上传成功", program.setModelView(new float[16]));
        } else {
            // 无 GL 上下文：location < 0 ⇒ 必须返回 false，且缺失必须可观测
            Assert.assertFalse("location<0 必须返回 false", program.setModelViewProjection(new float[16]));
            Assert.assertFalse("location<0 必须返回 false（modelview）", program.setModelView(new float[16]));
            Assert.assertTrue("「矩阵 uniform 缺失」必须记录给 describe（不得静默）",
                    program.hasMissingMatrixUniforms());
        }
    }

    /**
     * T48c-C 第 2 条的原版相机扭曲例外：传送门/反胃时 modelview 被施加非均匀缩放，
     * 无条件刚性判据会误判并永久回退（比原缺陷更重）。
     *
     * <p>判定本体是纯函数 {@link ChainPreviewShaderBackend#cameraWarpActive(float, float)}，按数值断言：
     * <b>prev 也必须看</b>——渲染用的是两者的插值，只看当前值会漏掉首末过渡帧。读取客户端状态的那一层
     * 由反射直接调用，断言「取不到客户端状态时安全退化为 false」而不是「源码里有没有写 catch」。</p>
     */
    @Test
    public void vanillaCameraWarpWidensJudgementOnlyWhileWarping() throws Exception {
        Assert.assertTrue("timeInPortal > 0 必须视为扭曲生效",
                ChainPreviewShaderBackend.cameraWarpActive(0.5F, 0.0F));
        Assert.assertTrue("prevTimeInPortal > 0 同样必须生效（覆盖首末过渡帧）",
                ChainPreviewShaderBackend.cameraWarpActive(0.0F, 0.5F));
        Assert.assertFalse("常态不得放宽判据（否则会漏掉真实的矩阵失同步）",
                ChainPreviewShaderBackend.cameraWarpActive(0.0F, 0.0F));

        java.lang.reflect.Method warp = ChainPreviewShaderBackend.class
                .getDeclaredMethod("vanillaCameraWarpActive");
        warp.setAccessible(true);
        try {
            // 两种「取不到客户端状态」都走同一出口：thePlayer 为 null，或客户端类根本不可加载
            // （测试运行时初始化原版渲染类会抛 NoSuchMethodError）。任一情形都必须返回 false 而不是抛出。
            Assert.assertEquals("取不到客户端状态必须安全退化为 false", Boolean.FALSE, warp.invoke(null));
        } catch (java.lang.reflect.InvocationTargetException failure) {
            Assert.fail("取不到客户端状态不得抛出: " + failure.getCause());
        }
    }

    /** 程序层的矩阵 API 在任何环境下都必须安全退化：非法入参返回 false、绝不抛。 */
    @Test
    public void matrixApiDegradesSafelyWithoutGlContext() {
        ChainPreviewShaderProgram program = new ChainPreviewShaderProgram();
        program.ensureReady();

        Assert.assertFalse("输出数组长度不足必须返回 false",
                program.readCameraMatrices(new float[15], new float[16]));
        Assert.assertFalse("null 输出必须返回 false", program.readCameraMatrices(null, new float[16]));
        Assert.assertFalse("null modelview 输出必须返回 false", program.readCameraMatrices(new float[16], null));

        try {
            // 无 GL 上下文（headless CI）时读矩阵必须收敛为 false 而不是抛出。
            program.readCameraMatrices(new float[16], new float[16]);
            program.setModelViewProjection(new float[16]);
            program.setModelView(new float[16]);
            program.setModelView(null);
            program.setModelView(new float[3]);
            program.setModelViewProjection(null);
        } catch (Throwable failure) {
            Assert.fail("矩阵 API 不得向渲染帧抛出: " + failure);
        }
    }

    // ------------------------------------------------------------------ 辅助

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
