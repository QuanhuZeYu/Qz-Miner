package club.heiqi.qz_miner.client.settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import club.heiqi.qz_miner.config.QzMinerConfigSchema;
import club.heiqi.qz_miner.objectgroup.ObjectGroupMode;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance.Role;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneLabel;
import club.heiqi.uilib.ui.scene.control.SceneSelect;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.settings.SettingsFields;

/** ID、modes、members 的结构化编辑，合法域与 wire 限额全部交回真实业务 parser。 */
final class MinerObjectGroupsEditor {
    private final ScenePageContext context;
    private final MinerSettingsDraft draft;
    private final MinerSettingsAppearance appearance;
    private final Runnable changed;
    private final ReadableSignal<Map<String, String>> errors;
    private final ReadableSignal<Boolean> enabled;
    private final Function<String, ReadableSignal<String>> text;
    private final ReadableSignal<Integer> revision;
    private final Signal<List<Group>> groups;
    private final Signal<Group> selected;
    private List<Map<String, Object>> lastPublished;
    private int selectedIndex;

    MinerObjectGroupsEditor(ScenePageContext context, MinerSettingsDraft draft, Runnable changed,
            ReadableSignal<Map<String, String>> errors, ReadableSignal<Boolean> enabled,
            Function<String, ReadableSignal<String>> text) {
        this(context, draft, changed, errors, enabled, text, () -> Integer.valueOf(0));
    }

    MinerObjectGroupsEditor(ScenePageContext context, MinerSettingsDraft draft, Runnable changed,
            ReadableSignal<Map<String, String>> errors, ReadableSignal<Boolean> enabled,
            Function<String, ReadableSignal<String>> text, ReadableSignal<Integer> revision) {
        this.context = context;
        appearance = new MinerSettingsAppearance(context);
        this.draft = draft;
        this.changed = changed;
        this.errors = errors;
        this.enabled = enabled;
        this.text = text;
        this.revision = revision;
        List<Group> initial = new ArrayList<Group>();
        for (Map<String, Object> raw : groups(draft.value(QzMinerConfigSchema.OBJECT_GROUPS))) {
            initial.add(new Group(raw));
        }
        groups = context.domain().signal(Collections.unmodifiableList(initial));
        selected = context.domain().signal(initial.isEmpty() ? null : initial.get(0));
        selectedIndex = initial.isEmpty() ? -1 : 0;
        lastPublished = rawGroups();
    }

    SceneNode create() {
        SceneNode root = new SceneNode().size(Size.fill(1), Size.natural()).gap(12).own(appearance.scope);
        Owner owner = context.scope().child();
        root.own(owner);
        root.add(new SettingsFields(context).choice(text.apply("settings.qz_miner.objects.selected"), () -> "", () -> {
            List<SceneSelect.Option<Group>> options = new ArrayList<SceneSelect.Option<Group>>();
            for (Group group : groups.get()) options.add(new SceneSelect.Option<Group>(group,
                    () -> group.id.get().isEmpty() ? text.apply("settings.qz_miner.objects.unnamed").get() : group.id.get(), enabled));
            return options;
        }, selected, this::selectGroup, enabled, () -> ""));
        SceneNode actions = SceneLayouts.wrap(8);
        actions.add(appearance.button(text.apply("config.qz_miner.object_group.list.add"),
                SceneCommand.of(() -> enabled.get() && groups.get().size() < club.heiqi.qz_miner.objectgroup.ObjectGroupRuleSet.MAX_GROUPS, () -> {
                     Map<String, Object> raw = new LinkedHashMap<String, Object>();
                     raw.put("id", "");
                     raw.put("modes", Collections.emptyList());
                     raw.put("members", Collections.emptyList());
                     Group group = new Group(raw);
                     List<Group> next = new ArrayList<Group>(groups.get());
                     next.add(group);
                     groups.set(Collections.unmodifiableList(next));
                     selectGroup(group);
                     publish();
                 }), Role.OUTLINE));
        actions.add(appearance.button(text.apply("settings.qz_miner.objects.remove_group"),
                 SceneCommand.of(() -> enabled.get() && selected.get() != null, () -> {
                     List<Group> next = new ArrayList<Group>(groups.get());
                     next.remove(selected.get());
                     groups.set(Collections.unmodifiableList(next));
                     selectGroup(next.isEmpty() ? null : next.get(0));
                     publish();
                 }), Role.GHOST));
        root.add(actions).add(appearance.line());
        root.add(new SceneNode().size(Size.fill(1), Size.natural()).bind(NodeBinding.repeat(
                () -> selected.get() == null ? Collections.<Group>emptyList() : Collections.singletonList(selected.get()),
                group -> group, group -> detail(group.get()))));
        root.add(appearance.error(errorAt("client.objectGroups")));
        context.domain().effect(owner, this::synchronizeFromDraft);
        return root;
    }

    private SceneNode detail(Group group) {
        SettingsFields fields = new SettingsFields(context);
        SceneNode detail = new SceneNode().size(Size.fill(1), Size.natural()).gap(8);
        String path = groupPath(group);
        detail.add(fields.text(text.apply("config.qz_miner.object_group.id.label"),
                text.apply("config.qz_miner.object_group.id.helper"), group.id,
                next -> {
                    group.id.set(next);
                    publish();
                }, enabled, errorAt(path + ".id")));
        detail.add(appearance.line());
        detail.add(appearance.label(text.apply("config.qz_miner.object_group.modes.label"), 1.0f, false));
        detail.add(appearance.label(text.apply("config.qz_miner.object_group.modes.none"), 0.86f, true));
        SceneNode modes = SceneLayouts.wrap(12);
        for (Map.Entry<String, Signal<Boolean>> mode : group.modes.entrySet()) {
            modes.add(fields.toggle(text.apply("config.qz_miner.object_group.mode." + mode.getKey()),
                    () -> "", mode.getValue(), next -> {
                        mode.getValue().set(next);
                        publish();
                    }, enabled, errorAt(path + ".modes"))
                    .size(Size.fixed(260), Size.natural()));
        }
        detail.add(modes).add(appearance.line());
        MinerStringListEditor editor = new MinerStringListEditor(context, group.members, next -> {
            group.members.set(next);
            publish();
        }, enabled, text.apply("config.qz_miner.object_group.members.label"), errorAt(path + ".members"), text,
                () -> groupPath(group) + ".members", errors);
        group.memberEditor = editor;
        detail.own(() -> {
            if (group.memberEditor == editor) {
                group.memberEditor = null;
            }
        });
        SceneNode members = editor.create();
        if (group.pendingMemberIndex >= 0) {
            group.memberEditor.reveal(group.pendingMemberIndex);
            group.pendingMemberIndex = -1;
        }
        detail.add(members);
        return detail;
    }

    /** 按结构化配置路径选择组并翻到成员所在页。 */
    public boolean reveal(String path) {
        if (path == null || !path.startsWith("client.objectGroups[")) {
            return false;
        }
        int open = "client.objectGroups".length();
        int close = path.indexOf(']', open + 1);
        if (close < 0) {
            return false;
        }
        int groupIndex = parseIndex(path.substring(open + 1, close));
        if (groupIndex < 0 || groupIndex >= groups.get().size()) {
            return false;
        }
        String suffix = path.substring(close + 1);
        Group group = groups.get().get(groupIndex);
        if (!suffix.isEmpty() && !".id".equals(suffix) && !".modes".equals(suffix)
                && !suffix.startsWith(".members")) {
            return false;
        }
        selectGroup(group);
        if (suffix.startsWith(".members[")) {
            int memberOpen = ".members".length();
            int memberClose = suffix.indexOf(']', memberOpen + 1);
            if (memberClose < 0 || memberClose != suffix.length() - 1) {
                return false;
            }
            int memberIndex = parseIndex(suffix.substring(memberOpen + 1, memberClose));
            if (memberIndex < 0 || memberIndex >= group.members.get().size()) {
                return false;
            }
            group.pendingMemberIndex = memberIndex;
            if (group.memberEditor != null) {
                group.memberEditor.reveal(memberIndex);
                group.pendingMemberIndex = -1;
            }
        }
        return true;
    }

    private void synchronizeFromDraft() {
        revision.get();
        Object rawValue = draft.value(QzMinerConfigSchema.OBJECT_GROUPS);
        if (!(rawValue instanceof List)) {
            return;
        }
        List<Map<String, Object>> incoming = groups(rawValue);
        if (lastPublished.equals(incoming)) {
            return;
        }
        List<Group> next = new ArrayList<Group>();
        for (Map<String, Object> raw : incoming) {
            next.add(new Group(raw));
        }
        groups.set(Collections.unmodifiableList(next));
        lastPublished = copyGroups(incoming);
        if (next.isEmpty()) {
            selected.set(null);
            selectedIndex = -1;
        } else {
            selectedIndex = selectedIndex < 0 ? 0 : Math.min(selectedIndex, next.size() - 1);
            selected.set(next.get(selectedIndex));
        }
    }

    private void selectGroup(Group group) {
        selected.set(group);
        selectedIndex = group == null ? -1 : groups.get().indexOf(group);
    }

    private void publish() {
        List<Map<String, Object>> raw = rawGroups();
        lastPublished = copyGroups(raw);
        draft.set(QzMinerConfigSchema.OBJECT_GROUPS, raw);
        changed.run();
    }

    private List<Map<String, Object>> rawGroups() {
        List<Map<String, Object>> raw = new ArrayList<Map<String, Object>>();
        for (Group group : groups.get()) {
            Map<String, Object> values = new LinkedHashMap<String, Object>();
            values.put("id", group.id.get());
            List<String> modes = new ArrayList<String>();
            for (String original : group.modeOrder) {
                Signal<Boolean> selectedMode = group.modes.get(original);
                if (selectedMode == null || selectedMode.get()) {
                    modes.add(original);
                }
            }
            for (Map.Entry<String, Signal<Boolean>> mode : group.modes.entrySet()) {
                if (!group.modeOrder.contains(mode.getKey()) && mode.getValue().get()) {
                    modes.add(mode.getKey());
                }
            }
            values.put("modes", modes);
            values.put("members", group.members.get());
            raw.add(values);
        }
        return raw;
    }

    private static List<Map<String, Object>> copyGroups(List<Map<String, Object>> source) {
        List<Map<String, Object>> copy = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> group : source) {
            Map<String, Object> values = new LinkedHashMap<String, Object>();
            values.put("id", group.get("id"));
            Object modes = group.get("modes");
            values.put("modes", modes instanceof List
                    ? new ArrayList<String>((List<String>) modes) : modes);
            Object members = group.get("members");
            values.put("members", members instanceof List
                    ? new ArrayList<String>((List<String>) members) : members);
            copy.add(values);
        }
        return copy;
    }

    private ReadableSignal<String> errorAt(final String path) {
        return () -> {
            StringBuilder message = new StringBuilder();
            for (Map.Entry<String, String> error : errors.get().entrySet()) {
                String key = error.getKey();
                if (key.equals(path) || key.startsWith(path + ".") || key.startsWith(path + "[")) {
                    if (message.length() > 0) {
                        message.append("; ");
                    }
                    message.append(error.getValue());
                }
            }
            return message.toString();
        };
    }

    private String groupPath(Group group) {
        return "client.objectGroups[" + groups.get().indexOf(group) + "]";
    }

    private static int parseIndex(String value) {
        if (value.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < value.length(); i++) {
            char digit = value.charAt(i);
            if (digit < '0' || digit > '9') {
                return -1;
            }
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException failure) {
            return -1;
        }
    }

    private final class Group {
        final Signal<String> id;
        final Map<String, Signal<Boolean>> modes = new LinkedHashMap<String, Signal<Boolean>>();
        final List<String> modeOrder;
        final Signal<List<String>> members;
        MinerStringListEditor memberEditor;
        int pendingMemberIndex = -1;
        Group(Map<String, Object> raw) {
            id = context.domain().signal((String) raw.get("id"));
            List<String> selectedModes = strings(raw.get("modes"));
            // 展示顺序保持稳定；提交保留原模式顺序，新启用的才按展示顺序追加。
            modeOrder = Collections.unmodifiableList(new ArrayList<String>(selectedModes));
            for (String mode : ObjectGroupMode.ids()) {
                modes.put(mode, context.domain().signal(selectedModes.contains(mode)));
            }
            members = context.domain().signal(Collections.unmodifiableList(new ArrayList<String>(strings(raw.get("members")))));
        }
    }
    @SuppressWarnings("unchecked") private static List<Map<String, Object>> groups(Object raw) {
        return (List<Map<String, Object>>) raw;
    }
    @SuppressWarnings("unchecked") private static List<String> strings(Object raw) {
        return raw == null ? Collections.<String>emptyList() : (List<String>) raw;
    }
}
