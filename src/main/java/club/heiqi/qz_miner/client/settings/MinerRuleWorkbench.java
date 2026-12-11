package club.heiqi.qz_miner.client.settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import club.heiqi.qz_miner.config.QzMinerConfigSchema;
import club.heiqi.qz_miner.objectrule.BlockSelector;
import club.heiqi.qz_miner.objectrule.ObjectRule;
import club.heiqi.qz_miner.objectrule.ObjectRuleParser;
import club.heiqi.qz_miner.objectrule.TargetPolicy;
import club.heiqi.qz_miner.objectrule.TargetPolicyExplanation;
import club.heiqi.qz_miner.objectrule.TargetPolicyExplanation.MemberMatch;
import club.heiqi.qz_miner.objectrule.TargetPolicyExplanation.RuleMatch;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance.Role;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneNotice;
import club.heiqi.uilib.ui.scene.control.ScenePagination;
import club.heiqi.uilib.ui.scene.control.SceneSelect;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.settings.SettingsFields;

/** 只读试算页面当前规则；输入和浏览状态不写配置，也不认领任何活动轮。 */
final class MinerRuleWorkbench {
    private static final String PREFIX = "settings.qz_miner.workbench.";
    private static final int RULE_PAGE_SIZE = 3;
    private static final int MEMBER_PAGE_SIZE = 3;
    private final ScenePageContext context;
    private final MinerSettingsAppearance appearance;
    private final Owner owner;
    private final ReadableSignal<Boolean> canBrowse;
    private final Function<String, ReadableSignal<String>> text;
    private final Consumer<String> reveal;
    private final boolean serverDraft;
    private final Signal<String> seed;
    private final Signal<String> target;
    private final Signal<ChainSubMode> mode;
    private final Signal<Integer> rulePage;
    private final ReadableSignal<SourceRules> server;
    private final ReadableSignal<SourceRules> player;
    private final ReadableSignal<Input> seedInput;
    private final ReadableSignal<Input> targetInput;
    private final ReadableSignal<TargetPolicyExplanation> explanation;
    private final ReadableSignal<List<RuleMatch>> evidence;

    /** null 来源表示尚未知；只读服务器正文必须由调用者传完整确认，不能传本机替代值。 */
    MinerRuleWorkbench(ScenePageContext context, ReadableSignal<?> serverValues, ReadableSignal<?> playerValues,
            MinerSettingsAccess access, ReadableSignal<Boolean> canBrowse,
            Function<String, ReadableSignal<String>> text, Consumer<String> reveal) {
        this.context = context;
        this.canBrowse = canBrowse;
        this.text = text;
        this.reveal = reveal;
        serverDraft = access.canEdit(QzMinerConfigSchema.SERVER_OBJECT_RULES);
        appearance = new MinerSettingsAppearance(context);
        owner = context.scope().child();
        seed = context.domain().signal("");
        target = context.domain().signal("");
        mode = context.domain().signal(ChainSubMode.CHAIN_BASE);
        rulePage = context.domain().signal(0);
        SourceReader serverReader = new SourceReader("server.objectRules", true);
        SourceReader playerReader = new SourceReader("player.objectRules", false);
        server = context.domain().computed(owner, () -> serverReader.read(serverValues.get()));
        player = context.domain().computed(owner, () -> playerReader.read(playerValues.get()));
        ReadableSignal<TargetPolicy> policy = context.domain().computed(owner, () -> {
            SourceRules constraints = server.get();
            SourceRules preferences = player.get();
            if (!constraints.valid() || !preferences.valid()) {
                return null;
            }
            // revision 0 仅是无版本试算身份；不把草稿标记为服务端已接受或本轮采用。
            return TargetPolicy.of(0L, 0L, constraints.parsed.rules(), preferences.parsed.rules());
        });
        seedInput = context.domain().computed(owner, () -> Input.parse(seed.get()));
        targetInput = context.domain().computed(owner, () -> Input.parse(target.get()));
        explanation = context.domain().computed(owner, () -> {
            TargetPolicy current = policy.get();
            BlockSelector origin = seedInput.get().object;
            BlockSelector candidate = targetInput.get().object;
            return current == null || origin == null || candidate == null ? null
                    : TargetPolicyExplanation.of(current, mode.get(), origin, candidate);
        });
        evidence = context.domain().computed(owner, this::applicableEvidence);
    }

    SceneNode create() {
        SettingsFields fields = new SettingsFields(context);
        SceneNode root = appearance.group(label("title"), label("help")).own(owner).own(appearance.scope);
        root.add(appearance.label(() -> label("basis").get() + " · "
                + label(!server.get().known() ? "server_unknown" : serverDraft ? "server_draft"
                        : "server_confirmed").get() + " · " + label("player_draft").get(), 0.86f, true));
        List<SceneSelect.Option<ChainSubMode>> modes = new ArrayList<SceneSelect.Option<ChainSubMode>>();
        for (ChainSubMode subMode : ChainSubMode.values()) {
            modes.add(new SceneSelect.Option<ChainSubMode>(subMode, text.apply(subMode.getDisplayNameKey()), canBrowse));
        }
        root.add(fields.choice(label("mode"), () -> mode.get().getRuleId(), () -> modes, mode, next -> {
            mode.set(next);
            rulePage.set(0);
        }, canBrowse, () -> ""));
        root.add(fields.text(label("seed"), label("seed.help"), seed, this::seed, canBrowse,
                () -> inputError(seedInput.get())));
        root.add(MinerObjectSelector.create(context, MinerSelectorCatalog.Domain.BLOCK, true,
                canBrowse, text, this::seed));
        root.add(fields.text(label("target"), label("target.help"), target, this::target, canBrowse,
                () -> inputError(targetInput.get())));
        root.add(MinerObjectSelector.create(context, MinerSelectorCatalog.Domain.BLOCK, true,
                canBrowse, text, this::target));
        root.add(SceneNotice.create(context, context.theme(), this::result));
        root.add(sourceIssue(server));
        root.add(sourceIssue(player));
        root.add(appearance.label(() -> label(explanation.get() != null && explanation.get().seedExcluded()
                ? "seed.excluded" : "seed.clear").get(), 0.86f, true)
                .bind(NodeBinding.value(() -> explanation.get() != null, SceneNode::visible)));
        root.add(appearance.label(() -> label("scope_ignored").get() + " "
                + (explanation.get() == null ? 0 : explanation.get().rules().size() - evidence.get().size()),
                0.86f, true).bind(NodeBinding.value(() -> explanation.get() != null
                        && explanation.get().rules().size() > evidence.get().size(), SceneNode::visible)));
        root.add(appearance.label(label("empty"), 0.9f, true).bind(NodeBinding.value(
                () -> explanation.get() != null && evidence.get().isEmpty(), SceneNode::visible)));
        SceneNode matches = new SceneNode().size(Size.fill(1), Size.natural()).gap(16);
        matches.bind(NodeBinding.repeat(() -> page(evidence.get(), rulePage.get(), RULE_PAGE_SIZE),
                RuleMatch::path, this::rule));
        root.add(matches);
        root.add(pagination(rulePage, () -> evidence.get().size(), RULE_PAGE_SIZE, label("rules"))
                .bind(NodeBinding.value(() -> !evidence.get().isEmpty(), SceneNode::visible)));
        return root;
    }

    void seed(String value) {
        seed.set(Objects.requireNonNull(value, "种子输入"));
        rulePage.set(0);
    }

    void target(String value) {
        target.set(Objects.requireNonNull(value, "候选输入"));
        rulePage.set(0);
    }

    ReadableSignal<String> seedValue() {
        return seed;
    }

    ReadableSignal<String> targetValue() {
        return target;
    }

    private SceneNode sourceIssue(ReadableSignal<SourceRules> source) {
        SceneNode actions = SceneLayouts.wrap(8).add(appearance.button(label("locate"),
                SceneCommand.of(canBrowse, () -> reveal.accept(source.get().errorPath())), Role.OUTLINE));
        ReadableSignal<SceneLayouts.SplitOptions> layout = context.domain().computed(owner,
                () -> new SceneLayouts.SplitOptions(Math.round(context.theme().get().textStyle.logicalEm * 12),
                        context.theme().get().gap));
        return SceneLayouts.split(appearance.label(() -> label("source.invalid").get() + " · "
                + source.get().errorPath(), 0.86f, true), actions, layout)
                .bind(NodeBinding.value(() -> source.get().known() && !source.get().valid(), SceneNode::visible));
    }

    private SceneNode rule(ReadableSignal<RuleMatch> match) {
        Signal<Integer> memberPage = context.domain().signal(0);
        SceneNode row = appearance.group(() -> text.apply(match.get().source() == TargetPolicyExplanation.Source.SERVER
                ? "settings.qz_miner.rules.server.title" : "settings.qz_miner.rules.player.title").get()
                + " · " + match.get().rule().id() + " · "
                + text.apply("settings.qz_miner.rules.effect." + match.get().rule().effect().id()).get(),
                () -> match.get().path());
        row.add(appearance.label(() -> scope(match.get()), 0.86f, true));
        row.add(appearance.label(() -> matchSummary(match.get().seedMatched(), match.get().targetMatched()),
                0.86f, true));
        row.add(appearance.label(() -> label(match.get().linkActivated() ? "link.active" : "link.inactive").get(),
                0.86f, true).bind(NodeBinding.value(
                        () -> match.get().rule().effect() == ObjectRule.Effect.LINK, SceneNode::visible)));
        row.add(SceneLayouts.wrap(8).add(appearance.button(label("locate"),
                SceneCommand.of(canBrowse, () -> reveal.accept(match.get().path())), Role.OUTLINE)));
        SceneNode members = new SceneNode().size(Size.fill(1), Size.natural()).gap(8);
        members.bind(NodeBinding.repeat(() -> page(match.get().members(), memberPage.get(), MEMBER_PAGE_SIZE),
                MemberMatch::path, this::member));
        row.add(members);
        row.add(pagination(memberPage, () -> match.get().members().size(), MEMBER_PAGE_SIZE, label("member"))
                .bind(NodeBinding.value(() -> match.get().members().size() > MEMBER_PAGE_SIZE, SceneNode::visible)));
        return row.add(appearance.line());
    }

    private SceneNode member(ReadableSignal<MemberMatch> member) {
        SceneNode row = new SceneNode().size(Size.fill(1), Size.natural()).gap(4);
        row.add(appearance.readOnlyText(() -> label("member").get() + " " + (member.get().index() + 1),
                () -> member.get().path() + " · "
                        + matchSummary(member.get().seedMatched(), member.get().targetMatched()),
                () -> member.get().selector().canonical(), canBrowse, () -> ""));
        return row.add(SceneLayouts.wrap(8).add(appearance.button(label("locate"),
                SceneCommand.of(canBrowse, () -> reveal.accept(member.get().path())), Role.GHOST)));
    }

    private String scope(RuleMatch match) {
        ObjectRule.Scope scope = match.rule().scope();
        return label(match.scopeMatched() ? "scope.match" : "scope.miss").get() + " · "
                + text.apply("settings.qz_miner.rules.operation." + scope.operation().id()).get() + " · "
                + text.apply("settings.qz_miner.rules.modeSelection." + scope.modeSelection().id()).get()
                + (scope.modes().isEmpty() ? "" : " · " + String.join(", ", scope.modes()));
    }

    private String matchSummary(boolean seedMatch, boolean targetMatch) {
        return label(seedMatch ? "seed.match" : "seed.miss").get() + " · "
                + label(targetMatch ? "target.match" : "target.miss").get();
    }

    private List<RuleMatch> applicableEvidence() {
        TargetPolicyExplanation current = explanation.get();
        if (current == null) {
            return Collections.emptyList();
        }
        List<RuleMatch> matches = new ArrayList<RuleMatch>();
        for (RuleMatch match : current.rules()) {
            if (match.scopeMatched()) {
                matches.add(match);
            }
        }
        Collections.sort(matches, Comparator.comparingInt(MinerRuleWorkbench::priority));
        return Collections.unmodifiableList(matches);
    }

    private static int priority(RuleMatch match) {
        if (match.rule().effect() == ObjectRule.Effect.EXCLUDE) {
            return match.targetMatched() ? 0 : 1;
        }
        if (match.linkActivated()) {
            return match.targetMatched() ? 2 : 3;
        }
        return 4;
    }

    private SceneNotice.Message result() {
        if (!server.get().known() || !player.get().known()) {
            return new SceneNotice.Message(SceneNotice.Kind.WARNING, label("result.unknown").get(),
                    label("authority").get());
        }
        if (!server.get().valid() || !player.get().valid()) {
            return new SceneNotice.Message(SceneNotice.Kind.ERROR, label("result.invalid").get(),
                    label("source.invalid").get());
        }
        TargetPolicyExplanation current = explanation.get();
        if (current == null) {
            boolean missing = seed.get().isEmpty() || target.get().isEmpty();
            return new SceneNotice.Message(missing ? SceneNotice.Kind.INFO : SceneNotice.Kind.ERROR,
                    label(missing ? "input.required" : "result.invalid").get(), label("authority").get());
        }
        String result;
        SceneNotice.Kind kind;
        switch (current.outcome()) {
            case EXCLUDED:
                result = "result.excluded";
                kind = SceneNotice.Kind.WARNING;
                break;
            case LINKED:
                result = "result.linked";
                kind = SceneNotice.Kind.INFO;
                break;
            default:
                result = "result.base";
                kind = SceneNotice.Kind.INFO;
        }
        return new SceneNotice.Message(kind, label(result).get(), label("authority").get());
    }

    private SceneNode pagination(Signal<Integer> index, ReadableSignal<Integer> count, int pageSize,
            ReadableSignal<String> title) {
        ReadableSignal<Integer> current = () -> currentPage(index.get(), count.get(), pageSize);
        return ScenePagination.create(context, context.theme(), () -> {
            int total = count.get();
            int start = total == 0 ? 0 : current.get() * pageSize + 1;
            int end = Math.min((current.get() + 1) * pageSize, total);
            return title.get() + " " + start + "–" + end + " / " + total;
        }, text.apply("settings.qz_miner.list.page_prev"),
                SceneCommand.of(() -> canBrowse.get() && current.get() > 0,
                        () -> index.set(current.get() - 1)),
                text.apply("settings.qz_miner.list.page_next"),
                SceneCommand.of(() -> canBrowse.get() && (current.get() + 1) * pageSize < count.get(),
                        () -> index.set(current.get() + 1)));
    }

    private String inputError(Input input) {
        return input.error.isEmpty() ? "" : label(input.error).get();
    }

    private ReadableSignal<String> label(String key) {
        return text.apply(PREFIX + key);
    }

    private static int currentPage(int index, int count, int pageSize) {
        return Math.max(0, Math.min(index, Math.max(0, (count - 1) / pageSize)));
    }

    private static <T> List<T> page(List<T> values, int index, int pageSize) {
        int start = currentPage(index, values.size(), pageSize) * pageSize;
        return values.subList(start, Math.min(start + pageSize, values.size()));
    }

    private static final class Input {
        final BlockSelector object;
        final String error;

        private Input(BlockSelector object, String error) {
            this.object = object;
            this.error = error;
        }

        static Input parse(String value) {
            if (value.isEmpty()) {
                return new Input(null, "");
            }
            try {
                BlockSelector selector = ObjectRuleParser.parseSelector(value);
                return selector.specificity() == BlockSelector.Specificity.SINGLE ? new Input(selector, "")
                        : new Input(null, "input.single");
            } catch (IllegalArgumentException failure) {
                return new Input(null, "input.invalid");
            }
        }
    }

    private static final class SourceRules {
        final ObjectRuleParser.ParseResult parsed;

        SourceRules(ObjectRuleParser.ParseResult parsed) {
            this.parsed = parsed;
        }

        boolean known() {
            return parsed != null;
        }

        boolean valid() {
            return known() && parsed.isValid();
        }

        String errorPath() {
            return known() && !parsed.errors().isEmpty() ? parsed.errors().keySet().iterator().next() : "";
        }
    }

    /** 来源遵循页面不可变值约定；无关字段 revision 不重新解析或编译规则。 */
    private static final class SourceReader {
        private final String path;
        private final boolean server;
        private Object previous;
        private SourceRules projection;

        SourceReader(String path, boolean server) {
            this.path = path;
            this.server = server;
        }

        SourceRules read(Object value) {
            if (projection == null || !Objects.equals(previous, value)) {
                previous = value;
                projection = new SourceRules(value == null ? null : ObjectRuleParser.parse(value, path, server));
            }
            return projection;
        }
    }
}
