package club.heiqi.qz_miner.chain.interaction;

import org.junit.Assert;
import org.junit.Test;

import net.minecraft.util.Vec3;

/** 共享右键射线的姿态、视线与缺失玩家拒绝行为。 */
public class InteractionRayTraceTest {

    /** MathHelper 查表量化会让「应为 0」的方向分量留下约 1e-4 残差（数值经 Python 验算）。 */
    private static final double LOOK_TOLERANCE = 1.0E-3D;

    /** Item 右键语义固定取当前帧：partialTicks=1 时插值结果就是当前值。 */
    @Test
    public void poseInterpolationFollowsItemPoseSemantics() {
        Assert.assertEquals("partialTicks=1 必须取当前角度",
                30.0F, InteractionRayTrace.interpolateAngle(0.0F, 30.0F, 1.0F), 0.0F);
        Assert.assertEquals("半帧插值必须线性",
                15.0F, InteractionRayTrace.interpolateAngle(0.0F, 30.0F, 0.5F), 0.0F);
        Assert.assertEquals("partialTicks=1 必须取当前坐标",
                64.0D, InteractionRayTrace.interpolatePosition(0.0D, 64.0D, 1.0F), 0.0D);
        Assert.assertEquals("半帧插值必须线性",
                32.0D, InteractionRayTrace.interpolatePosition(0.0D, 64.0D, 0.5F), 0.0D);
    }

    /** 眼高偏移只在 remote 侧扣掉默认眼高（视角跟随手持物），服务端取完整眼高。 */
    @Test
    public void eyeHeightOffsetOnlyTrimsDefaultHeightOnRemoteSide() {
        Assert.assertEquals("remote 侧必须扣掉默认眼高",
                0.18D, InteractionRayTrace.eyeHeightOffset(true, 1.8D, 1.62D), 1.0E-9D);
        Assert.assertEquals("服务端必须取完整眼高",
                1.8D, InteractionRayTrace.eyeHeightOffset(false, 1.8D, 1.62D), 0.0D);
    }

    /** yaw/pitch → 视线向量必须符合 Minecraft 约定：yaw=0 朝 +Z、yaw=90 朝 -X、pitch=90 朝下。 */
    @Test
    public void lookVectorFollowsMinecraftYawPitchConvention() {
        Vec3 forward = InteractionRayTrace.lookVector(0.0F, 0.0F);
        Assert.assertEquals(0.0D, forward.xCoord, LOOK_TOLERANCE);
        Assert.assertEquals(0.0D, forward.yCoord, 0.0D);
        Assert.assertEquals(1.0D, forward.zCoord, 0.0D);

        Vec3 west = InteractionRayTrace.lookVector(90.0F, 0.0F);
        Assert.assertEquals(-1.0D, west.xCoord, 0.0D);
        Assert.assertEquals(0.0D, west.zCoord, LOOK_TOLERANCE);

        Vec3 down = InteractionRayTrace.lookVector(0.0F, 90.0F);
        Assert.assertEquals(-1.0D, down.yCoord, 0.0D);
        Assert.assertEquals(0.0D, down.xCoord, LOOK_TOLERANCE);
        Assert.assertEquals(0.0D, down.zCoord, LOOK_TOLERANCE);
    }

    /** 终点 = 眼位 + 视线 × reach。 */
    @Test
    public void endPointExtendsEyeAlongLookVector() {
        Vec3 end = InteractionRayTrace.endPoint(
                Vec3.createVectorHelper(1.0D, 2.0D, 3.0D), 0.0F, 0.0F, 5.0D);

        Assert.assertEquals(1.0D, end.xCoord, LOOK_TOLERANCE);
        Assert.assertEquals(2.0D, end.yCoord, 0.0D);
        Assert.assertEquals(8.0D, end.zCoord, 0.0D);
    }

    /** 玩家或世界缺失必须返回 null，不得抛异常（纯 JVM 可达路径）。 */
    @Test
    public void traceFailsClosedWithoutPlayerOrWorld() {
        Assert.assertNull(InteractionRayTrace.trace(null, 5.0D, true));
    }

}
