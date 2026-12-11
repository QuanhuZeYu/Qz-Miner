package club.heiqi.qz_miner.client.settings;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.settings.SettingsStringList;

/** selector 只适配业务文案及结构化错误路径；有序文本的编辑与分页归 UILib。 */
final class MinerStringListEditor {
    private final SettingsStringList list;
    private final ScenePageContext context;
    private final ReadableSignal<Boolean> canEdit;
    private final Function<String, ReadableSignal<String>> text;
    private final boolean editable;
    private MinerSelectorCatalog.Domain domain = MinerSelectorCatalog.Domain.TOOL;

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
        this.canEdit = canEdit;
        this.text = text;
        this.editable = editable;
        list = new SettingsStringList(context, values, changed)
                .title(title)
                .editable(editable)
                .availability(canBrowse, canEdit)
                .error(error)
                .rowError(index -> {
                    String base = path.get();
                    return base == null || base.isEmpty() ? "" : errors.get().getOrDefault(base + "[" + index + "]", "");
                })
                .labels(label -> text.apply(labelKey(label)).get())
                .summary(info -> text.apply("settings.qz_miner.list.page").get() + " " + (info.pageIndex + 1)
                        + " / " + info.pageCount + " · " + info.firstItem + "–" + info.lastItem
                        + " / " + info.totalItems + " " + text.apply("settings.qz_miner.list.items").get());
    }

    SceneNode create() {
        SceneNode root = list.create();
        if (editable) {
            root.add(MinerObjectSelector.create(context, domain, false, canEdit, text, list::append));
        }
        return root;
    }

    MinerStringListEditor objects() {
        domain = MinerSelectorCatalog.Domain.BLOCK;
        return this;
    }

    boolean reveal(int index) {
        return list.reveal(index);
    }

    private static String labelKey(SettingsStringList.Label label) {
        switch (label) {
            case EMPTY:
                return "settings.qz_miner.list.empty";
            case ADD:
                return "settings.qz_miner.list.add";
            case MOVE_UP:
                return "settings.qz_miner.list.move_up";
            case MOVE_DOWN:
                return "settings.qz_miner.list.move_down";
            case REMOVE:
                return "settings.qz_miner.list.remove";
            case PREVIOUS_PAGE:
                return "settings.qz_miner.list.page_prev";
            case NEXT_PAGE:
                return "settings.qz_miner.list.page_next";
            default:
                throw new AssertionError(label);
        }
    }
}
