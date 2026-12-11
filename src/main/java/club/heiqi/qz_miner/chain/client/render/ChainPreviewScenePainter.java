package club.heiqi.qz_miner.chain.client.render;

import org.lwjgl.opengl.GL11;
import club.heiqi.qz_miner.chain.client.ChainPreviewMesh;
import club.heiqi.qz_miner.chain.client.ChainPreviewSceneUpdate;

/** 世界覆盖和编辑样例共用的页、pass 与 draw-plan 回放；调用方拥有相机矩阵和围栏。 */
public final class ChainPreviewScenePainter {
    private ChainPreviewScenePainter() {}

    public static void draw(ChainPreviewScene scene, ChainPreviewRenderBackend backend,
            ChainPreviewDrawPlan.Visuals visuals, float outlineWidth,
            double cameraX, double cameraY, double cameraZ, boolean worldCamera,
            ChainPreviewScaleCounters counters) {
        if (worldCamera) {
            backend.beginFrame();
        } else {
            backend.beginFrame(cameraX, cameraY, cameraZ);
        }
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glFrontFace(GL11.GL_CCW);
        GL11.glCullFace(GL11.GL_BACK);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glEnable(GL11.GL_BLEND);
        if (worldCamera) {
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        } else {
            // 捕获纹理的 RGB 是预乘结果，alpha 不能再乘自身。
            org.lwjgl.opengl.GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        }
        GL11.glShadeModel(GL11.GL_SMOOTH);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        ChainPreviewSceneUpdate metadata = scene.getMetadata();
        ChainPreviewDepthPass.Pass pass = ChainPreviewDepthPass.resolvePass(visuals.getDepthChannel(), outlineWidth);
        for (int index = 0; index < ChainPreviewDepthPass.stageCount(pass); index++) {
            ChainPreviewDepthPass.Stage stage = ChainPreviewDepthPass.stage(pass, index);
            if (stage.isDepthTestEnabled()) {
                GL11.glEnable(GL11.GL_DEPTH_TEST);
                GL11.glDepthFunc(stage.getDepthFunc());
            } else {
                GL11.glDisable(GL11.GL_DEPTH_TEST);
            }
            GL11.glDepthMask(stage.isDepthMaskEnabled());
            boolean shell = ChainPreviewDepthPass.isOutlineShellStage(pass, index);
            for (ChainPreviewScene.Page page : scene.pages()) {
                ChainPreviewMesh mesh = page.getMesh();
                ChainPreviewDrawPlan plan = ChainPreviewDrawPlan.derive(mesh, 0, mesh.getIndexCount(),
                    null, visuals, ChainPreviewDrawPlan.SEMANTIC_MASK_ALL, mesh.getOriginX(),
                    mesh.getOriginY(), mesh.getOriginZ(), counters.getRebuilds(), counters.getUploads())
                    .withAppearSpan(metadata == null ? -1.0F : metadata.getMaxAppearOrder())
                    .withOutlinePass(shell, shell ? outlineWidth : 0.0F)
                    .withDistanceFade(stage.isDistanceFadeEnabled());
                GL11.glPushMatrix();
                try {
                    GL11.glTranslated(mesh.getOriginX() - cameraX, mesh.getOriginY() - cameraY,
                        mesh.getOriginZ() - cameraZ);
                    backend.drawPage(page.getResource(), plan);
                } finally {
                    GL11.glPopMatrix();
                }
            }
        }
    }
}
