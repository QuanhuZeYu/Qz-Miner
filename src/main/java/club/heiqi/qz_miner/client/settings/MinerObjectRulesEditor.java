package club.heiqi.qz_miner.client.settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import club.heiqi.qz_miner.objectrule.RuleOperation;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance.Role;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneSelect;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.settings.SettingsFields;

/** 同一规则结构服务两种来源；原文、合法域和发布仍由草稿及业务 parser 维护。 */
final class MinerObjectRulesEditor {
    private final ScenePageContext context;
    private final MinerSettingsAppearance appearance;
    private final String rootPath;
    private final boolean serverConstraints;
    private final boolean editable;
    private final ReadableSignal<List<Map<String, Object>>> values;
    private final Consumer<List<Map<String, Object>>> changed;
    private final ReadableSignal<Map<String, String>> errors;
    private final ReadableSignal<Boolean> canBrowse;
    private final ReadableSignal<Boolean> canEdit;
    private final Function<String, ReadableSignal<String>> text;
    private final Signal<List<Rule>> rules;
    private final Signal<Rule> selected;
    private List<Map<String, Object>> lastPublished;
    private int selectedIndex;

    MinerObjectRulesEditor(ScenePageContext context, String rootPath, boolean serverConstraints, boolean editable,
            ReadableSignal<List<Map<String, Object>>> values, Consumer<List<Map<String, Object>>> changed,
            ReadableSignal<Map<String, String>> errors, ReadableSignal<Boolean> canBrowse,
            ReadableSignal<Boolean> canEdit, Function<String, ReadableSignal<String>> text) {
        this.context = context;
        appearance = new MinerSettingsAppearance(context);
        this.rootPath = rootPath;
        this.serverConstraints = serverConstraints;
        this.editable = editable;
        this.values = values;
        this.changed = changed;
        this.errors = errors;
        this.canBrowse = canBrowse;
        this.canEdit = canEdit;
        this.text = text;
        List<Rule> initial = new ArrayList<Rule>();
        for (Map<String, Object> raw : values.get()) {
            initial.add(new Rule(raw));
        }
        rules = context.domain().signal(Collections.unmodifiableList(initial));
        selected = context.domain().signal(initial.isEmpty() ? null : initial.get(0));
        selectedIndex = initial.isEmpty() ? -1 : 0;
        lastPublished = copyRules(values.get());
    }

    SceneNode create() {
        SceneNode root = new SceneNode().size(Size.fill(1), Size.natural()).gap(12).own(appearance.scope);
        Owner owner = context.scope().child();
        root.own(owner);
        root.add(new SettingsFields(context).choice(text.apply("settings.qz_miner.rules.selected"), () -> rootPath, () -> {
            List<SceneSelect.Option<Rule>> options = new ArrayList<SceneSelect.Option<Rule>>();
            for (Rule rule : rules.get()) {
                options.add(new SceneSelect.Option<Rule>(rule, () -> rule.id.get().isEmpty()
                        ? text.apply("settings.qz_miner.rules.unnamed").get() : rule.id.get(), canBrowse));
            }
            return options;
        }, selected, this::selectRule, canBrowse, () -> ""));
        if (editable) {
            SceneNode actions = SceneLayouts.wrap(8);
            actions.add(appearance.button(text.apply("settings.qz_miner.rules.add"),
                    SceneCommand.of(canEdit, this::addRule), Role.OUTLINE));
            actions.add(appearance.button(text.apply("settings.qz_miner.rules.remove"),
                    SceneCommand.of(() -> canEdit.get() && selected.get() != null, () -> {
                        List<Rule> next = new ArrayList<Rule>(rules.get());
                        next.remove(selected.get());
                        rules.set(Collections.unmodifiableList(next));
                        selectRule(next.isEmpty() ? null : next.get(0));
                        publish();
                    }), Role.GHOST));
            root.add(actions);
        }
        root.add(appearance.label(text.apply("settings.qz_miner.rules.empty"), 0.9f, true)
                .bind(NodeBinding.value(() -> rules.get().isEmpty(), SceneNode::visible)));
        root.add(new SceneNode().size(Size.fill(1), Size.natural()).bind(NodeBinding.repeat(
                () -> selected.get() == null ? Collections.<Rule>emptyList() : Collections.singletonList(selected.get()),
                rule -> rule, rule -> detail(rule.get()))));
        root.add(appearance.error(errorAt(() -> rootPath)));
        context.domain().effect(owner, this::synchronizeFromSource);
        return root;
    }

    private void addRule() {
        Map<String, Object> raw = new LinkedHashMap<String, Object>();
        Map<String, Object> scope = new LinkedHashMap<String, Object>();
        scope.put("operation", "mining");
        scope.put("modeSelection", "all");
        scope.put("modes", Collections.emptyList());
        raw.put("id", "");
        raw.put("effect", serverConstraints ? "exclude" : "link");
        raw.put("scope", scope);
        raw.put("members", Collections.emptyList());
        Rule rule = new Rule(raw);
        List<Rule> next = new ArrayList<Rule>(rules.get());
        next.add(rule);
        rules.set(Collections.unmodifiableList(next));
        selectRule(rule);
        publish();
    }

    private SceneNode detail(Rule rule) {
        SettingsFields fields = new SettingsFields(context);
        SceneNode detail = new SceneNode().size(Size.fill(1), Size.natural()).gap(8);
        ReadableSignal<String> path = () -> rulePath(rule);
        detail.add(editable ? fields.text(text.apply("settings.qz_miner.rules.id"),
                text.apply("settings.qz_miner.rules.id.help"), rule.id, next -> {
                    rule.id.set(next);
                    publish();
                }, canEdit, errorAt(() -> path.get() + ".id"))
                : appearance.readOnlyText(text.apply("settings.qz_miner.rules.id"), () -> "", rule.id,
                        canBrowse, errorAt(() -> path.get() + ".id")));
        detail.add(choice(fields, "effect", () -> {
            List<SceneSelect.Option<String>> options = new ArrayList<SceneSelect.Option<String>>();
            if (!serverConstraints) {
                options.add(new SceneSelect.Option<String>("link", text.apply("settings.qz_miner.rules.effect.link"),
                        () -> canEdit.get() && !"replacement".equals(rule.operation.get())));
            }
            options.add(new SceneSelect.Option<String>("exclude", text.apply("settings.qz_miner.rules.effect.exclude"), canEdit));
            return options;
        }, rule.effect, next -> {
            rule.effect.set(next);
            publish();
        }, errorAt(() -> path.get() + ".effect")));
        detail.add(appearance.label(() -> text.apply("settings.qz_miner.rules.effect." + rule.effect.get() + ".help").get(),
                0.86f, true));
        detail.add(choice(fields, "operation", () -> {
            List<SceneSelect.Option<String>> options = new ArrayList<SceneSelect.Option<String>>();
            for (String id : RuleOperation.ids()) {
                options.add(new SceneSelect.Option<String>(id, text.apply("settings.qz_miner.rules.operation." + id),
                        () -> canEdit.get() && (!"replacement".equals(id) || "exclude".equals(rule.effect.get()))));
            }
            return options;
        }, rule.operation, next -> {
            rule.operation.set(next);
            publish();
        }, errorAt(() -> path.get() + ".scope.operation")));
        detail.add(choice(fields, "modeSelection", () -> {
            List<SceneSelect.Option<String>> options = new ArrayList<SceneSelect.Option<String>>();
            options.add(new SceneSelect.Option<String>("all", text.apply("settings.qz_miner.rules.modeSelection.all"), canEdit));
            options.add(new SceneSelect.Option<String>("selected", text.apply("settings.qz_miner.rules.modeSelection.selected"), canEdit));
            return options;
        }, rule.modeSelection, next -> {
            rule.modeSelection.set(next);
            publish();
        }, errorAt(() -> path.get() + ".scope.modeSelection")));
        detail.add(appearance.label(text.apply("settings.qz_miner.rules.scope.help"), 0.86f, true));
        SceneNode modes = SceneLayouts.wrap(12)
                .bind(NodeBinding.value(() -> "selected".equals(rule.modeSelection.get()), SceneNode::visible));
        for (ChainSubMode mode : ChainSubMode.values()) {
            if (mode.getRuleOperation() == RuleOperation.NONE) {
                continue;
            }
            Signal<Boolean> checked = rule.modes.get(mode.getRuleId());
            modes.add(fields.toggle(text.apply(mode.getDisplayNameKey()), () -> "", checked, next -> {
                checked.set(next);
                publish();
            }, canEdit, errorAt(() -> path.get() + ".scope.modes"))
                    .size(Size.fixed(280), Size.natural())
                    .bind(NodeBinding.value(() -> mode.getRuleOperation().id().equals(rule.operation.get()), SceneNode::visible)));
        }
        detail.add(modes);
        detail.add(appearance.error(errorAt(() -> path.get() + ".scope")));
        detail.add(appearance.label(text.apply("settings.qz_miner.rules.members.help"), 0.86f, true));
        MinerStringListEditor editor = new MinerStringListEditor(context, rule.members, next -> {
            rule.members.set(next);
            publish();
        }, editable, canBrowse, canEdit, text.apply("settings.qz_miner.rules.members"),
                errorAt(() -> path.get() + ".members"), text, () -> path.get() + ".members", errors).objects();
        rule.memberEditor = editor;
        detail.own(() -> {
            if (rule.memberEditor == editor) {
                rule.memberEditor = null;
            }
        });
        detail.add(editor.create());
        if (rule.pendingMemberIndex >= 0) {
            editor.reveal(rule.pendingMemberIndex);
            rule.pendingMemberIndex = -1;
        }
        return detail;
    }

    private SceneNode choice(SettingsFields fields, String field,
            ReadableSignal<List<SceneSelect.Option<String>>> options, Signal<String> value, Consumer<String> change,
            ReadableSignal<String> error) {
        ReadableSignal<String> label = text.apply("settings.qz_miner.rules." + field);
        if (editable) {
            return fields.choice(label, () -> "", options, value, change, canEdit, error);
        }
        return fields.row(label, () -> "", appearance.label(
                () -> text.apply("settings.qz_miner.rules." + field + "." + value.get()).get(), 0.95f, true), error);
    }

    /** 只解释结构路径，选择来源中的规则并翻到成员页，不从错误文本推断目标。 */
    boolean reveal(String path) {
        if (rootPath.equals(path)) {
            return true;
        }
        if (path == null || !path.startsWith(rootPath + "[")) {
            return false;
        }
        int close = path.indexOf(']', rootPath.length() + 1);
        if (close < 0) {
            return false;
        }
        int index = parseIndex(path.substring(rootPath.length() + 1, close));
        if (index < 0 || index >= rules.get().size()) {
            return false;
        }
        Rule rule = rules.get().get(index);
        selectRule(rule);
        String suffix = path.substring(close + 1);
        if (suffix.startsWith(".members[")) {
            int memberClose = suffix.indexOf(']', ".members[".length());
            if (memberClose < 0) {
                return false;
            }
            int member = parseIndex(suffix.substring(".members[".length(), memberClose));
            if (member < 0 || member >= rule.members.get().size()) {
                return false;
            }
            rule.pendingMemberIndex = member;
            if (rule.memberEditor != null) {
                rule.memberEditor.reveal(member);
                rule.pendingMemberIndex = -1;
            }
        }
        return true;
    }

    private void synchronizeFromSource() {
        List<Map<String, Object>> incoming = values.get();
        if (lastPublished.equals(incoming)) {
            return;
        }
        List<Rule> next = new ArrayList<Rule>();
        for (Map<String, Object> raw : incoming) {
            next.add(new Rule(raw));
        }
        rules.set(Collections.unmodifiableList(next));
        lastPublished = copyRules(incoming);
        selectedIndex = next.isEmpty() ? -1 : Math.max(0, Math.min(selectedIndex, next.size() - 1));
        selected.set(selectedIndex < 0 ? null : next.get(selectedIndex));
    }

    private void selectRule(Rule rule) {
        selected.set(rule);
        selectedIndex = rule == null ? -1 : rules.get().indexOf(rule);
    }

    private void publish() {
        if (!editable || !canEdit.get()) {
            return;
        }
        List<Map<String, Object>> raw = rawRules();
        lastPublished = copyRules(raw);
        changed.accept(raw);
    }

    private List<Map<String, Object>> rawRules() {
        List<Map<String, Object>> raw = new ArrayList<Map<String, Object>>();
        for (Rule rule : rules.get()) {
            Map<String, Object> values = new LinkedHashMap<String, Object>();
            Map<String, Object> scope = new LinkedHashMap<String, Object>();
            scope.put("operation", rule.operation.get());
            scope.put("modeSelection", rule.modeSelection.get());
            scope.put("modes", rule.selectedModes());
            values.put("id", rule.id.get());
            values.put("effect", rule.effect.get());
            values.put("scope", scope);
            values.put("members", rule.members.get());
            raw.add(values);
        }
        return raw;
    }

    private static List<Map<String, Object>> copyRules(List<Map<String, Object>> source) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> rule : source) {
            Map<String, Object> values = new LinkedHashMap<String, Object>(rule);
            Map<String, Object> scope = new LinkedHashMap<String, Object>(map(rule.get("scope")));
            scope.put("modes", new ArrayList<String>(strings(scope.get("modes"))));
            values.put("scope", scope);
            values.put("members", new ArrayList<String>(strings(rule.get("members"))));
            result.add(values);
        }
        return result;
    }

    private ReadableSignal<String> errorAt(ReadableSignal<String> path) {
        return () -> {
            String target = path.get();
            StringBuilder message = new StringBuilder();
            for (Map.Entry<String, String> error : errors.get().entrySet()) {
                String key = error.getKey();
                if (key.equals(target) || key.startsWith(target + ".") || key.startsWith(target + "[")) {
                    if (message.length() > 0) {
                        message.append("; ");
                    }
                    message.append(error.getValue());
                }
            }
            return message.toString();
        };
    }

    private String rulePath(Rule rule) {
        return rootPath + "[" + rules.get().indexOf(rule) + "]";
    }

    private static int parseIndex(String raw) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException failure) {
            return -1;
        }
    }

    private final class Rule {
        final Signal<String> id;
        final Signal<String> effect;
        final Signal<String> operation;
        final Signal<String> modeSelection;
        final Map<String, Signal<Boolean>> modes = new LinkedHashMap<String, Signal<Boolean>>();
        final List<String> modeOrder;
        final Signal<List<String>> members;
        MinerStringListEditor memberEditor;
        int pendingMemberIndex = -1;

        Rule(Map<String, Object> raw) {
            Map<String, Object> scope = map(raw.get("scope"));
            id = context.domain().signal((String) raw.get("id"));
            effect = context.domain().signal((String) raw.get("effect"));
            operation = context.domain().signal((String) scope.get("operation"));
            modeSelection = context.domain().signal((String) scope.get("modeSelection"));
            modeOrder = Collections.unmodifiableList(new ArrayList<String>(strings(scope.get("modes"))));
            for (ChainSubMode mode : ChainSubMode.values()) {
                if (mode.getRuleOperation() != RuleOperation.NONE) {
                    modes.put(mode.getRuleId(), context.domain().signal(modeOrder.contains(mode.getRuleId())));
                }
            }
            members = context.domain().signal(Collections.unmodifiableList(new ArrayList<String>(strings(raw.get("members")))));
        }

        List<String> selectedModes() {
            if ("all".equals(modeSelection.get())) {
                return Collections.emptyList();
            }
            Set<String> checkedModes = new LinkedHashSet<String>();
            for (ChainSubMode mode : RuleOperation.fromId(operation.get()).modes()) {
                Signal<Boolean> checked = modes.get(mode.getRuleId());
                if (checked != null && checked.get()) {
                    checkedModes.add(mode.getRuleId());
                }
            }
            List<String> result = new ArrayList<String>();
            for (String original : modeOrder) {
                if (!modes.containsKey(original) || checkedModes.remove(original)) {
                    result.add(original);
                }
            }
            result.addAll(checkedModes);
            return result;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object raw) {
        return (Map<String, Object>) raw;
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(Object raw) {
        return raw == null ? Collections.<String>emptyList() : (List<String>) raw;
    }
}
