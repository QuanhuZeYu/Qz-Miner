package club.heiqi.qz_miner.client.settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import club.heiqi.qz_miner.config.QzMinerConfigSchema;
import club.heiqi.qz_miner.chain.state.TargetRulesStatus;
import club.heiqi.qz_miner.objectrule.ObjectRuleSet;
import club.heiqi.uilib.host.client.gl.GlHostSurfacePage;
import club.heiqi.uilib.host.client.gl.GlHostSurfaces;
import club.heiqi.uilib.ui.config.ConfigKey;
import club.heiqi.uilib.ui.config.ConfigNumberRange;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.ReactiveDomain;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance.Role;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneDialog;
import club.heiqi.uilib.ui.scene.control.SceneIconButton;
import club.heiqi.uilib.ui.scene.control.SceneSelect;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.settings.SettingsColors;
import club.heiqi.uilib.ui.settings.SettingsFields;
import club.heiqi.uilib.ui.settings.SettingsNavigation;
import club.heiqi.uilib.ui.settings.SettingsTemplate;

/** 页面投影业务草稿；通用字段、焦点和分类导航归 UILib。 */
public final class MinerSettingsPage implements GlHostSurfacePage {
    private final ReactiveDomain domain;
    final MinerSettingsDraft draft;
    private final MinerSettingsSave saver;
    private final Function<String, String> translate;
    private final Function<ConfigKey<?>, String> serverFact;
    private final Runnable back;
    private final Runnable reload;
    private final Runnable editHud;
    private final Signal<String> locale;
    private final Signal<Long> resources;
    final Signal<Map<String, String>> errors;
    private final Signal<Map<ConfigKey<?>, String>> serverFacts;
    private final Signal<Boolean> busy;
    private final Signal<Boolean> active;
    private final Signal<Boolean> dirty;
    private final Signal<String> notice;
    private final Signal<String> miningToolStatus;
    private final Signal<TargetRulesStatus> targetRulesStatus;
    private final Signal<Boolean> targetRulesConfirmed;
    private final Signal<ObjectRuleSet> serverObjectRules;
    private final Signal<Boolean> connected;
    private final Signal<Boolean> roundActive;
    private final Signal<Boolean> roundBound;
    private final Signal<Boolean> confirm;
    final Signal<Integer> revision;
    final Signal<String> query;
    final Signal<Boolean> modifiedOnly;
    final Signal<Boolean> errorsOnly;
    final Signal<Boolean> searchOpen;
    final Map<ConfigKey<?>, SceneNode> fields = new LinkedHashMap<ConfigKey<?>, SceneNode>();
    private final SettingsNavigation navigation;
    private String initialSection = "mining";
    private Runnable leave;
    ScenePageContext context;
    MinerSettingsAppearance appearance;
    private final Map<ConfigKey<?>, MinerObjectRulesEditor> ruleEditors =
            new LinkedHashMap<ConfigKey<?>, MinerObjectRulesEditor>();
    private MinerStringListEditor toolPool;
    private MinerStringListEditor toolPriority;
    private MinerPreviewWorkspace previewWorkspace;
    private GlHostSurfaces surfaces;

    public MinerSettingsPage(ReactiveDomain domain, MinerSettingsDraft draft, MinerSettingsSave saver,
            Function<String, String> translate, Function<ConfigKey<?>, String> serverFact,
            Runnable back, Runnable reload, Runnable editHud) {
        this.domain = domain;
        this.draft = draft;
        this.saver = saver;
        this.translate = translate;
        this.serverFact = serverFact;
        this.back = back;
        this.reload = reload;
        this.editHud = editHud;
        locale = domain.signal("");
        resources = domain.signal(0L);
        errors = domain.signal(Collections.<String, String>emptyMap());
        serverFacts = domain.signal(Collections.<ConfigKey<?>, String>emptyMap());
        busy = domain.signal(false);
        active = domain.signal(true);
        dirty = domain.signal(draft.dirty());
        notice = domain.signal("");
        miningToolStatus = domain.signal("");
        targetRulesStatus = domain.signal(TargetRulesStatus.UNAVAILABLE);
        targetRulesConfirmed = domain.signal(false);
        serverObjectRules = domain.signal(ObjectRuleSet.EMPTY);
        connected = domain.signal(false);
        roundActive = domain.signal(false);
        roundBound = domain.signal(false);
        confirm = domain.signal(false);
        revision = domain.signal(0);
        query = domain.signal("");
        modifiedOnly = domain.signal(false);
        errorsOnly = domain.signal(false);
        searchOpen = domain.signal(false);
        navigation = new SettingsNavigation(domain);
        refreshServerFacts();
    }

    void restore(MinerSettingsWorkspace workspace) {
        query.set(workspace.query);
        modifiedOnly.set(workspace.modifiedOnly);
        errorsOnly.set(workspace.errorsOnly);
        searchOpen.set(workspace.searchOpen);
        initialSection = workspace.section;
    }

    void remember(MinerSettingsWorkspace workspace) {
        workspace.query = query.get();
        workspace.modifiedOnly = modifiedOnly.get();
        workspace.errorsOnly = errorsOnly.get();
        workspace.searchOpen = searchOpen.get();
        workspace.section = navigation.selected().get();
    }

    public void locale(String language) {
        locale.set(language);
    }

    public void locale(String language, long resourceRevision) {
        locale(language);
        resources.set(resourceRevision);
        if (previewWorkspace != null) {
            previewWorkspace.resources(resourceRevision);
        }
    }

    public void miningToolStatus(String status) {
        miningToolStatus.set(status);
    }

    public void targetRulesState(TargetRulesStatus status, boolean confirmed, ObjectRuleSet serverRules,
            boolean connectionActive, boolean currentRound, boolean bound) {
        targetRulesStatus.set(status);
        targetRulesConfirmed.set(confirmed);
        serverObjectRules.set(serverRules);
        connected.set(connectionActive);
        roundActive.set(currentRound);
        roundBound.set(bound);
    }

    public void refreshServerFacts() {
        if (draft.access() != MinerSettingsAccess.REMOTE) {
            return;
        }
        Map<ConfigKey<?>, String> facts = new LinkedHashMap<ConfigKey<?>, String>();
        for (ConfigKey<?> key : QzMinerConfigSchema.SCHEMA.keys()) {
            if (MinerSettingsAccess.serverControlled(key)) {
                facts.put(key, serverFact.apply(key));
            }
        }
        serverFacts.set(Collections.unmodifiableMap(facts));
    }

    public void active(boolean current) {
        active.set(current);
        if (!current) {
            notice.set(text("settings.qz_miner.context_changed").get());
        }
    }

    @Override public void build(ScenePageContext context) {
        context.mountOwned(create(context));
    }

    @Override public void build(ScenePageContext context, GlHostSurfaces surfaces) {
        this.surfaces = surfaces;
        build(context);
    }

    public SceneNode create(ScenePageContext context) {
        this.context = context;
        context.own(saver);
        appearance = new MinerSettingsAppearance(context);
        SettingsTemplate template = new SettingsTemplate(text("settings.qz_miner.title"))
                .navigation(navigation)
                .description(text("settings.qz_miner.description"))
                .labels(text("settings.qz_miner.close"), text("settings.qz_miner.sections"))
                .headerAction(text("settings.qz_miner.search.open"), SceneIconButton.Symbol.SEARCH,
                        SceneCommand.of(navigable(), () -> searchOpen.set(!searchOpen.get())))
                .notice(() -> !notice.get().isEmpty() ? notice.get() : busy.get()
                        ? text("settings.qz_miner.saving").get() : dirty.get()
                        ? text("settings.qz_miner.dirty").get() : text("settings.qz_miner.ready").get())
                .section("mining", text("settings.qz_miner.mining"), text("settings.qz_miner.mining.help"),
                        SceneIconButton.Symbol.SLIDERS, annotation("mining"), this::mining)
                .section("preview", text("settings.qz_miner.preview"), text("settings.qz_miner.preview.help"),
                        SceneIconButton.Symbol.MONITOR, annotation("preview"), this::preview)
                .section("objects", text("settings.qz_miner.rules.title"), text("settings.qz_miner.objects.help"),
                        SceneIconButton.Symbol.FOLDER, annotation("objects"), this::objects)
                .section("server", text("settings.qz_miner.server"), text("settings.qz_miner.server.help"),
                        SceneIconButton.Symbol.ARCHIVE, annotation("server"), this::server)
                .section("changes", text("settings.qz_miner.changes"), text("settings.qz_miner.changes.help"),
                        SceneIconButton.Symbol.SLIDERS, () -> String.valueOf(modifiedKeys().size()),
                        c -> new MinerSettingsChanges(this).create())
                .feedback(c -> new MinerSettingsSearch(this).create())
                .action(text("settings.qz_miner.save.stay"),
                        SceneCommand.of(() -> enabled().get() && dirty.get(), () -> save(null)), true)
                .action(text("settings.qz_miner.save"), SceneCommand.of(enabled(), () -> save(back)), false)
                .action(text("settings.qz_miner.reload"),
                        SceneCommand.of(navigable(), () -> requestLeave(reload)), false)
                .onClose(() -> requestLeave(back));
        SceneNode root = SceneLayouts.overlay().size(Size.fill(1), Size.fill(1)).own(appearance.scope);
        root.add(template.create(context));
        navigation.select(initialSection);
        root.add(confirmDialog(context));
        root.onEscape(() -> {
            requestLeave(back);
            return true;
        });
        changed();
        return root;
    }

    private SceneNode mining(ScenePageContext c) {
        SceneNode content = column();
        SceneNode requests = group("requests");
        requests.add(field(QzMinerConfigSchema.CHAIN_RADIUS));
        requests.add(field(QzMinerConfigSchema.CHAIN_MAX_BLOCKS));
        requests.add(field(QzMinerConfigSchema.TUNNEL_DIRECTION_SOURCE));
        requests.add(field(QzMinerConfigSchema.CHAIN_LOGGING_SHELL_LAYERS));
        content.add(requests).add(appearance.line());
        SceneNode tools = group("tools");
        tools.add(appearance.label(miningToolStatus, 0.9f, true));
        tools.add(field(QzMinerConfigSchema.MINING_TOOL_MODE));
        toolPool = listEditor(c, QzMinerConfigSchema.MINING_TOOL_POOL_SELECTORS);
        tools.add(decorate(QzMinerConfigSchema.MINING_TOOL_POOL_SELECTORS, toolPool.create()));
        content.add(tools).add(appearance.line());
        SceneNode limits = group("tool_limits");
        limits.add(field(QzMinerConfigSchema.AUTO_TOOL_SWAP_ENABLED));
        if (draft.access().canEdit(QzMinerConfigSchema.AUTO_TOOL_PRIORITY_SELECTORS)) {
            toolPriority = listEditor(c, QzMinerConfigSchema.AUTO_TOOL_PRIORITY_SELECTORS);
            limits.add(decorate(QzMinerConfigSchema.AUTO_TOOL_PRIORITY_SELECTORS, toolPriority.create()));
        } else {
            limits.add(decorate(QzMinerConfigSchema.AUTO_TOOL_PRIORITY_SELECTORS, readOnly(QzMinerConfigSchema.AUTO_TOOL_PRIORITY_SELECTORS)));
        }
        return content.add(limits);
    }

    private MinerStringListEditor listEditor(ScenePageContext c, ConfigKey<List<String>> key) {
        return new MinerStringListEditor(c, () -> {
            revision.get();
            return draft.value(key) instanceof List ? stringList(draft.value(key)) : Collections.<String>emptyList();
        }, next -> update(key, next), enabled(), label(key), error(key.name()), this::text, key::name, errors);
    }

    private SceneNode preview(ScenePageContext c) {
        SceneNode content = column();
        previewWorkspace = new MinerPreviewWorkspace(c, draft, revision, this::update, enabled(), this::text, surfaces);
        previewWorkspace.resources(resources.get());
        content.add(previewWorkspace.create()).add(appearance.line());
        SceneNode preview = group("preview");
        for (ConfigKey<?> key : new ConfigKey<?>[] {QzMinerConfigSchema.CLIENT_ENABLE_PREVIEW_RENDER,
                QzMinerConfigSchema.CLIENT_PREVIEW_MAX_RADIUS, QzMinerConfigSchema.CLIENT_PREVIEW_MAX_TARGETS,
                QzMinerConfigSchema.CLIENT_PREVIEW_MAX_TARGETS_HARD_CAP}) {
            preview.add(field(key));
        }
        content.add(preview).add(appearance.line());
        SceneNode hud = group("hud");
        for (ConfigKey<?> key : new ConfigKey<?>[] {QzMinerConfigSchema.HUD_ENABLED, QzMinerConfigSchema.HUD_ANCHOR,
                QzMinerConfigSchema.HUD_OFFSET_X, QzMinerConfigSchema.HUD_OFFSET_Y, QzMinerConfigSchema.HUD_SCALE}) {
            hud.add(field(key));
        }
        hud.add(appearance.button(text("hud.qz_miner.edit_action.label"), SceneCommand.of(enabled(), editHud), Role.OUTLINE));
        for (ConfigKey<?> key : new ConfigKey<?>[] {QzMinerConfigSchema.CLIENT_PREVIEW_TRUNCATION_SIGNAL,
                QzMinerConfigSchema.CLIENT_PREVIEW_EXECUTION_PROGRESS, QzMinerConfigSchema.CLIENT_PREVIEW_BACKEND_DIAGNOSTICS}) {
            hud.add(field(key));
        }
        content.add(hud).add(appearance.line());
        SceneNode visuals = group("visuals");
        for (ConfigKey<?> key : QzMinerConfigSchema.SCHEMA.keys()) {
            if (key.name().startsWith("client.clientPreview") && !fields.containsKey(key)) {
                visuals.add(field(key));
            }
        }
        return content.add(visuals);
    }

    private SceneNode objects(ScenePageContext c) {
        SceneNode content = column();
        content.add(appearance.label(this::rulesSaveStatus, 0.9f, true));
        content.add(appearance.label(this::rulesConfirmationStatus, 0.9f, true));
        content.add(appearance.label(() -> text(!roundActive.get() ? "settings.qz_miner.rules.round.next"
                : roundBound.get() ? "settings.qz_miner.rules.round.frozen"
                : "settings.qz_miner.rules.round.unknown").get(), 0.9f, true));
        ReadableSignal<Object> serverValues = () -> {
            if (!draft.access().canEdit(QzMinerConfigSchema.SERVER_OBJECT_RULES)) {
                return targetRulesConfirmed.get() ? serverObjectRules.get().toConfig() : null;
            }
            revision.get();
            return draft.value(QzMinerConfigSchema.SERVER_OBJECT_RULES);
        };
        ReadableSignal<Object> playerValues = () -> {
            revision.get();
            return draft.value(QzMinerConfigSchema.PLAYER_OBJECT_RULES);
        };
        content.add(new MinerRuleWorkbench(c, serverValues, playerValues, draft.access(), navigable(),
                this::text, this::reveal).create());
        content.add(appearance.line());
        content.add(ruleSource(c, QzMinerConfigSchema.SERVER_OBJECT_RULES, true));
        content.add(appearance.line());
        content.add(ruleSource(c, QzMinerConfigSchema.PLAYER_OBJECT_RULES, false));
        return content;
    }

    private SceneNode ruleSource(ScenePageContext c, ConfigKey<List<Map<String, Object>>> key, boolean server) {
        boolean editable = draft.access().canEdit(key);
        SceneNode source = appearance.group(label(key), () -> source(key) + " · " + hint(key).get());
        ReadableSignal<Boolean> available = () -> editable || targetRulesConfirmed.get();
        if (!editable) {
            source.add(appearance.label(text("settings.qz_miner.rules.server.unknown"), 0.9f, true)
                    .bind(NodeBinding.value(() -> !available.get(), SceneNode::visible)));
        }
        MinerObjectRulesEditor editor = new MinerObjectRulesEditor(c, key.name(), server, editable, () -> {
            if (!editable) {
                return targetRulesConfirmed.get() ? serverObjectRules.get().toConfig()
                        : Collections.<Map<String, Object>>emptyList();
            }
            revision.get();
            return objectRules(draft.value(key));
        }, next -> update(key, next), errors, () -> enabled().get() && available.get(),
                () -> enabled().get() && editable, this::text);
        ruleEditors.put(key, editor);
        source.add(editor.create().bind(NodeBinding.value(available, SceneNode::visible)));
        return decorate(key, source);
    }

    private String rulesSaveStatus() {
        revision.get();
        boolean modified = draft.modified(QzMinerConfigSchema.SERVER_OBJECT_RULES)
                || draft.modified(QzMinerConfigSchema.PLAYER_OBJECT_RULES);
        return text(modified ? "settings.qz_miner.rules.save.dirty" : "settings.qz_miner.rules.save.saved").get();
    }

    private String rulesConfirmationStatus() {
        if (!connected.get()) {
            return text("settings.qz_miner.rules.status.local").get();
        }
        TargetRulesStatus status = targetRulesStatus.get();
        String message = text("settings.qz_miner.rules.status." + status.name().toLowerCase(java.util.Locale.ROOT)).get();
        if (status == TargetRulesStatus.PENDING || status == TargetRulesStatus.REJECTED) {
            message += " · " + text(targetRulesConfirmed.get() ? "settings.qz_miner.rules.status.retained"
                    : "settings.qz_miner.rules.status.no_policy").get();
        }
        return message;
    }

    private SceneNode server(ScenePageContext c) {
        SceneNode rules = group("rules");
        for (ConfigKey<?> key : QzMinerConfigSchema.SCHEMA.keys()) {
            if ((key.name().startsWith("general.") || key.name().startsWith("server."))
                    && !objectRuleKey(key) && !fields.containsKey(key)) {
                rules.add(field(key));
            }
        }
        return rules;
    }

    private SceneNode group(String id) {
        return appearance.group(text("settings.qz_miner.group." + id), text("settings.qz_miner.group." + id + ".help"));
    }

    private SceneNode field(ConfigKey<?> key) {
        if (!draft.access().canEdit(key)) {
            return decorate(key, readOnly(key));
        }
        SettingsFields controls = new SettingsFields(context).colorLabels(colorText ->
                text("settings.qz_miner.color." + colorText.name().toLowerCase(java.util.Locale.ROOT)).get());
        SceneNode editor;
        if (key.defaultValue() instanceof Boolean) {
            editor = controls.toggle(label(key), description(key), () -> {
                revision.get();
                return (Boolean) draft.value(key);
            }, next -> update(key, next), enabled(), error(key.name()));
        } else if (!QzMinerConfigSchema.choices(key).isEmpty()) {
            List<SceneSelect.Option<String>> options = new ArrayList<SceneSelect.Option<String>>();
            for (String choice : QzMinerConfigSchema.choices(key)) {
                ReadableSignal<String> name = key == QzMinerConfigSchema.HUD_ANCHOR
                        ? text("settings.qz_miner.anchor." + choice) : choiceName(choice);
                options.add(new SceneSelect.Option<String>(choice, name, enabled()));
            }
            editor = controls.choice(label(key), description(key), () -> options, () -> raw(key),
                    next -> update(key, next), enabled(), error(key.name()));
        } else if (QzMinerConfigSchema.color(key)) {
            editor = controls.color(label(key), description(key), () -> raw(key),
                    next -> update(key, next), enabled(), error(key.name()),
                    rgb -> previewWorkspace.previewColor(key, rgb));
        } else if (QzMinerConfigSchema.numberRange(key) != null) {
            ConfigNumberRange range = QzMinerConfigSchema.numberRange(key);
            boolean slider = !range.integer() && range.minimum() >= 0 && range.maximum() <= 16;
            double step = range.integer() ? 1 : 0.05;
            editor = controls.number(label(key), description(key), () -> raw(key), next -> update(key, next),
                    range, step, slider, enabled(), error(key.name()));
        } else {
            editor = controls.text(label(key), description(key), () -> raw(key),
                    next -> update(key, next), enabled(), error(key.name()));
        }
        return decorate(key, editor);
    }

    private ReadableSignal<String> description(ConfigKey<?> key) {
        return () -> {
            StringBuilder description = new StringBuilder(hint(key).get());
            if (description.length() > 0) {
                description.append(" · ");
            }
            description.append(source(key));
            ConfigNumberRange range = QzMinerConfigSchema.numberRange(key);
            if (range != null) {
                description.append(" · ").append(QzMinerConfigSchema.color(key) ? "#RRGGBB"
                        : format(range.minimum()) + "…" + format(range.maximum()));
            }
            description.append(" · ").append(text("settings.qz_miner.default").get()).append(": ");
            description.append(display(key, key.defaultValue()));
            return description.toString();
        };
    }

    private SceneNode decorate(ConfigKey<?> key, SceneNode editor) {
        SceneNode row = column().gap(6).add(editor);
        if (draft.access().canEdit(key)) {
            row.add(appearance.label(text("settings.qz_miner.modified"), 0.85f, false)
                    .bind(NodeBinding.value(() -> {
                        revision.get();
                        return draft.modified(key);
                    }, SceneNode::visible)));
            SceneNode actions = SceneLayouts.wrap(8);
            actions.add(appearance.button(text("settings.qz_miner.restore.default"),
                    SceneCommand.of(enabled(), () -> update(key, key.defaultValue())), Role.GHOST));
            actions.add(appearance.button(text("settings.qz_miner.undo.field"),
                    SceneCommand.of(() -> {
                        revision.get();
                        return enabled().get() && draft.modified(key);
                    }, () -> update(key, draft.baseline().get(key))), Role.GHOST));
            row.add(actions);
        }
        fields.put(key, row);
        navigation.register(section(key), key.name(), row);
        return row;
    }

    private SceneNode readOnly(ConfigKey<?> key) {
        ReadableSignal<String> fact = () -> draft.access() == MinerSettingsAccess.REMOTE
                ? serverFacts.get().get(key) : display(key, draft.baseline().get(key));
        return new SettingsFields(context).row(label(key), () -> source(key),
                appearance.label(fact, 0.95f, true), () -> "");
    }

    private String source(ConfigKey<?> key) {
        if (key == QzMinerConfigSchema.PLAYER_OBJECT_RULES) {
            return text("settings.qz_miner.rules.player.source").get();
        }
        String id = !MinerSettingsAccess.serverControlled(key) ? "local"
                : draft.access() == MinerSettingsAccess.REMOTE ? "remote"
                : draft.access() == MinerSettingsAccess.MENU ? "menu"
                : draft.access() == MinerSettingsAccess.INTEGRATED_ADMIN ? "admin" : "readonly";
        return text("settings.qz_miner.source." + id).get();
    }

    ReadableSignal<String> label(ConfigKey<?> key) {
        if (objectRuleKey(key)) {
            return text(key == QzMinerConfigSchema.SERVER_OBJECT_RULES
                    ? "settings.qz_miner.rules.server.title" : "settings.qz_miner.rules.player.title");
        }
        String name = key.name().substring(key.name().indexOf('.') + 1);
        return () -> {
            String id = "config.qz_miner." + name + ".label";
            String translated = text(id).get();
            return translated.equals(id) ? name : translated;
        };
    }

    ReadableSignal<String> hint(ConfigKey<?> key) {
        if (objectRuleKey(key)) {
            return text(key == QzMinerConfigSchema.SERVER_OBJECT_RULES
                    ? "settings.qz_miner.rules.server.help" : "settings.qz_miner.rules.player.help");
        }
        String name = key.name().substring(key.name().indexOf('.') + 1);
        return () -> {
            String id = "settings.qz_miner.field." + name;
            String hint = text(id).get();
            return hint.equals(id) ? "" : hint;
        };
    }

    private ReadableSignal<String> choiceName(String choice) {
        return () -> {
            String id = "settings.qz_miner.choice." + choice;
            String name = text(id).get();
            return name.equals(id) ? choice : name;
        };
    }

    private String raw(ConfigKey<?> key) {
        revision.get();
        return display(key, draft.value(key));
    }

    static String display(ConfigKey<?> key, Object value) {
        if (QzMinerConfigSchema.color(key) && value instanceof Number) {
            return SettingsColors.formatRgb(((Number) value).intValue());
        }
        return format(value);
    }

    static String format(Object value) {
        return value instanceof Double ? java.math.BigDecimal.valueOf((Double) value).stripTrailingZeros().toPlainString()
                : String.valueOf(value);
    }

    private void update(ConfigKey<?> key, Object value) {
        draft.set(key, value);
        changed();
    }

    List<ConfigKey<?>> modifiedKeys() {
        revision.get();
        List<ConfigKey<?>> modified = new ArrayList<ConfigKey<?>>();
        for (ConfigKey<?> key : QzMinerConfigSchema.SCHEMA.keys()) {
            if (draft.modified(key)) {
                modified.add(key);
            }
        }
        return modified;
    }

    void undo(ConfigKey<?> key) {
        update(key, draft.baseline().get(key));
    }

    void changed() {
        errors.set(draft.validate().errors);
        dirty.set(draft.dirty());
        revision.set(revision.get() + 1);
        notice.set("");
    }

    void hudInvalid(String path, String message) {
        notice.set(text("settings.qz_miner.invalid").get() + " " + message);
        reveal(path);
    }

    ReadableSignal<Boolean> enabled() {
        return () -> !busy.get() && active.get();
    }

    ReadableSignal<Boolean> navigable() {
        return () -> !busy.get() || !active.get();
    }

    ReadableSignal<String> error(String path) {
        return () -> {
            StringBuilder out = new StringBuilder();
            for (Map.Entry<String, String> error : errors.get().entrySet()) {
                String key = error.getKey();
                if (key.equals(path) || key.startsWith(path + ".") || key.startsWith(path + "[")) {
                    if (out.length() > 0) {
                        out.append("; ");
                    }
                    out.append(error.getValue());
                }
            }
            return out.toString();
        };
    }

    ReadableSignal<String> text(String key) {
        return () -> {
            locale.get();
            resources.get();
            return translate.apply(key);
        };
    }

    void reveal(String path) {
        ConfigKey<?> target = null;
        for (ConfigKey<?> key : fields.keySet()) {
            if (path.equals(key.name()) || path.startsWith(key.name() + ".") || path.startsWith(key.name() + "[")) {
                target = key;
                break;
            }
        }
        if (target == null) {
            return;
        }
        if (ruleEditors.containsKey(target)) {
            ruleEditors.get(target).reveal(path);
        } else if (target == QzMinerConfigSchema.MINING_TOOL_POOL_SELECTORS) {
            revealRow(toolPool, path, target.name());
        } else if (target == QzMinerConfigSchema.AUTO_TOOL_PRIORITY_SELECTORS && toolPriority != null) {
            revealRow(toolPriority, path, target.name());
        }
        if (navigation.reveal(section(target), target.name())) {
            searchOpen.set(false);
        }
    }

    private static void revealRow(MinerStringListEditor editor, String path, String key) {
        int end = path.indexOf(']', key.length());
        if (path.startsWith(key + "[") && end > key.length() + 1) {
            editor.reveal(Integer.parseInt(path.substring(key.length() + 1, end)));
        }
    }

    private ReadableSignal<String> annotation(String section) {
        return () -> {
            revision.get();
            int invalid = 0;
            boolean modified = false;
            for (ConfigKey<?> key : QzMinerConfigSchema.SCHEMA.keys()) {
                if (section(key).equals(section)) {
                    if (!error(key.name()).get().isEmpty()) {
                        invalid += 1;
                    }
                    modified |= draft.modified(key);
                }
            }
            return invalid > 0 ? text("settings.qz_miner.errors").get() + " " + invalid
                    : modified ? text("settings.qz_miner.modified").get() : "";
        };
    }

    private static String section(ConfigKey<?> key) {
        if (objectRuleKey(key)) {
            return "objects";
        }
        if (key.name().startsWith("client.clientPreview") || key.name().startsWith("client.hud")) {
            return "preview";
        }
        if ((key.name().startsWith("general.") || key.name().startsWith("server.")) && key != QzMinerConfigSchema.CHAIN_RADIUS
                && key != QzMinerConfigSchema.CHAIN_MAX_BLOCKS && key != QzMinerConfigSchema.CHAIN_LOGGING_SHELL_LAYERS) {
            return "server";
        }
        return "mining";
    }

    private static boolean objectRuleKey(ConfigKey<?> key) {
        return key == QzMinerConfigSchema.SERVER_OBJECT_RULES || key == QzMinerConfigSchema.PLAYER_OBJECT_RULES;
    }

    private void save(Runnable after) {
        if (!active.get()) {
            notice.set(text("settings.qz_miner.context_changed").get());
            return;
        }
        changed();
        if (!errors.get().isEmpty()) {
            notice.set(text("settings.qz_miner.invalid").get());
            reveal(errors.get().keySet().iterator().next());
            return;
        }
        busy.set(true);
        notice.set(text("settings.qz_miner.saving").get());
        boolean started = saver.save(draft, result -> {
            busy.set(false);
            if (result.success()) {
                draft.committed(result.document);
                changed();
                notice.set(text("settings.qz_miner.saved").get());
                if (after != null) {
                    after.run();
                }
            } else {
                notice.set(text("settings.qz_miner.failed").get() + " " + result.error);
            }
        });
        if (!started) {
            busy.set(false);
        }
    }

    private void requestLeave(Runnable action) {
        if (busy.get() && active.get()) {
            notice.set(text("settings.qz_miner.saving").get());
            return;
        }
        if (!dirty.get()) {
            action.run();
            return;
        }
        leave = action;
        confirm.set(true);
    }

    private SceneNode confirmDialog(ScenePageContext c) {
        SceneNode footer = SceneLayouts.wrap(8);
        footer.add(appearance.button(text("settings.qz_miner.save"), SceneCommand.of(enabled(), () -> {
            confirm.set(false);
            save(leave);
        }), Role.PRIMARY));
        footer.add(appearance.button(text("settings.qz_miner.discard"), SceneCommand.of(navigable(), () -> {
            confirm.set(false);
            leave.run();
        }), Role.OUTLINE));
        SceneNode keep = appearance.button(text("settings.qz_miner.keep"),
                SceneCommand.of(navigable(), () -> confirm.set(false)), Role.GHOST);
        footer.add(keep);
        return SceneDialog.create(c, c.theme(), confirm, () -> new SceneDialog.Options("miner-unsaved", 520, 220),
                new SceneDialog.Content(appearance.label(text("settings.qz_miner.title"), 1.1f, false),
                        appearance.label(text("settings.qz_miner.unsaved"), 1.0f, true),
                        footer, keep, () -> confirm.set(false)));
    }

    private static SceneNode column() {
        return new SceneNode().size(Size.fill(1), Size.natural()).gap(24);
    }

    @SuppressWarnings("unchecked") private static List<String> stringList(Object value) {
        return (List<String>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> objectRules(Object value) {
        return (List<Map<String, Object>>) value;
    }
}
