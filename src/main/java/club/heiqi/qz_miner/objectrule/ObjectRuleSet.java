package club.heiqi.qz_miner.objectrule;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 同一来源的不可变规则，规范配置值可直接用于提交和内容比较。 */
public final class ObjectRuleSet {
    public static final int MAX_RULES = 64;
    public static final int MAX_TOTAL_MEMBERS = 2048;
    public static final ObjectRuleSet EMPTY = new ObjectRuleSet(Collections.<ObjectRule>emptyList());

    private final List<ObjectRule> rules;
    private final List<Map<String, Object>> config;
    private final int totalMembers;

    public ObjectRuleSet(List<ObjectRule> rules) {
        if (rules == null || rules.size() > MAX_RULES) {
            throw new IllegalArgumentException("单一来源最多 64 条规则");
        }
        List<ObjectRule> copy = new ArrayList<ObjectRule>(rules);
        List<Map<String, Object>> values = new ArrayList<Map<String, Object>>();
        Set<String> ids = new HashSet<String>();
        int count = 0;
        for (ObjectRule rule : copy) {
            if (rule == null || !ids.add(rule.id())) {
                throw new IllegalArgumentException("同一来源规则 id 必须非空且唯一");
            }
            count += rule.members().size();
            values.add(rule.toConfig());
        }
        if (count > MAX_TOTAL_MEMBERS) {
            throw new IllegalArgumentException("单一来源规则成员总数最多 2048");
        }
        this.rules = Collections.unmodifiableList(copy);
        config = Collections.unmodifiableList(values);
        totalMembers = count;
    }

    public List<ObjectRule> rules() {
        return rules;
    }

    public List<Map<String, Object>> toConfig() {
        return config;
    }

    public int totalMembers() {
        return totalMembers;
    }
}
