package club.heiqi.qz_miner.client.settings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Function;

import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import club.heiqi.qz_miner.client.settings.MinerSelectorCatalog.Domain;
import club.heiqi.qz_miner.client.settings.MinerSelectorCatalog.Entry;
import club.heiqi.qz_miner.client.settings.MinerSelectorCatalog.Page;
import club.heiqi.qz_miner.objectrule.BlockSelector;
import club.heiqi.qz_miner.objectrule.ObjectRuleParser;
import club.heiqi.qz_miner.toolswap.ToolSelectorParser;
import club.heiqi.uilib.host.client.image.MinecraftImageServices;
import club.heiqi.uilib.host.client.image.MinecraftItemSource;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneAppearance.Role;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneDialog;
import club.heiqi.uilib.ui.scene.control.SceneImage;
import club.heiqi.uilib.ui.scene.control.SceneLayer;
import club.heiqi.uilib.ui.scene.control.ScenePagination;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.image.ImageOptions;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.BindingActivation;
import club.heiqi.uilib.ui.scene.runtime.MountHandle;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.settings.SettingsFields;

/** 注册表选择只维护本次弹窗草稿；确认前不触碰调用方列表和对象规则。 */
final class MinerObjectSelector {
    private static final String PREFIX = "settings.qz_miner.selector.";
    private static final int ROOT_PAGE_SIZE = 6;
    private static final int VARIANT_PAGE_SIZE = 8;

    private MinerObjectSelector() {
    }

    static SceneNode create(ScenePageContext page, Domain domain, boolean singleOnly,
            ReadableSignal<Boolean> enabled, Function<String, ReadableSignal<String>> text,
            Consumer<String> chosen) {
        return new Picker(page, domain, singleOnly, enabled, text, chosen).create();
    }

    private static final class Picker {
        private final ScenePageContext page;
        private final Domain domain;
        private final boolean singleOnly;
        private final ReadableSignal<Boolean> enabled;
        private final Function<String, ReadableSignal<String>> text;
        private final Consumer<String> chosen;
        private final MinerSettingsAppearance appearance;
        private final Signal<List<SceneNode>> dialogs;
        private SceneNode trigger;
        private SceneNode layer;
        private Session current;
        private boolean mounted;
        private long resourceRevision;

        private Picker(ScenePageContext page, Domain domain, boolean singleOnly, ReadableSignal<Boolean> enabled,
                Function<String, ReadableSignal<String>> text, Consumer<String> chosen) {
            this.page = page;
            this.domain = domain;
            this.singleOnly = singleOnly;
            this.enabled = enabled;
            this.text = text;
            this.chosen = chosen;
            appearance = new MinerSettingsAppearance(page);
            dialogs = page.domain().signal(Collections.<SceneNode>emptyList());
        }

        private ReadableSignal<String> label(String key) {
            return text.apply(PREFIX + key);
        }

        private SceneNode create() {
            trigger = appearance.button(label("open"),
                    SceneCommand.of(enabled, this::begin), Role.OUTLINE);
            // 沿正式字段弹窗同一所属层合同，局部按钮中的弹窗也使用完整页面视口。
            layer = SceneLayer.create(page,
                    () -> new SceneLayer.Policy(0, SceneLayer.Participation.TARGETS_ONLY),
                    (node, source, viewport, size) -> viewport,
                    Arrays.asList(page.viewportWidth(), page.viewportHeight()))
                    .size(Size.fill(1), Size.fill(1))
                    .bind(NodeBinding.ownedChildren(dialogs));
            trigger.add(layer).own(appearance.scope);
            trigger.bind((runtime, node, owner) -> {
                mounted = true;
                owner.own(MinerRegistryChanges.observe(() -> page.domain().execute(() -> {
                    if (current != null && current.registryRevision != MinerRegistryChanges.revision()) {
                        end(current);
                    }
                })));
                page.domain().effect(owner, () -> {
                    // 本仓 text 同时读取 locale/resources，即使译文相同也沿原变化信号结束旧代。
                    label("open").get();
                    enabled.get();
                    resourceRevision++;
                    end(current);
                });
                return new BindingActivation() {
                    @Override
                    public void refresh() {
                    }

                    @Override
                    public void close() {
                        mounted = false;
                        end(current);
                    }
                };
            });
            return trigger;
        }

        private void begin() {
            if (!mounted || !enabled.get() || current != null) {
                return;
            }
            Session next = new Session();
            current = next;
            try {
                next.catalog.invalidate(resourceRevision, Minecraft.getMinecraft().gameSettings.language);
                next.load(0);
                dialogs.set(Collections.singletonList(next.dialog()));
            } catch (RuntimeException | Error failure) {
                end(next);
                next.style.scope.close();
                throw failure;
            }
        }

        private void end(Session expected) {
            if (expected == null || current != expected) {
                return;
            }
            // 先撤销身份，再卸载声明；迟到按钮或旧规则节点不能触及后一次选择。
            current = null;
            expected.closed = true;
            expected.catalog.close();
            expected.open.set(false);
            dialogs.set(Collections.<SceneNode>emptyList());
        }

        private final class Session {
            private final long registryRevision = MinerRegistryChanges.revision();
            private final MinerSelectorCatalog catalog = new MinerSelectorCatalog(domain);
            private final MinerSettingsAppearance style = new MinerSettingsAppearance(page);
            private final Signal<Boolean> open = page.domain().signal(true);
            private final Signal<String> query = page.domain().signal("");
            private final Signal<String> pending = page.domain().signal("");
            private final Signal<Entry> root = page.domain().signal(null);
            private final Signal<Page> result = page.domain().signal(null);
            private final TreeSet<Integer> metadata = new TreeSet<Integer>();
            private String currentQuery = "";
            private Entry currentRoot;
            private boolean closed;

            private boolean alive() {
                return !closed && mounted && current == this && enabled.get()
                        && registryRevision == MinerRegistryChanges.revision();
            }

            private void load(int index) {
                Page next = currentRoot == null ? catalog.roots(currentQuery, index, ROOT_PAGE_SIZE)
                        : catalog.variants(currentRoot, currentQuery, index, VARIANT_PAGE_SIZE);
                result.set(next);
            }

            private void search(String value) {
                if (!alive()) {
                    return;
                }
                currentQuery = value;
                query.set(value);
                load(0);
            }

            private void browse(Entry entry) {
                if (!alive()) {
                    return;
                }
                currentRoot = entry;
                root.set(entry);
                currentQuery = "";
                query.set("");
                metadata.clear();
                pending.set("");
                load(0);
            }

            private boolean selectable(Entry entry) {
                if (entry.canonical == null) {
                    return false;
                }
                if (domain == Domain.BLOCK && singleOnly) {
                    return ObjectRuleParser.parseSelector(entry.canonical).specificity()
                            == BlockSelector.Specificity.SINGLE;
                }
                return true;
            }

            private void select(Entry entry) {
                if (!alive() || !selectable(entry)) {
                    return;
                }
                if (domain == Domain.TOOL) {
                    pending.set(ToolSelectorParser.parse(entry.canonical).canonicalText());
                    return;
                }
                BlockSelector selector = ObjectRuleParser.parseSelector(entry.canonical);
                if (singleOnly || selector.specificity() == BlockSelector.Specificity.WILDCARD) {
                    metadata.clear();
                    pending.set(selector.canonical());
                    return;
                }
                int value = selector.metadata().get(0).intValue();
                if (!metadata.remove(Integer.valueOf(value))) {
                    metadata.add(Integer.valueOf(value));
                }
                if (metadata.isEmpty()) {
                    pending.set("");
                } else if (metadata.size() == 1) {
                    pending.set(BlockSelector.single(selector.registry(), metadata.first().intValue()).canonical());
                } else {
                    pending.set(BlockSelector.set(selector.registry(), new ArrayList<Integer>(metadata)).canonical());
                }
            }

            private boolean selected(Entry entry) {
                String canonical = pending.get();
                if (entry.canonical == null || canonical.isEmpty()) {
                    return false;
                }
                if (canonical.equals(entry.canonical)) {
                    return true;
                }
                if (domain == Domain.BLOCK && !singleOnly) {
                    BlockSelector selector = ObjectRuleParser.parseSelector(entry.canonical);
                    return selector.specificity() == BlockSelector.Specificity.SINGLE
                            && metadata.contains(selector.metadata().get(0));
                }
                return false;
            }

            private void confirm() {
                if (!alive() || pending.get().isEmpty()) {
                    return;
                }
                String value = domain == Domain.TOOL ? ToolSelectorParser.parse(pending.get()).canonicalText()
                        : ObjectRuleParser.parseSelector(pending.get()).canonical();
                if (domain == Domain.BLOCK && singleOnly && ObjectRuleParser.parseSelector(value).specificity()
                        != BlockSelector.Specificity.SINGLE) {
                    return;
                }
                end(this);
                if (mounted && enabled.get() && current == null) {
                    chosen.accept(value);
                }
            }

            private SceneNode dialog() {
                SettingsFields fields = new SettingsFields(page);
                SceneNode body = SceneAppearance.column(10).size(Size.fill(1), Size.fill(1))
                        .clip(true).scrollable(true);
                body.add(fields.text(label("search"), label("search.help"), query, this::search,
                        this::alive, () -> ""));
                body.add(style.button(label("back"), SceneCommand.of(this::alive, () -> browse(null)), Role.GHOST)
                        .bind(NodeBinding.value(() -> root.get() != null, SceneNode::visible)));
                body.add(style.label(() -> root.get() == null ? label("roots").get()
                        : label("variants").get() + " · " + root.get().displayName, 0.95f, false));
                if (domain == Domain.BLOCK && !singleOnly) {
                    body.add(style.label(label("metadata"), 0.9f, false));
                    body.add(style.label(label("metadata.help"), 0.82f, true));
                }
                SceneNode rows = SceneAppearance.column(8).size(Size.fill(1), Size.natural());
                rows.bind(NodeBinding.repeat(() -> result.get().entries, entry -> entry, this::row));
                body.add(rows);
                body.add(style.label(label("empty"), 0.9f, true).bind(NodeBinding.value(
                        () -> result.get().totalItems == 0, SceneNode::visible)));
                body.add(ScenePagination.create(page, page.theme(), this::summary, label("previous"),
                        SceneCommand.of(() -> alive() && result.get().pageIndex > 0,
                                () -> load(result.get().pageIndex - 1)),
                        label("next"), SceneCommand.of(() -> alive()
                                && result.get().pageIndex + 1 < result.get().pageCount,
                                () -> load(result.get().pageIndex + 1))));
                body.add(fields.readOnlyText(label("selected"), () -> "", pending, this::alive, () -> ""));
                SceneNode header = SceneAppearance.column(4)
                        .add(style.label(label(domain == Domain.TOOL ? "title.tool" : "title.block"), 1.1f, false))
                        .add(style.label(label(domain == Domain.TOOL ? "help.tool" : "help.block"), 0.82f, true));
                if (domain == Domain.BLOCK && singleOnly) {
                    header.add(style.label(label("help.single"), 0.82f, true));
                }
                SceneNode cancel = style.button(label("cancel"), SceneCommand.of(() -> !closed, () -> end(this)),
                        Role.OUTLINE);
                SceneNode footer = SceneLayouts.wrap(8).add(cancel)
                        .add(style.button(label("confirm"), SceneCommand.of(
                                () -> alive() && !pending.get().isEmpty(), this::confirm), Role.PRIMARY));
                SceneNode dialog = SceneDialog.create(page, page.theme(), open, () -> new SceneDialog.Options(
                        label(domain == Domain.TOOL ? "title.tool" : "title.block").get(),
                        Math.round(page.theme().get().textStyle.logicalEm * 48),
                        Math.round(page.theme().get().textStyle.logicalEm * 48)),
                        new SceneDialog.Content(header, body, footer, cancel, () -> end(this))).own(style.scope);
                dialog.bind((runtime, node, owner) -> {
                    MountHandle sourceMount = runtime.captureMount(trigger);
                    SceneNode pageRoot = trigger;
                    while (pageRoot.parent() != null) {
                        pageRoot = pageRoot.parent();
                    }
                    // 注册同步交付的是旧快照；新层来源从后续正式几何发布开始核验。
                    final boolean[] subscribing = {true};
                    owner.own(runtime.observeGeometry(pageRoot, geometry -> {
                        if (!subscribing[0] && current == Session.this && (!sourceMount.active()
                                || geometry == null || !geometry.layerSourceAvailable(layer))) {
                            end(Session.this);
                        }
                    }));
                    subscribing[0] = false;
                    return new BindingActivation() {
                        @Override
                        public void refresh() {
                        }

                        @Override
                        public void close() {
                            end(Session.this);
                        }
                    };
                });
                return dialog;
            }

            private String summary() {
                Page value = result.get();
                return label("page").get() + " " + (value.pageCount == 0 ? 0 : value.pageIndex + 1)
                        + " / " + value.pageCount + " · " + value.totalItems + " " + label("items").get();
            }

            private SceneNode row(ReadableSignal<Entry> source) {
                Entry entry = source.get();
                SceneNode description = SceneAppearance.column(2).size(Size.fill(1), Size.natural())
                        .add(style.label(() -> entry.displayName, 0.95f, false))
                        .add(style.label(() -> entry.canonical == null ? entry.registry : entry.canonical,
                                0.8f, true));
                SceneNode content = SceneAppearance.row(8).size(Size.fill(1), Size.natural())
                        .add(icon(entry)).add(description);
                SceneNode actions = SceneLayouts.wrap(6);
                if (entry.expandable) {
                    actions.add(style.button(label("variants"), SceneCommand.of(this::alive, () -> browse(entry)),
                            Role.OUTLINE));
                }
                if (entry.canonical != null) {
                    actions.add(style.button(() -> (selected(entry) ? "✓ " : "") + label("select").get(),
                            SceneCommand.of(() -> alive() && selectable(entry), () -> select(entry)), Role.OUTLINE));
                }
                return SceneLayouts.split(content, actions, () -> new SceneLayouts.SplitOptions(
                        Math.round(page.theme().get().textStyle.logicalEm * 22), 8));
            }

            private SceneNode icon(Entry entry) {
                ItemStack stack = entry.icon();
                if (stack == null) {
                    return new SceneNode().bind(NodeBinding.value(page.theme(), (node, theme) -> {
                        int size = Math.round(theme.textStyle.logicalEm * 2.3f);
                        node.size(Size.fixed(size), Size.fixed(size));
                    }));
                }
                MinecraftItemSource source = new MinecraftItemSource(stack);
                return SceneImage.create(page, MinecraftImageServices.shared().images(), () -> source, () -> {
                    int size = Math.round(page.theme().get().textStyle.logicalEm * 2.3f);
                    return ImageOptions.defaults().size(Size.fixed(size), Size.fixed(size))
                            .alt(entry.displayName).tooltip(true);
                });
            }
        }
    }
}
