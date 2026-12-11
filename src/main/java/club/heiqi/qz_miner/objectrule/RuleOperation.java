package club.heiqi.qz_miner.objectrule;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import club.heiqi.qz_miner.chain.mode.ChainSubMode;

/** 规则按实际操作分类，NONE 只用于没有目标规则语义的模式。 */
public enum RuleOperation {
    MINING("mining"),
    INTERACTION("interaction"),
    REPLACEMENT("replacement"),
    NONE("none");

    private final String id;

    RuleOperation(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    public static String[] ids() {
        return new String[] { MINING.id, INTERACTION.id, REPLACEMENT.id };
    }

    public static RuleOperation fromId(String id) {
        for (RuleOperation operation : values()) {
            if (operation.id.equals(id)) {
                return operation;
            }
        }
        throw new IllegalArgumentException("未知规则操作: " + id);
    }

    public List<ChainSubMode> modes() {
        List<ChainSubMode> modes = new ArrayList<ChainSubMode>();
        for (ChainSubMode mode : ChainSubMode.values()) {
            if (this != NONE && mode.getRuleOperation() == this) {
                modes.add(mode);
            }
        }
        return Collections.unmodifiableList(modes);
    }
}
