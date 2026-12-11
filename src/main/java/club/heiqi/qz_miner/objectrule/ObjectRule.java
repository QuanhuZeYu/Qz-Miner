package club.heiqi.qz_miner.objectrule;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import club.heiqi.qz_miner.chain.mode.ChainSubMode;

/** 一条不可变规则；作用域和成员只保存稳定业务标识。 */
public final class ObjectRule {
    public static final int MAX_ID_LENGTH = 64;
    public static final int MAX_MEMBERS = 128;

    public enum Effect {
        LINK("link"),
        EXCLUDE("exclude");

        private final String id;

        Effect(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        public static Effect fromId(String id) {
            for (Effect effect : values()) {
                if (effect.id.equals(id)) {
                    return effect;
                }
            }
            throw new IllegalArgumentException("未知规则效果: " + id);
        }
    }

    public enum ModeSelection {
        ALL("all"),
        SELECTED("selected");

        private final String id;

        ModeSelection(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        public static ModeSelection fromId(String id) {
            for (ModeSelection selection : values()) {
                if (selection.id.equals(id)) {
                    return selection;
                }
            }
            throw new IllegalArgumentException("未知模式选择方式: " + id);
        }
    }

    public static final class Scope {
        private final RuleOperation operation;
        private final ModeSelection modeSelection;
        private final List<String> modes;

        public Scope(RuleOperation operation, ModeSelection modeSelection, List<String> modes) {
            if (operation == null || operation == RuleOperation.NONE || modeSelection == null || modes == null) {
                throw new IllegalArgumentException("规则必须声明有效操作、模式选择方式与模式列表");
            }
            if (modeSelection == ModeSelection.ALL && !modes.isEmpty()) {
                throw new IllegalArgumentException("all 作用域不能指定 modes");
            }
            if (modeSelection == ModeSelection.SELECTED && modes.isEmpty()) {
                throw new IllegalArgumentException("selected 作用域必须指定 modes");
            }
            if (modes.size() > ChainSubMode.values().length) {
                throw new IllegalArgumentException("作用域模式数量超限");
            }
            Set<String> selected = new HashSet<String>();
            for (String id : modes) {
                boolean known = false;
                for (ChainSubMode mode : operation.modes()) {
                    if (mode.getRuleId().equals(id)) {
                        known = true;
                        break;
                    }
                }
                if (!known || !selected.add(id)) {
                    throw new IllegalArgumentException("模式未知、重复或不属于该操作: " + id);
                }
            }
            List<String> ordered = new ArrayList<String>();
            for (ChainSubMode mode : operation.modes()) {
                if (selected.contains(mode.getRuleId())) {
                    ordered.add(mode.getRuleId());
                }
            }
            this.operation = operation;
            this.modeSelection = modeSelection;
            this.modes = Collections.unmodifiableList(ordered);
        }

        public RuleOperation operation() {
            return operation;
        }

        public ModeSelection modeSelection() {
            return modeSelection;
        }

        public List<String> modes() {
            return modes;
        }

        public boolean matches(ChainSubMode mode) {
            return mode != null && mode.getRuleOperation() == operation
                    && (modeSelection == ModeSelection.ALL || modes.contains(mode.getRuleId()));
        }

        public Map<String, Object> toConfig() {
            Map<String, Object> value = new LinkedHashMap<String, Object>();
            value.put("operation", operation.id());
            value.put("modeSelection", modeSelection.id());
            value.put("modes", modes);
            return Collections.unmodifiableMap(value);
        }
    }

    private final String id;
    private final Effect effect;
    private final Scope scope;
    private final List<BlockSelector> members;
    private final Map<String, MetadataDomain> domains;
    private final Map<String, Object> config;

    public ObjectRule(String id, Effect effect, Scope scope, List<BlockSelector> members) {
        if (id == null || id.trim().isEmpty() || id.length() > MAX_ID_LENGTH) {
            throw new IllegalArgumentException("规则 id 不能为空且最长 64 字符");
        }
        if (effect == null || scope == null) {
            throw new IllegalArgumentException("规则必须声明 effect 与 scope");
        }
        if (scope.operation() == RuleOperation.REPLACEMENT && effect != Effect.EXCLUDE) {
            throw new IllegalArgumentException("replacement 仅接受 exclude");
        }
        if (members == null || members.isEmpty() || members.size() > MAX_MEMBERS) {
            throw new IllegalArgumentException("规则成员必须为 1..128 个选择器");
        }
        List<BlockSelector> copy = new ArrayList<BlockSelector>(members);
        Map<String, MetadataDomain> index = new LinkedHashMap<String, MetadataDomain>();
        List<String> canonical = new ArrayList<String>();
        for (BlockSelector member : copy) {
            if (member == null) {
                throw new IllegalArgumentException("规则成员不能为空");
            }
            MetadataDomain domain = MetadataDomain.from(member);
            MetadataDomain previous = index.get(member.registry());
            index.put(member.registry(), previous == null ? domain : previous.union(domain));
            canonical.add(member.canonical());
        }
        this.id = id;
        this.effect = effect;
        this.scope = scope;
        this.members = Collections.unmodifiableList(copy);
        domains = Collections.unmodifiableMap(index);
        Map<String, Object> value = new LinkedHashMap<String, Object>();
        value.put("id", id);
        value.put("effect", effect.id());
        value.put("scope", scope.toConfig());
        value.put("members", Collections.unmodifiableList(canonical));
        config = Collections.unmodifiableMap(value);
    }

    public String id() {
        return id;
    }

    public Effect effect() {
        return effect;
    }

    public Scope scope() {
        return scope;
    }

    public List<BlockSelector> members() {
        return members;
    }

    public boolean matches(String registry, int meta) {
        MetadataDomain domain = domains.get(registry);
        return domain != null && domain.matches(meta);
    }

    public Map<String, Object> toConfig() {
        return config;
    }

    Map<String, MetadataDomain> domains() {
        return domains;
    }
}
