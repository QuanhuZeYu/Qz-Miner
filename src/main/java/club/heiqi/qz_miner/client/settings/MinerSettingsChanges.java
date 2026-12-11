package club.heiqi.qz_miner.client.settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import club.heiqi.uilib.ui.config.ConfigKey;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneNotice;
import club.heiqi.uilib.ui.scene.control.ScenePagination;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 保存前的差异投影；原值始终取本页提交基线，撤销仍写回同一业务草稿。 */
final class MinerSettingsChanges {
    private static final int PAGE_SIZE = 6;
    private final MinerSettingsPage page;
    private final Signal<Integer> index;

    MinerSettingsChanges(MinerSettingsPage page) {
        this.page = page;
        index = page.context.domain().signal(0);
    }

    SceneNode create() {
        Owner owner = page.context.scope().child();
        ReadableSignal<List<ConfigKey<?>>> modified = page.context.domain().computed(owner, page::modifiedKeys);
        ReadableSignal<Integer> current = () -> Math.min(index.get(), Math.max(0, (modified.get().size() - 1) / PAGE_SIZE));
        SceneNode root = new SceneNode().size(Size.fill(1), Size.natural()).gap(16).own(owner);
        root.add(SceneNotice.create(page.context, page.context.theme(), () -> modified.get().isEmpty()
                ? new SceneNotice.Message(SceneNotice.Kind.EMPTY, page.text("settings.qz_miner.changes.empty").get(),
                        page.text("settings.qz_miner.changes.empty.help").get()) : null));
        SceneNode content = new SceneNode().size(Size.fill(1), Size.natural()).gap(20);
        content.bind(NodeBinding.repeat(() -> {
            List<ConfigKey<?>> all = modified.get();
            int start = current.get() * PAGE_SIZE;
            return all.subList(start, Math.min(start + PAGE_SIZE, all.size()));
        }, key -> key, item -> difference(item.get(), owner)));
        root.add(content);
        root.add(ScenePagination.create(page.context, page.context.theme(), () -> {
            int count = modified.get().size();
            int start = count == 0 ? 0 : current.get() * PAGE_SIZE + 1;
            int end = Math.min((current.get() + 1) * PAGE_SIZE, count);
            return page.text("settings.qz_miner.changes").get() + " " + start + "–" + end + " / " + count;
        }, page.text("settings.qz_miner.list.page_prev"),
                SceneCommand.of(() -> page.navigable().get() && current.get() > 0,
                        () -> index.set(current.get() - 1)),
                page.text("settings.qz_miner.list.page_next"),
                SceneCommand.of(() -> page.navigable().get() && (current.get() + 1) * PAGE_SIZE < modified.get().size(),
                        () -> index.set(current.get() + 1)))
                .bind(NodeBinding.value(() -> !modified.get().isEmpty(), SceneNode::visible)));
        return root;
    }

    private SceneNode difference(ConfigKey<?> key, Owner owner) {
        Owner rowOwner = owner.child();
        SceneNode header = page.appearance.group(page.label(key), key::name).own(rowOwner);
        ReadableSignal<List<Change>> changes = page.context.domain().computed(rowOwner, () -> {
            page.revision.get();
            List<Change> result = new ArrayList<Change>();
            collect("", page.draft.baseline().get(key), page.draft.value(key), result);
            return result;
        });
        SceneNode values = new SceneNode().size(Size.fill(1), Size.natural()).gap(8);
        values.bind(NodeBinding.repeat(() -> changes.get().subList(0, Math.min(3, changes.get().size())),
                change -> change.path, item -> {
                    SceneNode pair = new SceneNode().size(Size.fill(1), Size.natural()).gap(4);
                    pair.add(page.appearance.label(() -> item.get().path, 0.85f, true)
                            .bind(NodeBinding.value(() -> !item.get().path.isEmpty(), SceneNode::visible)));
                    pair.add(page.appearance.label(() -> page.text("settings.qz_miner.changes.before").get() + ": "
                            + value(key, item.get().before), 0.9f, true));
                    pair.add(page.appearance.label(() -> page.text("settings.qz_miner.changes.after").get() + ": "
                            + value(key, item.get().after), 0.95f, false));
                    return pair;
                }));
        header.add(values);
        header.add(page.appearance.label(page.text("settings.qz_miner.changes.more"), 0.85f, true)
                .bind(NodeBinding.value(() -> changes.get().size() > 3, SceneNode::visible)));
        header.add(page.appearance.error(page.error(key.name())));
        SceneNode actions = SceneLayouts.wrap(8);
        actions.add(page.appearance.button(page.text("settings.qz_miner.changes.locate"),
                SceneCommand.of(page.navigable(), () -> page.reveal(key.name())), SceneAppearance.Role.OUTLINE));
        actions.add(page.appearance.button(page.text("settings.qz_miner.undo.field"),
                SceneCommand.of(page.enabled(), () -> page.undo(key)), SceneAppearance.Role.GHOST));
        return header.add(actions).add(page.appearance.line());
    }

    private String value(ConfigKey<?> key, Object raw) {
        if (raw == MISSING) {
            return page.text("settings.qz_miner.changes.missing").get();
        }
        return MinerSettingsPage.display(key, raw);
    }

    private static final Object MISSING = new Object();

    // 只准备有限条真实差异，嵌套规则与后页成员也能指出实际变化位置。
    private static void collect(String path, Object before, Object after, List<Change> result) {
        if (result.size() > 3 || Objects.equals(before, after)) {
            return;
        }
        int previous = result.size();
        if (before instanceof List || after instanceof List) {
            List<?> left = before instanceof List ? (List<?>) before : Collections.emptyList();
            List<?> right = after instanceof List ? (List<?>) after : Collections.emptyList();
            for (int i = 0; i < Math.max(left.size(), right.size()) && result.size() <= 3; i++) {
                collect(path + "[" + i + "]", i < left.size() ? left.get(i) : MISSING,
                        i < right.size() ? right.get(i) : MISSING, result);
            }
        } else if (before instanceof Map || after instanceof Map) {
            Map<?, ?> left = before instanceof Map ? (Map<?, ?>) before : Collections.emptyMap();
            Map<?, ?> right = after instanceof Map ? (Map<?, ?>) after : Collections.emptyMap();
            Set<Object> keys = new LinkedHashSet<Object>(left.keySet());
            keys.addAll(right.keySet());
            for (Object name : keys) {
                collect(path.isEmpty() ? String.valueOf(name) : path + "." + name,
                        left.containsKey(name) ? left.get(name) : MISSING,
                        right.containsKey(name) ? right.get(name) : MISSING, result);
                if (result.size() > 3) {
                    break;
                }
            }
        } else {
            result.add(new Change(path, before, after));
        }
        if (result.size() == previous) {
            result.add(new Change(path, before, after));
        }
    }

    private static final class Change {
        final String path;
        final Object before;
        final Object after;

        Change(String path, Object before, Object after) {
            this.path = path;
            this.before = before;
            this.after = after;
        }
    }
}
