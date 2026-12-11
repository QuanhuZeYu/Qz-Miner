package club.heiqi.qz_miner.chain.client.render;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import club.heiqi.qz_miner.chain.client.ChainPreviewMesh;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder;
import club.heiqi.qz_miner.chain.client.ChainPreviewSceneUpdate;
import club.heiqi.qz_miner.chain.client.ChainPreviewVisualSettings;
import club.heiqi.qz_miner.chain.planner.ChainTarget;
import club.heiqi.uilib.host.client.gl.GlHostSurfaceRenderer;
import club.heiqi.uilib.host.client.gl.GlHostSurfaceTarget;
import club.heiqi.uilib.ui.scene.surface.HostSurfaceContent;

/** 独立编辑样例；只读纯内容，不登记世界事件、不访问活动预览或发布配置。 */
public final class ChainPreviewSampleRenderer implements GlHostSurfaceRenderer {
    private final ChainPreviewMeshBuilder builder = new ChainPreviewMeshBuilder();
    private final ChainPreviewScene scene = new ChainPreviewScene();
    private final ChainPreviewScaleCounters counters = new ChainPreviewScaleCounters();
    private final WorldOverlayBackend overlay = new WorldOverlayBackend(counters);
    private ChainPreviewRenderBackend backend;
    private ChainPreviewVisualSettings settings;
    private Map<String, Object> visualValues;
    private String configured = "";
    private String sample = "";
    private double cameraX = Double.NaN;
    private double cameraY;
    private double cameraZ;
    private boolean shaderFailed;
    private boolean unavailable;
    private long resourceRevision = Long.MIN_VALUE;
    private long revision;
    private volatile String status = "";

    public String status() {
        return status;
    }

    public String statusFor(ChainPreviewVisualSettings expected, long resources) {
        return settings != null && settings.equals(expected) && resourceRevision == resources ? status : "";
    }

    @Override
    @SuppressWarnings("unchecked")
    public void render(HostSurfaceContent content, GlHostSurfaceTarget target) {
        Map<String, Object> frame = content.payload.values();
        long nextResources = ((Number) frame.get("resources")).longValue();
        boolean resourcesChanged = nextResources != resourceRevision;
        Map<String, Object> values = (Map<String, Object>) frame.get("visuals");
        boolean styleChanged = !values.equals(visualValues);
        if (styleChanged) {
            settings = ChainPreviewVisualSettings.fromValues(values);
            visualValues = values;
        }
        double yaw = number(frame, "yaw");
        double pitch = number(frame, "pitch");
        double distance = number(frame, "distance");
        double radiansYaw = Math.toRadians(yaw);
        double radiansPitch = Math.toRadians(pitch);
        double x = 2.5D - Math.sin(radiansYaw) * Math.cos(radiansPitch) * distance;
        double y = 1.5D + Math.sin(radiansPitch) * distance;
        double z = 0.5D + Math.cos(radiansYaw) * Math.cos(radiansPitch) * distance;
        String nextSample = (String) frame.get("sample");
        boolean rebuild = styleChanged || resourcesChanged || !nextSample.equals(sample)
            || x != cameraX || y != cameraY || z != cameraZ;
        try (ChainPreviewGlFences.Frame ignored = overlay.beginFrame()) {
            if (resourcesChanged) {
                releaseBackend();
                overlay.markResourcesDirty("settings-preview");
                overlay.consumeResourceReload();
                resourceRevision = nextResources;
                shaderFailed = false;
                unavailable = false;
            }
            if (!ready()) {
                return;
            }
            if (rebuild) {
                cameraX = x;
                cameraY = y;
                cameraZ = z;
                sample = nextSample;
                updateScene();
            }
            scene.advance(backend, counters);
            int oldMode = GL11.glGetInteger(GL11.GL_MATRIX_MODE);
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPushMatrix();
            GL11.glLoadIdentity();
            double near = 0.05D;
            double top = near * Math.tan(Math.toRadians(42.0D) / 2.0D);
            double right = top * target.pixelWidth / Math.max(1.0D, target.pixelHeight);
            GL11.glFrustum(-right, right, -top, top, near, 512.0D);
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPushMatrix();
            try {
                GL11.glLoadIdentity();
                GL11.glRotatef((float) pitch, 1.0F, 0.0F, 0.0F);
                GL11.glRotatef((float) yaw, 0.0F, 1.0F, 0.0F);
                if (Boolean.TRUE.equals(frame.get("occluder"))) {
                    drawOccluder(((Number) frame.get("wallColor")).intValue());
                }
                ChainPreviewDrawPlan.Visuals visuals = settings.drawVisuals()
                    .withAnimationU(((Number) frame.get("animationU")).floatValue())
                    .withFadeAlpha(((Number) frame.get("fadeAlpha")).floatValue());
                ChainPreviewScenePainter.draw(scene, backend, visuals, settings.getOutlineWidthPx(),
                    cameraX, cameraY, cameraZ, false, counters);
                // 按需视口没有无条件下一世界帧；同帧只允许一次生产策略回退，不持续重试。
                if (!backend.ensureReady() && ready()) {
                    cameraX = x;
                    cameraY = y;
                    cameraZ = z;
                    updateScene();
                    scene.advance(backend, counters);
                    ChainPreviewScenePainter.draw(scene, backend, visuals, settings.getOutlineWidthPx(),
                        cameraX, cameraY, cameraZ, false, counters);
                }
            } finally {
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                GL11.glPopMatrix();
                GL11.glMatrixMode(GL11.GL_PROJECTION);
                GL11.glPopMatrix();
                GL11.glMatrixMode(oldMode);
            }
        }
    }

    private boolean ready() {
        String requested = settings.getRenderBackendId();
        if (!configured.equals(requested)) {
            releaseBackend();
            shaderFailed = false;
            unavailable = false;
            configured = requested;
        }
        if (unavailable) {
            return false;
        }
        ChainPreviewOverlayPath.Decision decision = overlay.planPath(requested, shaderFailed);
        if (!decision.isUsable()) {
            status = "unavailable";
            unavailable = true;
            return false;
        }
        if (backend == null || !backend.id().equals(decision.getBackendId())) {
            releaseBackend();
            backend = create(decision.getBackendId());
        }
        if (backend != null && backend.ensureReady()) {
            status = backend.id() + (shaderFailed ? " · fallback" : "");
            return true;
        }
        shaderFailed = true;
        releaseBackend();
        ChainPreviewOverlayPath.Decision legacy = overlay.planPath(ChainPreviewBackendSelector.LEGACY, true);
        if (!legacy.isUsable()) {
            status = "unavailable";
            unavailable = true;
            return false;
        }
        backend = create(legacy.getBackendId());
        if (backend == null || !backend.ensureReady()) {
            status = "unavailable";
            unavailable = true;
            return false;
        }
        status = backend.id() + " · fallback";
        return true;
    }

    private ChainPreviewRenderBackend create(String id) {
        if (ChainPreviewBackendSelector.LEGACY.equals(id)) {
            return new ChainPreviewLegacyBackend(overlay.glAccess());
        }
        try {
            return ChainPreviewShaderBackend.create(overlay.glAccess());
        } catch (LinkageError failure) {
            return null;
        }
    }

    private void updateScene() {
        List<ChainTarget> targets = new ArrayList<ChainTarget>();
        List<Integer> classes = new ArrayList<Integer>();
        for (int group = 0; group < 6; group++) {
            for (int step = 0; step < 2; step++) {
                int x = "cluster".equals(sample) ? group % 3 : (group % 3) * 2;
                int y = "cluster".equals(sample) ? group / 3 : (group / 3) * 2;
                targets.add(new ChainTarget(x, y, step));
                classes.add(group);
            }
        }
        Collections.reverse(targets);
        Collections.reverse(classes);
        int[] semantics = new int[classes.size()];
        for (int index = 0; index < semantics.length; index++) {
            semantics[index] = classes.get(index);
        }
        ChainPreviewMeshBuilder.BuildSession build = builder.begin(targets,
            settings.meshParameters(cameraX, cameraY, cameraZ), settings.getBarThickness(), semantics);
        build.advance(() -> false);
        ChainPreviewMesh mesh = build.getMesh();
        scene.cancelPending();
        // 小型样例只有一个空间页；前一事务的退休页仍经生产预算回收。
        while (!scene.canAcceptUpdate()) {
            scene.advance(backend, counters);
        }
        scene.accept(new ChainPreviewSceneUpdate(1L, 1, 0L, ++revision, targets.size(), revision,
            Collections.singletonList(new ChainPreviewSceneUpdate.Page(0, mesh)),
            mesh.getBlockCount(), mesh.getCulledTargetCount(), targets.size() - 1));
    }

    private void drawOccluder(int color) {
        GL20.glUseProgram(0);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthFunc(GL11.GL_LEQUAL);
        GL11.glDepthMask(true);
        GL11.glColor4f((color >>> 16 & 255) / 255.0F, (color >>> 8 & 255) / 255.0F,
            (color & 255) / 255.0F, 1.0F);
        GL11.glPushMatrix();
        GL11.glTranslated(-cameraX, -cameraY, -cameraZ);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex3d(2.0D, -0.5D, 2.3D);
        GL11.glVertex3d(3.0D, -0.5D, 2.3D);
        GL11.glVertex3d(3.0D, 3.5D, 2.3D);
        GL11.glVertex3d(2.0D, 3.5D, 2.3D);
        GL11.glEnd();
        GL11.glPopMatrix();
    }

    private static double number(Map<String, Object> values, String name) {
        return ((Number) values.get(name)).doubleValue();
    }

    private void releaseBackend() {
        overlay.dispose(backend);
        backend = null;
        scene.resetAfterBackendDispose();
        cameraX = Double.NaN;
    }

    @Override
    public void close() {
        releaseBackend();
        builder.resetLodHysteresis();
    }
}
