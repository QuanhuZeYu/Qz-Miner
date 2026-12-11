package club.heiqi.qz_miner.objectrule;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 严格解析统一规则；错误不产生部分规则或递归联动。 */
public final class ObjectRuleParser {
    private ObjectRuleParser() {
    }

    public static ParseResult parse(Object raw, String path, boolean serverConstraints) {
        if (path == null || path.isEmpty()) {
            throw new IllegalArgumentException("规则路径不能为空");
        }
        try {
            List<?> values = list(raw, path);
            if (values.size() > ObjectRuleSet.MAX_RULES) {
                throw invalid(path, "单一来源最多 64 条规则");
            }
            List<ObjectRule> rules = new ArrayList<ObjectRule>();
            Set<String> ids = new HashSet<String>();
            int totalMembers = 0;
            for (int i = 0; i < values.size(); i++) {
                String rulePath = path + "[" + i + "]";
                Map<?, ?> rule = object(values.get(i), rulePath, "id", "effect", "scope", "members");
                String id = string(rule.get("id"), rulePath + ".id");
                if (id.trim().isEmpty() || id.length() > ObjectRule.MAX_ID_LENGTH || !ids.add(id)) {
                    throw invalid(rulePath + ".id", "规则 id 必须唯一、非空且最长 64 字符");
                }
                ObjectRule.Effect effect;
                try {
                    effect = ObjectRule.Effect.fromId(string(rule.get("effect"), rulePath + ".effect"));
                } catch (IllegalArgumentException failure) {
                    throw invalid(rulePath + ".effect", failure.getMessage());
                }
                if (serverConstraints && effect != ObjectRule.Effect.EXCLUDE) {
                    throw invalid(rulePath + ".effect", "服务器规则仅接受 exclude");
                }
                String scopePath = rulePath + ".scope";
                Map<?, ?> scope = object(rule.get("scope"), scopePath, "operation", "modeSelection", "modes");
                RuleOperation operation;
                ObjectRule.ModeSelection selection;
                try {
                    operation = RuleOperation.fromId(string(scope.get("operation"), scopePath + ".operation"));
                } catch (IllegalArgumentException failure) {
                    throw invalid(scopePath + ".operation", failure.getMessage());
                }
                if (operation == RuleOperation.NONE) {
                    throw invalid(scopePath + ".operation", "只读模式没有可写规则操作");
                }
                try {
                    selection = ObjectRule.ModeSelection.fromId(
                            string(scope.get("modeSelection"), scopePath + ".modeSelection"));
                } catch (IllegalArgumentException failure) {
                    throw invalid(scopePath + ".modeSelection", failure.getMessage());
                }
                List<?> rawModes = list(scope.containsKey("modes") ? scope.get("modes")
                        : Collections.emptyList(), scopePath + ".modes");
                if (rawModes.size() > operation.modes().size()) {
                    throw invalid(scopePath + ".modes", "作用域模式数量超过该操作的实际模式数");
                }
                List<String> modes = new ArrayList<String>();
                for (int j = 0; j < rawModes.size(); j++) {
                    modes.add(string(rawModes.get(j), scopePath + ".modes[" + j + "]"));
                }
                ObjectRule.Scope parsedScope;
                try {
                    parsedScope = new ObjectRule.Scope(operation, selection, modes);
                } catch (IllegalArgumentException failure) {
                    throw invalid(scopePath, failure.getMessage());
                }
                List<?> rawMembers = list(rule.get("members"), rulePath + ".members");
                if (rawMembers.isEmpty() || rawMembers.size() > ObjectRule.MAX_MEMBERS) {
                    throw invalid(rulePath + ".members", "每条规则需要 1..128 个选择器");
                }
                totalMembers += rawMembers.size();
                if (totalMembers > ObjectRuleSet.MAX_TOTAL_MEMBERS) {
                    throw invalid(rulePath + ".members", "单一来源规则成员总数最多 2048");
                }
                List<BlockSelector> members = new ArrayList<BlockSelector>();
                for (int j = 0; j < rawMembers.size(); j++) {
                    String memberPath = rulePath + ".members[" + j + "]";
                    try {
                        members.add(parseSelector(string(rawMembers.get(j), memberPath)));
                    } catch (IllegalArgumentException failure) {
                        throw invalid(memberPath, failure.getMessage());
                    }
                }
                try {
                    rules.add(new ObjectRule(id, effect, parsedScope, members));
                } catch (IllegalArgumentException failure) {
                    throw invalid(rulePath, failure.getMessage());
                }
            }
            return ParseResult.valid(rules.isEmpty() ? ObjectRuleSet.EMPTY : new ObjectRuleSet(rules));
        } catch (Invalid failure) {
            return ParseResult.invalid(failure.path, failure.getMessage());
        }
    }

    private static Map<?, ?> object(Object value, String path, String... fields) {
        if (!(value instanceof Map)) {
            throw invalid(path, "必须是对象");
        }
        Map<?, ?> map = (Map<?, ?>) value;
        List<String> allowed = Arrays.asList(fields);
        for (Object key : map.keySet()) {
            if (!(key instanceof String) || !allowed.contains(key)) {
                throw invalid(path + "." + key, "未知规则字段: " + key);
            }
        }
        return map;
    }

    private static List<?> list(Object value, String path) {
        if (!(value instanceof List)) {
            throw invalid(path, "必须是列表");
        }
        return (List<?>) value;
    }

    private static String string(Object value, String path) {
        if (!(value instanceof String)) {
            throw invalid(path, "必须是字符串");
        }
        return (String) value;
    }

    private static Invalid invalid(String path, String message) {
        return new Invalid(path, path + ": " + message);
    }

    /** 解析完整非负 int metadata，合法但未知的 registry 只按文本保留。 */
    public static BlockSelector parseSelector(String value) {
        if (value == null || value.isEmpty() || value.length() > BlockSelector.MAX_CANONICAL_LENGTH) {
            throw new IllegalArgumentException("选择器为空或超过 1024 字节");
        }
        int at = value.lastIndexOf('@');
        if (at <= 0 || at == value.length() - 1 || at != value.indexOf('@')) {
            throw new IllegalArgumentException("选择器必须为 registry@metadata");
        }
        String registry = value.substring(0, at);
        String metadata = value.substring(at + 1);
        if (metadata.equals("*")) {
            return BlockSelector.wildcard(registry);
        }
        if (metadata.length() >= 3 && metadata.charAt(0) == '['
                && metadata.charAt(metadata.length() - 1) == ']') {
            String[] parts = metadata.substring(1, metadata.length() - 1).split(",", -1);
            List<Integer> values = new ArrayList<Integer>();
            for (String part : parts) {
                values.add(Integer.valueOf(parseMeta(part)));
            }
            return BlockSelector.set(registry, values);
        }
        return BlockSelector.single(registry, parseMeta(metadata));
    }

    private static int parseMeta(String value) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("metadata 不能为空");
        }
        for (int i = 0; i < value.length(); i++) {
            char digit = value.charAt(i);
            if (digit < '0' || digit > '9') {
                throw new IllegalArgumentException("metadata 必须为非负十进制整数");
            }
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("metadata 超过 Integer.MAX_VALUE", failure);
        }
    }

    private static final class Invalid extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        private final String path;

        Invalid(String path, String message) {
            super(message);
            this.path = path;
        }
    }

    public static final class ParseResult {
        private final ObjectRuleSet rules;
        private final Map<String, String> errors;

        private ParseResult(ObjectRuleSet rules, Map<String, String> errors) {
            this.rules = rules;
            this.errors = Collections.unmodifiableMap(new LinkedHashMap<String, String>(errors));
        }

        static ParseResult valid(ObjectRuleSet rules) {
            return new ParseResult(rules, Collections.<String, String>emptyMap());
        }

        static ParseResult invalid(String path, String message) {
            return new ParseResult(null, Collections.singletonMap(path, message));
        }

        public boolean isValid() {
            return rules != null && errors.isEmpty();
        }

        public ObjectRuleSet rules() {
            return rules;
        }

        public Map<String, String> errors() {
            return errors;
        }

        public String error() {
            return errors.isEmpty() ? null : errors.values().iterator().next();
        }
    }
}
