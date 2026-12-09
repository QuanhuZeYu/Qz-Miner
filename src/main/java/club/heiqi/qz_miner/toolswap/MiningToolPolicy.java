package club.heiqi.qz_miner.toolswap;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 玩家单轮的不可变工具授权；服务器开关只收窄授权。 */
public final class MiningToolPolicy {

    private static final MiningToolPolicy HELD_ONLY = new MiningToolPolicy(
            MiningToolMode.HELD_ONLY, Collections.<ToolSelector>emptyList());

    private final MiningToolMode mode;
    private final List<ToolSelector> selectors;

    private MiningToolPolicy(MiningToolMode mode, List<ToolSelector> selectors) {
        this.mode = mode;
        this.selectors = Collections.unmodifiableList(new ArrayList<ToolSelector>(selectors));
    }

    public static MiningToolPolicy heldOnly() {
        return HELD_ONLY;
    }

    public static MiningToolPolicy of(MiningToolMode mode, List<ToolSelector> selectors) {
        if (mode == null || selectors == null) {
            throw new IllegalArgumentException("mode and selectors must not be null");
        }
        List<ToolSelector> copy = new ArrayList<ToolSelector>(selectors);
        for (ToolSelector selector : copy) {
            if (selector == null) {
                throw new IllegalArgumentException("tool selectors must not contain null");
            }
        }
        if (copy.isEmpty()) {
            return HELD_ONLY;
        }
        return new MiningToolPolicy(mode, copy);
    }

    public MiningToolMode mode() {
        return mode;
    }

    public List<ToolSelector> selectors() {
        return selectors;
    }

    public boolean allowsInventoryTool(ToolCandidate candidate) {
        if (mode != MiningToolMode.TOOL_POOL || candidate == null) {
            return false;
        }
        for (ToolSelector selector : selectors) {
            if (selector.matches(candidate)) {
                return true;
            }
        }
        return false;
    }

    public MiningToolPolicy restrictToServer(boolean enabled) {
        return enabled ? this : HELD_ONLY;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof MiningToolPolicy)) {
            return false;
        }
        MiningToolPolicy that = (MiningToolPolicy) other;
        return mode == that.mode && selectors.equals(that.selectors);
    }

    @Override
    public int hashCode() {
        return 31 * mode.hashCode() + selectors.hashCode();
    }
}
