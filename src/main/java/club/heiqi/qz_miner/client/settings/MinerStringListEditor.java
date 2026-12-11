package club.heiqi.qz_miner.client.settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance.Role;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.settings.SettingsFields;

/** 有序 selector 列表用正式文本字段逐项编辑，分页限制活动 Scene 控件数量。 */
final class MinerStringListEditor {
    private static final int PAGE_SIZE = 12;
    private final ScenePageContext context;
    private final Signal<List<Entry>> entries;
    private final MinerSettingsAppearance appearance;
    private final Signal<Integer> page;
    private final ReadableSignal<List<String>> values;
    private final Consumer<List<String>> changed;
    private final ReadableSignal<Boolean> canBrowse;
    private final ReadableSignal<Boolean> canEdit;
    private final boolean editable;
    private final ReadableSignal<String> title;
    private final ReadableSignal<String> error;
    private final Function<String, ReadableSignal<String>> text;
    private final ReadableSignal<String> path;
    private final ReadableSignal<Map<String, String>> errors;
    private List<String> lastPublished;

    MinerStringListEditor(ScenePageContext context, List<String> initial, Consumer<List<String>> changed,
            ReadableSignal<Boolean> enabled, ReadableSignal<String> title, ReadableSignal<String> error,
            Function<String, ReadableSignal<String>> text) {
        this(context, context.domain().signal(snapshot(initial)), changed, enabled, title, error, text,
                () -> "", () -> Collections.<String, String>emptyMap());
    }

    MinerStringListEditor(ScenePageContext context, ReadableSignal<List<String>> values,
            Consumer<List<String>> changed, ReadableSignal<Boolean> enabled, ReadableSignal<String> title,
            ReadableSignal<String> error, Function<String, ReadableSignal<String>> text) {
        this(context, values, changed, enabled, title, error, text,
                () -> "", () -> Collections.<String, String>emptyMap());
    }

    MinerStringListEditor(ScenePageContext context, ReadableSignal<List<String>> values,
            Consumer<List<String>> changed, ReadableSignal<Boolean> enabled, ReadableSignal<String> title,
            ReadableSignal<String> error, Function<String, ReadableSignal<String>> text,
            ReadableSignal<String> path, ReadableSignal<Map<String, String>> errors) {
        this(context, values, changed, true, enabled, enabled, title, error, text, path, errors);
    }

    MinerStringListEditor(ScenePageContext context, ReadableSignal<List<String>> values,
            Consumer<List<String>> changed, boolean editable, ReadableSignal<Boolean> canBrowse,
            ReadableSignal<Boolean> canEdit, ReadableSignal<String> title, ReadableSignal<String> error,
            Function<String, ReadableSignal<String>> text, ReadableSignal<String> path,
            ReadableSignal<Map<String, String>> errors) {
        this.context = context;
        appearance = new MinerSettingsAppearance(context);
        this.values = values;
        this.changed = changed;
        this.editable = editable;
        this.canBrowse = canBrowse;
        this.canEdit = canEdit;
        this.title = title;
        this.error = error;
        this.text = text;
        this.path = path;
        this.errors = errors;
        lastPublished = snapshot(values.get());
        List<Entry> items = new ArrayList<Entry>();
        for (String item : lastPublished) {
            items.add(new Entry(context.domain().signal(item)));
        }
        entries = context.domain().signal(Collections.unmodifiableList(items));
        page = context.domain().signal(0);
    }

    SceneNode create() {
        SceneNode root = new SceneNode().size(Size.fill(1), Size.natural()).gap(8).own(appearance.scope);
        Owner owner = context.scope().child();
        root.own(owner);
        context.domain().effect(owner, this::synchronizeFromSource);
        root.add(appearance.label(title, 1.0f, false));
        SceneNode list = new SceneNode().size(Size.fill(1), Size.natural()).gap(8);
        list.bind(NodeBinding.repeat(() -> {
            List<Entry> all = entries.get();
            int start = Math.min(page.get() * PAGE_SIZE, all.size());
            return all.subList(start, Math.min(start + PAGE_SIZE, all.size()));
        }, entry -> entry, entry -> {
            Entry item = entry.get();
            SceneNode row = new SceneNode().axis(SceneNode.Axis.ROW).size(Size.fill(1), Size.natural()).gap(8);
            ReadableSignal<String> label = () -> String.valueOf(entries.get().indexOf(item) + 1);
            SceneNode field = editable ? new SettingsFields(context).text(
                    label, () -> "", item.value,
                    next -> {
                        item.value.set(next);
                        publish();
                    }, canEdit, () -> rowError(item))
                    : appearance.readOnlyText(label, () -> "", item.value, canBrowse, () -> rowError(item));
            row.add(field.size(Size.fill(1), Size.natural()));
            if (!editable) {
                return row;
            }
            row.add(appearance.button(text.apply("settings.qz_miner.list.move_up"),
                    SceneCommand.of(() -> canEdit.get() && entries.get().indexOf(item) > 0,
                            () -> move(item, -1)), Role.GHOST));
            row.add(appearance.button(text.apply("settings.qz_miner.list.move_down"),
                    SceneCommand.of(() -> canEdit.get() && entries.get().indexOf(item) < entries.get().size() - 1,
                            () -> move(item, 1)), Role.GHOST));
            row.add(appearance.button(text.apply("settings.qz_miner.list.remove"),
                    SceneCommand.of(canEdit, () -> {
                        List<Entry> next = new ArrayList<Entry>(entries.get());
                        next.remove(item);
                        entries.set(Collections.unmodifiableList(next));
                        page.set(Math.min(page.get(), Math.max(0, (next.size() - 1) / PAGE_SIZE)));
                        publish();
                    }), Role.GHOST));
            return row;
        }));
        root.add(list);
        SceneNode actions = SceneLayouts.wrap(8);
        if (editable) {
            actions.add(appearance.button(text.apply("settings.qz_miner.list.add"),
                    SceneCommand.of(canEdit, () -> {
                        List<Entry> next = new ArrayList<Entry>(entries.get());
                        next.add(new Entry(context.domain().signal("")));
                        entries.set(Collections.unmodifiableList(next));
                        page.set((next.size() - 1) / PAGE_SIZE);
                        publish();
                    }), Role.OUTLINE));
        }
        actions.add(appearance.button(text.apply("settings.qz_miner.list.page_prev"),
                SceneCommand.of(() -> canBrowse.get() && page.get() > 0,
                        () -> page.set(page.get() - 1)), Role.GHOST));
        actions.add(appearance.button(text.apply("settings.qz_miner.list.page_next"),
                SceneCommand.of(() -> canBrowse.get() && (page.get() + 1) * PAGE_SIZE < entries.get().size(),
                        () -> page.set(page.get() + 1)), Role.GHOST));
        root.add(actions);
        root.add(appearance.error(error));
        return root;
    }

    /** 将外部草稿投影到当前页，保留分页边界并避免回写旧值。 */
    private void synchronizeFromSource() {
        List<String> incoming = snapshot(values.get());
        if (lastPublished.equals(incoming)) {
            return;
        }
        List<Entry> next = new ArrayList<Entry>();
        for (String value : incoming) {
            next.add(new Entry(context.domain().signal(value)));
        }
        entries.set(Collections.unmodifiableList(next));
        page.set(Math.min(page.get(), Math.max(0, (next.size() - 1) / PAGE_SIZE)));
        lastPublished = incoming;
    }

    private void publish() {
        if (!editable || !canEdit.get()) {
            return;
        }
        List<String> next = new ArrayList<String>();
        for (Entry entry : entries.get()) {
            next.add(entry.value.get());
        }
        List<String> snapshot = snapshot(next);
        lastPublished = snapshot;
        changed.accept(snapshot);
    }

    private String rowError(Entry item) {
        String base = path.get();
        if (base == null || base.isEmpty()) {
            return "";
        }
        int index = entries.get().indexOf(item);
        if (index < 0) {
            return "";
        }
        String message = errors.get().get(base + "[" + index + "]");
        return message == null ? "" : message;
    }

    /** 翻到指定成员所在页；行焦点由外层SettingsNavigation在页结算时处理。 */
    public boolean reveal(int index) {
        if (index < 0 || index >= entries.get().size()) {
            return false;
        }
        page.set(index / PAGE_SIZE);
        return true;
    }

    private void move(Entry item, int direction) {
        List<Entry> next = new ArrayList<Entry>(entries.get());
        int index = next.indexOf(item);
        int target = index + direction;
        if (index < 0 || target < 0 || target >= next.size()) {
            return;
        }
        Collections.swap(next, index, target);
        entries.set(Collections.unmodifiableList(next));
        page.set(target / PAGE_SIZE);
        publish();
    }

    private static List<String> snapshot(List<String> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<String>(source));
    }

    private static final class Entry {
        final Signal<String> value;

        Entry(Signal<String> value) {
            this.value = value;
        }
    }
}
