package club.heiqi.qz_miner.client.settings;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;
import club.heiqi.qz_miner.chain.client.ChainPreviewVisualSettings;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewAnimationClock;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewFadeController;
import club.heiqi.qz_miner.chain.client.render.ChainPreviewSampleRenderer;
import club.heiqi.qz_miner.config.ConfigSemanticValidator;
import club.heiqi.qz_miner.config.QzMinerConfigDefaults;
import club.heiqi.qz_miner.config.QzMinerConfigSchema;
import club.heiqi.uilib.host.client.gl.GlHostSurfaces;
import club.heiqi.uilib.ui.config.ConfigDocument;
import club.heiqi.uilib.ui.config.ConfigException;
import club.heiqi.uilib.ui.config.ConfigKey;
import club.heiqi.uilib.ui.config.ConfigNumberRange;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneControl;
import club.heiqi.uilib.ui.scene.control.SceneSelect;
import club.heiqi.uilib.ui.scene.control.SceneSlider;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.input.ScenePointerEvent;
import club.heiqi.uilib.ui.scene.layout.ChildPlacements;
import club.heiqi.uilib.ui.scene.layout.Constraints;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.layout.MeasuredSize;
import club.heiqi.uilib.ui.scene.layout.SceneChildMeasurer;
import club.heiqi.uilib.ui.scene.layout.SceneGeometryView;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.paint.PaintCommand;
import club.heiqi.uilib.ui.scene.paint.PaintPlanBuilder;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.surface.HostSurfaceContent;
import club.heiqi.uilib.ui.scene.surface.HostSurfacePayload;
import club.heiqi.uilib.ui.scene.text.SceneTextMeasurer;
import club.heiqi.uilib.ui.settings.SettingsColors;
import club.heiqi.uilib.ui.settings.SettingsFields;

/** 页面只读效果工作台；唯一写入口为原草稿 edit，渲染不接触配置发布和世界预览。 */
public final class MinerPreviewWorkspace {
    private static final String PREFIX = "settings.qz_miner.preview.workbench.";
    private final ScenePageContext page;
    private final MinerSettingsDraft draft;
    private final ReadableSignal<?> revision;
    private final BiConsumer<ConfigKey<?>, Object> edit;
    private final ReadableSignal<Boolean> enabled;
    private final Function<String, ReadableSignal<String>> text;
    private final MinerSettingsAppearance appearance;
    private final Signal<Boolean> baseline;
    private final Signal<Boolean> playing;
    private final Signal<Boolean> retiring;
    private final Signal<Boolean> occluder;
    private final Signal<Double> progress;
    private final Signal<Double> yaw;
    private final Signal<Double> pitch;
    private final Signal<Double> distance;
    private final Signal<String> sample;
    private final Signal<String> backend;
    private final Signal<Long> resources;
    private final Signal<Map<ConfigKey<?>, Integer>> overlay;
    private final ReadableSignal<Reading> reading;
    private final ReadableSignal<ChainPreviewVisualSettings> saved;
    private final GlHostSurfaces.Registration surface;
    private final ChainPreviewSampleRenderer renderer;
    private long playbackEpoch = Long.MIN_VALUE;

    public MinerPreviewWorkspace(ScenePageContext page, MinerSettingsDraft draft,
            ReadableSignal<?> revision, BiConsumer<ConfigKey<?>, Object> edit,
            ReadableSignal<Boolean> enabled, Function<String, ReadableSignal<String>> text,
            GlHostSurfaces surfaces) {
        this.page = page;
        this.draft = draft;
        this.revision = revision;
        this.edit = edit;
        this.enabled = enabled;
        this.text = text;
        appearance = new MinerSettingsAppearance(page);
        baseline = page.domain().signal(false);
        playing = page.domain().signal(false);
        retiring = page.domain().signal(false);
        occluder = page.domain().signal(true);
        progress = page.domain().signal(1.0D);
        yaw = page.domain().signal(-32.0D);
        pitch = page.domain().signal(18.0D);
        distance = page.domain().signal(9.0D);
        sample = page.domain().signal("palette");
        backend = page.domain().signal("");
        resources = page.domain().signal(0L);
        overlay = page.domain().signal(Collections.<ConfigKey<?>, Integer>emptyMap());
        reading = page.domain().computed(page.scope(), this::readDraft);
        saved = page.domain().computed(page.scope(), () -> {
            revision.get();
            return ChainPreviewVisualSettings.fromDocument(draft.baseline());
        });
        renderer = surfaces == null ? null : new ChainPreviewSampleRenderer();
        surface = surfaces == null ? null : surfaces.register(renderer);
        if (surface != null) {
            page.own(surface);
        }
    }

    /** 拾色手势覆盖当前草稿的局部参数；null结束覆盖，既不保存也不改动全局主题。 */
    public void previewColor(ConfigKey<?> key, Integer color) {
        if (!QzMinerConfigSchema.color(key)) {
            throw new IllegalArgumentException("此键不是预览颜色");
        }
        Map<ConfigKey<?>, Integer> next = new LinkedHashMap<ConfigKey<?>, Integer>(overlay.get());
        if (color == null) {
            next.remove(key);
        } else {
            next.put(key, color & 0xFFFFFF);
        }
        overlay.set(Collections.unmodifiableMap(next));
    }

    public void resources(long resourceRevision) {
        resources.set(resourceRevision);
    }

    public SceneNode create() {
        SceneNode root = appearance.group(t("title"), t("description")).own(appearance.scope);
        SceneNode actions = SceneAppearance.row(8);
        actions.add(appearance.button(() -> t(baseline.get() ? "saved" : "draft").get(),
            SceneCommand.of(() -> true, () -> baseline.set(!baseline.get())), SceneAppearance.Role.OUTLINE));
        actions.add(SceneSelect.create(page, () -> Arrays.asList(
            new SceneSelect.Option<String>("palette", t("palette")),
            new SceneSelect.Option<String>("cluster", t("cluster"))), sample, sample::set));
        actions.add(appearance.button(t("occluder"), SceneCommand.of(() -> true,
            () -> occluder.set(!occluder.get())), SceneAppearance.Role.OUTLINE));
        root.add(actions);
        if (surface == null) {
            root.add(appearance.label(t("unavailable"), 0.9F, true));
        } else {
            root.add(new SceneNode().control(new Viewport()).size(Size.fill(1), Size.fixed(260)).clip(true)
                .focusable(true).clickFocus(true));
        }
        root.add(appearance.label(() -> t("backend").get() + " " + backend.get(), 0.85F, true));
        root.add(appearance.label(t("capabilities"), 0.85F, true));
        root.add(appearance.error(() -> reading.get().errors.isEmpty() ? ""
            : t("invalid").get() + " " + reading.get().errors.keySet()));
        root.add(viewSlider("distance", distance, 2.0D, 128.0D, 0.1D));
        root.add(viewSlider("yaw", yaw, -180.0D, 180.0D, 1.0D));
        root.add(viewSlider("pitch", pitch, -80.0D, 80.0D, 1.0D));
        SceneNode playback = SceneAppearance.row(8);
        playback.add(appearance.button(() -> t(playing.get() ? "pause" : "play").get(),
            SceneCommand.of(() -> true, () -> {
                if (progress.get() >= 1.0D) progress.set(0.0D);
                playbackEpoch = Long.MIN_VALUE;
                playing.set(!playing.get());
            }), SceneAppearance.Role.OUTLINE));
        playback.add(appearance.button(t("replay"), SceneCommand.of(() -> true, () -> {
            progress.set(0.0D);
            playbackEpoch = Long.MIN_VALUE;
            playing.set(true);
        }), SceneAppearance.Role.OUTLINE));
        playback.add(appearance.button(() -> t(retiring.get() ? "exit" : "enter").get(),
            SceneCommand.of(() -> true, () -> {
                retiring.set(!retiring.get());
                progress.set(0.0D);
                playbackEpoch = Long.MIN_VALUE;
            }), SceneAppearance.Role.OUTLINE));
        root.add(playback);
        root.add(SceneSlider.create(page, () -> new SceneSlider.Model(0.0D, 1.0D, 0.001D,
            progress.get(), true), this::seek, this::seek));
        root.add(appearance.label(t("curve"), 1.0F, false));
        root.add(appearance.label(t("curveHint"), 0.85F, true));
        root.add(new SceneNode().control(new Curve()).size(Size.fill(1), Size.fixed(150)).clip(true)
            .focusable(true).clickFocus(true).bind(NodeBinding.value(enabled, SceneNode::enabled)));
        for (ConfigKey<Double> key : curveKeys()) {
            String shortName = key.name().substring(key.name().indexOf('.') + 1);
            root.add(new SettingsFields(page).number(text.apply("config.qz_miner." + shortName + ".label"), () -> "", () -> {
                revision.get();
                return String.valueOf(draft.value(key));
            }, value -> edit.accept(key, value), QzMinerConfigSchema.numberRange(key),
                0.01D, false, enabled, () -> reading.get().errors.getOrDefault(key.name(), "")));
        }
        return root;
    }

    private SceneNode viewSlider(String name, Signal<Double> value, double min, double max, double step) {
        SceneNode row = SceneAppearance.column(4);
        row.add(appearance.label(() -> t(name).get() + " " + String.format(java.util.Locale.ROOT,
            "%.1f", value.get()), 0.85F, true));
        row.add(SceneSlider.create(page, () -> new SceneSlider.Model(min, max, step, value.get(), true),
            value::set, value::set));
        return row;
    }

    private void seek(double value) {
        playing.set(false);
        progress.set(value);
        playbackEpoch = Long.MIN_VALUE;
    }

    private ReadableSignal<String> t(String name) {
        return text.apply(PREFIX + name);
    }

    private static List<ConfigKey<Double>> curveKeys() {
        return Arrays.asList(QzMinerConfigSchema.CLIENT_PREVIEW_ALPHA_FADE_START_RADIUS,
            QzMinerConfigSchema.CLIENT_PREVIEW_ALPHA_FADE_END_RADIUS,
            QzMinerConfigSchema.CLIENT_PREVIEW_ALPHA_START_VALUE,
            QzMinerConfigSchema.CLIENT_PREVIEW_ALPHA_END_VALUE);
    }

    private Reading readDraft() {
        revision.get();
        Map<ConfigKey<?>, Object> updates = new LinkedHashMap<ConfigKey<?>, Object>();
        Map<String, String> errors = new LinkedHashMap<String, String>();
        for (ConfigKey<?> key : QzMinerConfigSchema.SCHEMA.keys()) {
            if (!key.name().startsWith("client.clientPreview")) continue;
            try {
                Object value = draft.value(key);
                if (key.defaultValue() instanceof Double && value instanceof String) {
                    value = QzMinerConfigSchema.color(key) ? Double.valueOf(SettingsColors.parseRgb((String) value))
                        : Double.valueOf((String) value);
                }
                updates.put(key, value);
            } catch (IllegalArgumentException failure) {
                errors.put(key.name(), failure.getMessage());
            }
        }
        ConfigDocument candidate = checkedPreview(updates, errors);
        // 只把视觉字段应用到合法基线；无关规则的草稿错误不参与这个只读投影。
        Map<String, String> cross = ConfigSemanticValidator.validatePreview(candidate).errors();
        if (!cross.isEmpty()) {
            for (ConfigKey<?> key : updates.keySet()) {
                if (cross.containsKey(key.name())) {
                    errors.put(key.name(), cross.get(key.name()));
                    updates.put(key, draft.baseline().get(key));
                }
            }
            candidate = draft.baseline().withAll(updates);
        }
        Map<ConfigKey<?>, Integer> colorPreview = overlay.get();
        if (!colorPreview.isEmpty()) {
            Map<ConfigKey<?>, Object> colors = new LinkedHashMap<ConfigKey<?>, Object>();
            for (Map.Entry<ConfigKey<?>, Integer> entry : colorPreview.entrySet()) {
                colors.put(entry.getKey(), entry.getValue().doubleValue());
            }
            colors.put(QzMinerConfigSchema.CLIENT_PREVIEW_COLOR_SOURCE, "config");
            candidate = candidate.withAll(colors);
        }
        return new Reading(ChainPreviewVisualSettings.fromDocument(candidate), errors);
    }

    private ConfigDocument checkedPreview(Map<ConfigKey<?>, Object> updates, Map<String, String> errors) {
        // 正常输入只构建一次文档；非法键按原 schema 给出的结构化路径移除，保留其它草稿字段。
        int remaining = updates.size();
        while (remaining-- >= 0) {
            try {
                return draft.baseline().withAll(updates);
            } catch (ConfigException failure) {
                ConfigKey<?> key = QzMinerConfigSchema.key(failure.path());
                if (key == null || !updates.containsKey(key)) {
                    throw failure;
                }
                errors.put(key.name(), failure.getMessage());
                updates.remove(key);
            }
        }
        throw new IllegalStateException("预览字段校验没有收敛");
    }

    private ChainPreviewVisualSettings selected() {
        return baseline.get() ? saved.get() : reading.get().settings;
    }

    private HostSurfaceContent frame() {
        ChainPreviewVisualSettings settings = selected();
        boolean animate = ChainPreviewFadeController.isFadeEnabled(settings.getAnimationId(),
            settings.getAnimationDurationMs());
        float cursor = progress.get().floatValue();
        Map<String, Object> values = new LinkedHashMap<String, Object>();
        values.put("visuals", settings.values());
        values.put("yaw", yaw.get());
        values.put("pitch", pitch.get());
        values.put("distance", distance.get());
        values.put("sample", sample.get());
        values.put("occluder", occluder.get());
        values.put("wallColor", page.theme().get().button);
        values.put("resources", resources.get());
        values.put("animationU", animate && !retiring.get() ? cursor : 1.0F);
        values.put("fadeAlpha", animate
            ? ChainPreviewFadeController.alphaForProgress(cursor, retiring.get()) : retiring.get() ? 0.0F : 1.0F);
        return surface.content(resources.get(), HostSurfacePayload.of(values));
    }

    private abstract class Control implements SceneControl {
        @Override public MeasuredSize measure(SceneNode node, Constraints constraints, SceneTextMeasurer text) {
            return new MeasuredSize(Math.min(420, constraints.availableWidth), 150);
        }
        @Override public ChildPlacements arrange(SceneNode node, LayoutBox box, SceneChildMeasurer children) {
            return new ChildPlacements(Collections.emptyList());
        }
        // 画布同样先声明内部命中目标，再由共同路由建立唯一捕获；capturesPointer 本身不赋予命中资格。
        @Override
        public Object pointerTarget(SceneNode node, SceneGeometryView geometry, int x, int y) {
            SceneGeometryView.Entry entry = geometry.get(node);
            return entry != null && entry.box.contains(x, y) ? this : null;
        }

        @Override
        public boolean pointerTargetValid(SceneNode node, Object target) {
            return target == this;
        }

        @Override public boolean capturesPointer() { return true; }
        @Override public boolean cancelCaptureOnEscape(SceneNode node) { return true; }
    }

    private final class Viewport extends Control {
        private final ReadableSignal<HostSurfaceContent> content = page.domain().computed(page.scope(),
            MinerPreviewWorkspace.this::frame);
        private boolean dragging;
        private int lastX;
        private int lastY;
        private long inputDeadline;
        private ChainPreviewVisualSettings receivedSettings;
        private long receivedResources = Long.MIN_VALUE;
        @Override public List<ReadableSignal<?>> paintDependencies(SceneNode node) {
            return Arrays.asList(content, page.theme());
        }
        @Override public long nextInputNanos(SceneNode node) {
            boolean pending = !selected().equals(receivedSettings) || resources.get() != receivedResources;
            return playing.get() || pending ? inputDeadline : Long.MAX_VALUE;
        }
        @Override public void inputFrame(SceneNode node, SceneGeometryView geometry, long now) {
            inputDeadline = now + 16_000_000L;
            ChainPreviewVisualSettings expected = selected();
            long expectedResources = resources.get();
            String actual = renderer.statusFor(expected, expectedResources);
            if (!actual.isEmpty()) {
                backend.set(actual);
                receivedSettings = expected;
                receivedResources = expectedResources;
            }
            if (!playing.get()) return;
            int duration = Math.max(1, selected().getAnimationDurationMs());
            if (playbackEpoch == Long.MIN_VALUE) {
                playbackEpoch = now - (long) (progress.get() * duration * 1_000_000.0D);
            }
            double cursor = ChainPreviewAnimationClock.progressFor(now - playbackEpoch, duration);
            progress.set(cursor);
            if (cursor >= 1.0D) playing.set(false);
        }
        @Override public void pointer(SceneNode node, ScenePointerEvent event, SceneGeometryView geometry) {
            if (event.kind == ScenePointerEvent.Kind.DOWN && event.button == 0) {
                dragging = true;
                lastX = event.x;
                lastY = event.y;
            } else if (event.kind == ScenePointerEvent.Kind.MOVE && dragging) {
                yaw.set(Math.max(-180.0D, Math.min(180.0D, yaw.get() + (event.x - lastX) * 0.5D)));
                pitch.set(Math.max(-80.0D, Math.min(80.0D, pitch.get() + (event.y - lastY) * 0.5D)));
                lastX = event.x;
                lastY = event.y;
            } else if (event.kind == ScenePointerEvent.Kind.UP || event.kind == ScenePointerEvent.Kind.CANCEL) {
                dragging = false;
            }
        }
        @Override public void captureLost(SceneNode node) { dragging = false; }
        @Override public void paint(SceneNode node, SceneGeometryView geometry, PaintPlanBuilder target) {
            SceneGeometryView.Entry entry = geometry.get(node);
            if (entry == null || entry.box.width <= 0 || entry.box.height <= 0) return;
            target.add(PaintCommand.rect(entry.box, entry.clip, page.theme().get().panel));
            target.add(PaintCommand.hostSurface(entry.box, entry.clip, content.get()));
        }
    }

    private final class Curve extends Control {
        private int dragging = -1;
        private double dragExtent;
        @Override public List<ReadableSignal<?>> paintDependencies(SceneNode node) {
            return Arrays.asList(reading, saved, page.theme(), enabled);
        }
        private double extent() {
            if (dragging >= 0) return dragExtent;
            return Math.max(1.0D, Math.max(reading.get().settings.getAlphaFadeEndRadius(),
                saved.get().getAlphaFadeEndRadius()) * 1.2D);
        }
        private LayoutBox plot(LayoutBox box) {
            return new LayoutBox(box.x + 14, box.y + 12, Math.max(1, box.width - 28), Math.max(1, box.height - 24));
        }
        @Override public void pointer(SceneNode node, ScenePointerEvent event, SceneGeometryView geometry) {
            if (!enabled.get()) return;
            SceneGeometryView.Entry entry = geometry.get(node);
            if (entry == null) return;
            LayoutBox box = plot(entry.box);
            ChainPreviewVisualSettings style = reading.get().settings;
            if (event.kind == ScenePointerEvent.Kind.DOWN && event.button == 0) {
                dragExtent = extent();
                double x0 = box.x + style.getAlphaFadeStartRadius() / extent() * box.width;
                double y0 = box.y + (1.0D - style.getAlphaStartValue()) * box.height;
                double x1 = box.x + style.getAlphaFadeEndRadius() / extent() * box.width;
                double y1 = box.y + (1.0D - style.getAlphaEndValue()) * box.height;
                double first = Math.hypot(event.x - x0, event.y - y0);
                double second = Math.hypot(event.x - x1, event.y - y1);
                dragging = Math.min(first, second) <= 18.0D ? (first <= second ? 0 : 1) : -1;
                if (dragging >= 0) baseline.set(false);
            }
            if ((event.kind == ScenePointerEvent.Kind.MOVE || event.kind == ScenePointerEvent.Kind.UP)
                && dragging >= 0) {
                double radius = Math.max(0.0D, Math.min(extent(), (event.x - box.x) * extent() / box.width));
                double alpha = Math.max(0.0D, Math.min(1.0D, 1.0D - (event.y - box.y) / (double) box.height));
                ConfigKey<Double> radiusKey = dragging == 0
                    ? QzMinerConfigSchema.CLIENT_PREVIEW_ALPHA_FADE_START_RADIUS
                    : QzMinerConfigSchema.CLIENT_PREVIEW_ALPHA_FADE_END_RADIUS;
                ConfigKey<Double> alphaKey = dragging == 0 ? QzMinerConfigSchema.CLIENT_PREVIEW_ALPHA_START_VALUE
                    : QzMinerConfigSchema.CLIENT_PREVIEW_ALPHA_END_VALUE;
                radius = dragging == 0 ? Math.min(radius, style.getAlphaFadeEndRadius()
                    - QzMinerConfigDefaults.ALPHA_FADE_MIN_SPAN)
                    : Math.max(radius, style.getAlphaFadeStartRadius() + QzMinerConfigDefaults.ALPHA_FADE_MIN_SPAN);
                alpha = dragging == 0 ? Math.max(alpha, style.getAlphaEndValue())
                    : Math.min(alpha, style.getAlphaStartValue());
                ConfigNumberRange range = QzMinerConfigSchema.numberRange(radiusKey);
                edit.accept(radiusKey, Math.max(range.minimum(), Math.min(range.maximum(), radius)));
                edit.accept(alphaKey, alpha);
            }
            if (event.kind == ScenePointerEvent.Kind.UP || event.kind == ScenePointerEvent.Kind.CANCEL) dragging = -1;
        }
        @Override public void captureLost(SceneNode node) { dragging = -1; }
        @Override public void paint(SceneNode node, SceneGeometryView geometry, PaintPlanBuilder target) {
            SceneGeometryView.Entry entry = geometry.get(node);
            if (entry == null) return;
            LayoutBox box = plot(entry.box);
            target.add(PaintCommand.rect(entry.box, entry.clip, page.theme().get().panel));
            curve(target, box, entry.clip, saved.get(), page.theme().get().disabledText, 1.0F);
            curve(target, box, entry.clip, reading.get().settings, page.theme().get().focus, 2.0F);
            ChainPreviewVisualSettings style = reading.get().settings;
            point(target, box, entry.clip, style.getAlphaFadeStartRadius(), style.getAlphaStartValue());
            point(target, box, entry.clip, style.getAlphaFadeEndRadius(), style.getAlphaEndValue());
        }
        private void curve(PaintPlanBuilder target, LayoutBox box, LayoutBox clip,
                ChainPreviewVisualSettings style, int color, float thickness) {
            for (int part = 0; part < 64; part++) {
                double start = extent() * part / 64.0D;
                double end = extent() * (part + 1) / 64.0D;
                target.add(PaintCommand.line(box.x + box.width * part / 64.0F,
                    box.y + (1.0F - style.alphaFor((float) start)) * box.height,
                    box.x + box.width * (part + 1) / 64.0F,
                    box.y + (1.0F - style.alphaFor((float) end)) * box.height, thickness, clip, color));
            }
        }
        private void point(PaintPlanBuilder target, LayoutBox box, LayoutBox clip, float radius, float alpha) {
            int x = box.x + (int) Math.round(radius / extent() * box.width);
            int y = box.y + Math.round((1.0F - alpha) * box.height);
            target.add(PaintCommand.rect(new LayoutBox(x - 4, y - 4, 8, 8), clip, page.theme().get().focus));
        }
    }

    private static final class Reading {
        final ChainPreviewVisualSettings settings;
        final Map<String, String> errors;
        Reading(ChainPreviewVisualSettings settings, Map<String, String> errors) {
            this.settings = settings;
            this.errors = Collections.unmodifiableMap(new LinkedHashMap<String, String>(errors));
        }
    }
}
