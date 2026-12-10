package club.heiqi.qz_miner.chain.client.render;

import java.util.Arrays;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.chain.client.ChainPreviewMesh;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.VisualParameters;
import club.heiqi.qz_miner.chain.planner.ChainTarget;

/** 验证实际颜色流的面明暗、视角独立性与 recolor 一致性；GLSL 消费另由宿主实机验收。 */
public class ChainPreviewFaceShadingTest {

    private static final float BASE_RED = 0.25F;
    private static final float BASE_GREEN = 0.9F;
    private static final float BASE_BLUE = 1.0F;

    /** 单目标 cube：6 个面 × 4 顶点 = 24 顶点，足以覆盖整张亮度表。 */
    private static List<ChainTarget> targets() {
        return Arrays.asList(new ChainTarget(0, 0, 0));
    }

    private static ChainPreviewMesh build(List<ChainTarget> targets, boolean faceShading, double cameraX) {
        return new ChainPreviewMeshBuilder().build(
            targets,
            new VisualParameters(cameraX, 0.5D, 0.5D, 2.0D, 6.0D, 0.78F, 0.15F, 0.045F,
                false, 0.0F, faceShading));
    }

    /** 显式关闭面明暗时，颜色流逐位保留基线常量；配置默认由 schema 用例验证。 */
    @Test
    public void disabledKeepsBaselineColorStreamBitIdentical() {
        Assert.assertFalse("DrawPlan 基线档必须关闭",
            ChainPreviewDrawPlan.Visuals.BASELINE.isFaceShadingEnabled());
        Assert.assertFalse("VisualParameters 简化构造必须关闭",
            new VisualParameters(0.5D, 0.5D, 0.5D, 2.0D, 6.0D, 0.78F, 0.15F, 0.045F)
                .isFaceShadingEnabled());

        float[] colors = build(targets(), false, 0.5D).getColors();
        Assert.assertTrue("颜色流不得为空", colors.length > 0);
        for (int offset = 0; offset < colors.length; offset += 4) {
            Assert.assertEquals("关闭档 R 必须逐位等于基线",
                Float.floatToIntBits(BASE_RED), Float.floatToIntBits(colors[offset]));
            Assert.assertEquals("关闭档 G 必须逐位等于基线",
                Float.floatToIntBits(BASE_GREEN), Float.floatToIntBits(colors[offset + 1]));
            Assert.assertEquals("关闭档 B 必须逐位等于基线",
                Float.floatToIntBits(BASE_BLUE), Float.floatToIntBits(colors[offset + 2]));
        }
    }

    /** 开启档：每个顶点必须逐位等于「基色 × 独立复算系数」，且六个面都必须出现。 */
    @Test
    public void enabledMultipliesEachFaceByTheFrozenTable() {
        ChainPreviewMesh mesh = build(targets(), true, 0.5D);
        float[] vertices = mesh.getVertices();
        float[] colors = mesh.getColors();
        byte[] directions = mesh.directionArray();
        Assert.assertNotNull("测试前提：mesh 必须带方向流", directions);
        Assert.assertTrue("测试前提：方向流长度必须与顶点数匹配",
            directions.length >= vertices.length / 3 * ChainPreviewMesh.DIRECTION_BYTES_PER_VERTEX);

        int vertexCount = vertices.length / 3;
        int[] perFaceHits = new int[6];
        for (int vertex = 0; vertex < vertexCount; vertex++) {
            int directionOffset = vertex * ChainPreviewMesh.DIRECTION_BYTES_PER_VERTEX;
            float normalX = component(directions[directionOffset]);
            float normalY = component(directions[directionOffset + 1]);
            float normalZ = component(directions[directionOffset + 2]);
            float expected = independentFaceShading(normalX, normalY, normalZ);
            int colorOffset = vertex * 4;
            Assert.assertEquals("R 必须逐位等于 基色 × 独立复算系数（顶点 " + vertex + "）",
                Float.floatToIntBits(BASE_RED * expected),
                Float.floatToIntBits(colors[colorOffset]));
            Assert.assertEquals("G 必须逐位等于 基色 × 独立复算系数（顶点 " + vertex + "）",
                Float.floatToIntBits(BASE_GREEN * expected),
                Float.floatToIntBits(colors[colorOffset + 1]));
            Assert.assertEquals("B 必须逐位等于 基色 × 独立复算系数（顶点 " + vertex + "）",
                Float.floatToIntBits(BASE_BLUE * expected),
                Float.floatToIntBits(colors[colorOffset + 2]));
            perFaceHits[faceIndex(normalX, normalY, normalZ)]++;
        }
        for (int face = 0; face < perFaceHits.length; face++) {
            Assert.assertTrue("六个面都必须被覆盖（面 " + face + " 命中 " + perFaceHits[face] + " 次）",
                perFaceHits[face] > 0);
        }
    }

    /** 视角无关：换相机只改 alpha，RGB 必须逐位不变。 */
    @Test
    public void shadingIsViewIndependentAcrossCameraPositions() {
        float[] near = build(targets(), true, 0.5D).getColors();
        float[] far = build(targets(), true, -40.0D).getColors();
        Assert.assertEquals("测试前提：两种相机下顶点数必须一致", near.length, far.length);
        boolean alphaDiffers = false;
        for (int offset = 0; offset < near.length; offset += 4) {
            for (int channel = 0; channel < 3; channel++) {
                Assert.assertEquals("面朝向亮度必须与相机位置无关（通道 " + channel + "）",
                    Float.floatToIntBits(near[offset + channel]),
                    Float.floatToIntBits(far[offset + channel]));
            }
            if (Float.floatToIntBits(near[offset + 3]) != Float.floatToIntBits(far[offset + 3])) {
                alphaDiffers = true;
            }
        }
        Assert.assertTrue("测试前提：相机变化必须改变 alpha（否则本测试没区分开两者）", alphaDiffers);
    }

    /** 距离刷新（recolor）必须与全量装配用同一张表：明暗档下颜色流仍逐位一致。 */
    @Test
    public void recolorSessionReproducesShadedColorStream() {
        List<ChainTarget> targets = targets();
        ChainPreviewMeshBuilder builder = new ChainPreviewMeshBuilder();
        ChainPreviewMesh topology = build(targets, true, 0.5D);
        VisualParameters moved = new VisualParameters(-12.0D, 0.5D, 0.5D, 2.0D, 6.0D, 0.78F, 0.15F, 0.045F,
            false, 0.0F, true);
        ChainPreviewMeshBuilder.ColorBuildSession session = builder.beginRecolor(topology, moved);
        Assert.assertTrue("recolor 必须一次推进完成", session.advance(null));
        ChainPreviewMesh rebuilt = builder.build(targets, moved);
        Assert.assertArrayEquals("明暗档 recolor 必须与全量装配逐位一致",
            rebuilt.getColors(), session.getMesh().getColors(), 0.0F);
    }

    /** 验证面明暗函数的独立期望值与零方向恒等出口。 */
    @Test
    public void faceShadingTableIsBitExact() {
        assertLiteral("1.00", ChainPreviewMeshBuilder.faceShading(0.0F, 1.0F, 0.0F));
        assertLiteral("0.72", ChainPreviewMeshBuilder.faceShading(0.0F, -1.0F, 0.0F));
        assertLiteral("0.90", ChainPreviewMeshBuilder.faceShading(0.0F, 0.0F, 1.0F));
        assertLiteral("0.84", ChainPreviewMeshBuilder.faceShading(0.0F, 0.0F, -1.0F));
        assertLiteral("0.78", ChainPreviewMeshBuilder.faceShading(1.0F, 0.0F, 0.0F));
        assertLiteral("0.78", ChainPreviewMeshBuilder.faceShading(-1.0F, 0.0F, 0.0F));
        Assert.assertEquals("零方向必须恒等（不得压暗无方向顶点）",
            Float.floatToIntBits(1.0F), Float.floatToIntBits(ChainPreviewMeshBuilder.faceShading(0.0F, 0.0F, 0.0F)));
    }

    /** 将独立期望值转换为单精度后，逐位比较实际亮度系数。 */
    private static void assertLiteral(String literal, float actual) {
        Assert.assertEquals("亮度系数必须逐位等于期望值 " + literal,
            Float.floatToIntBits(Float.parseFloat(literal)), Float.floatToIntBits(actual));
    }

    /** 独立复算（不复用生产函数）：面法线 → 亮度系数。 */
    private static float independentFaceShading(float normalX, float normalY, float normalZ) {
        if (normalY > 0.5F) {
            return 1.00F;
        }
        if (normalY < -0.5F) {
            return 0.72F;
        }
        if (normalZ > 0.5F) {
            return 0.90F;
        }
        if (normalZ < -0.5F) {
            return 0.84F;
        }
        if (normalX > 0.5F || normalX < -0.5F) {
            return 0.78F;
        }
        return 1.00F;
    }

    /** 面下标：+Y=0、−Y=1、+Z=2、−Z=3、+X=4、−X=5；零方向归到 +Y（复用同一格计数）。 */
    private static int faceIndex(float normalX, float normalY, float normalZ) {
        if (normalY > 0.5F) {
            return 0;
        }
        if (normalY < -0.5F) {
            return 1;
        }
        if (normalZ > 0.5F) {
            return 2;
        }
        if (normalZ < -0.5F) {
            return 3;
        }
        if (normalX > 0.5F) {
            return 4;
        }
        if (normalX < -0.5F) {
            return 5;
        }
        return 0;
    }

    /** 方向字节 → 浮点分量（归一化 byte 的 ±{@link ChainPreviewMesh#DIRECTION_UNIT} 还原为 ±1）。 */
    private static float component(byte directionByte) {
        if (directionByte > 0) {
            return 1.0F;
        }
        return directionByte < 0 ? -1.0F : 0.0F;
    }
}
