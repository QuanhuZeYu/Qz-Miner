package club.heiqi.qz_miner.client.settings;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import club.heiqi.uilib.ui.config.ConfigKey;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCheckBox;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneAppearance.Role;
import club.heiqi.uilib.ui.scene.control.SceneNotice;
import club.heiqi.uilib.ui.scene.control.SceneSearchField;
import club.heiqi.uilib.ui.scene.control.SceneSelect;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 搜索只投影业务字段身份，导航和编辑仍交原页面及通用控件。 */
final class MinerSettingsSearch {
    private final MinerSettingsPage page;

    MinerSettingsSearch(MinerSettingsPage page) {
        this.page = page;
    }

    SceneNode create() {
        Owner owner = page.context.scope().child();
        ReadableSignal<List<SceneSelect.Option<String>>> results = page.context.domain().computed(owner, this::matches);
        SceneNode content = new SceneNode().size(Size.fill(1), Size.natural()).gap(8).own(owner)
                .bind(NodeBinding.value(() -> page.searchOpen.get() || !page.errors.get().isEmpty(), SceneNode::visible))
                .bind(NodeBinding.value(page.navigable(), SceneNode::enabled));
        SceneEditState query = new SceneEditState(page.context.domain(), page.query.get());
        SceneNode search = new SceneNode().size(Size.fill(1), Size.natural()).gap(8)
                .bind(NodeBinding.value(page.searchOpen, SceneNode::visible));
        page.context.domain().effect(owner, () -> {
            if (!query.text().get().equals(page.query.get())) {
                query.reset(page.query.get());
            }
        });
        search.add(SceneSearchField.create(page.context, query, page.context.theme(), submission -> {
            if (query.accept(submission, submission.text)) {
                page.query.set(submission.text);
            }
        }, SceneTextField.SubmitPolicy.INPUT, page.text("settings.qz_miner.search"),
                page.text("settings.qz_miner.search.clear"), () -> page.query.set("")).node);
        SceneNode filters = SceneLayouts.wrap(12);
        filters.add(filter(page.modifiedOnly, "settings.qz_miner.filter.modified"));
        filters.add(filter(page.errorsOnly, "settings.qz_miner.filter.errors"));
        filters.add(page.appearance.button(page.text("settings.qz_miner.filter.reset"),
                SceneCommand.of(() -> page.navigable().get() && (!page.query.get().isEmpty()
                        || page.modifiedOnly.get() || page.errorsOnly.get()), () -> {
                    page.query.set("");
                    page.modifiedOnly.set(false);
                    page.errorsOnly.set(false);
                }), Role.GHOST));
        search.add(filters);
        search.add(page.appearance.label(() -> page.text("settings.qz_miner.search.count").get()
                + " " + results.get().size(), 0.86f, true));
        search.add(SceneSelect.create(page.context, results, () -> "", page::reveal,
                page.text("settings.qz_miner.search.results"), page.context.theme())
                .bind(NodeBinding.value(() -> !results.get().isEmpty(), SceneNode::visible)));
        search.add(SceneNotice.create(page.context, page.context.theme(), () -> results.get().isEmpty()
                ? new SceneNotice.Message(SceneNotice.Kind.EMPTY, page.text("settings.qz_miner.search.empty").get(),
                        page.text("settings.qz_miner.search.empty.help").get()) : null));
        content.add(search);
        content.add(SceneSelect.create(page.context, () -> {
            List<SceneSelect.Option<String>> found = new ArrayList<SceneSelect.Option<String>>();
            for (Map.Entry<String, String> error : page.errors.get().entrySet()) {
                found.add(new SceneSelect.Option<String>(error.getKey(),
                        () -> errorName(error.getKey()) + " · " + error.getValue()));
            }
            return found;
        }, () -> "", page::reveal,
                () -> page.text("settings.qz_miner.errors.results").get() + " (" + page.errors.get().size() + ")",
                page.context.theme()).bind(NodeBinding.value(() -> !page.errors.get().isEmpty(), SceneNode::visible)));
        return content;
    }

    private String errorName(String path) {
        for (ConfigKey<?> key : page.fields.keySet()) {
            if (path.equals(key.name()) || path.startsWith(key.name() + ".") || path.startsWith(key.name() + "[")) {
                return page.label(key).get() + " · " + path;
            }
        }
        return path;
    }

    private SceneNode filter(Signal<Boolean> value, String label) {
        return SceneCheckBox.create(page.context,
                () -> value.get() ? SceneCheckBox.State.CHECKED : SceneCheckBox.State.UNCHECKED,
                page.text(label), page.context.theme(), value::set);
    }

    private List<SceneSelect.Option<String>> matches() {
        page.revision.get();
        String query = page.query.get().trim().toLowerCase(java.util.Locale.ROOT);
        String[] terms = query.isEmpty() ? new String[0] : query.split("\\s+");
        List<SceneSelect.Option<String>> found = new ArrayList<SceneSelect.Option<String>>();
        for (ConfigKey<?> key : page.fields.keySet()) {
            if (page.modifiedOnly.get() && !page.draft.modified(key)) {
                continue;
            }
            if (page.errorsOnly.get() && page.error(key.name()).get().isEmpty()) {
                continue;
            }
            String name = page.label(key).get();
            String description = page.hint(key).get();
            String search = (name + " " + key.name() + " " + description).toLowerCase(java.util.Locale.ROOT);
            if (!containsAll(search, terms)) {
                continue;
            }
            found.add(new SceneSelect.Option<String>(key.name(), () -> name + " · " + key.name()));
        }
        return found;
    }

    private static boolean containsAll(String text, String[] terms) {
        for (String term : terms) {
            if (!text.contains(term)) {
                return false;
            }
        }
        return true;
    }
}
