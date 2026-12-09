package club.heiqi.qz_miner.toolswap;

/** 本轮工具授权模式，配置 id 与 wire code 独立于 ordinal。 */
public enum MiningToolMode {

    HELD_ONLY("held_only", 0),
    TOOL_POOL("tool_pool", 1);

    private final String id;
    private final int wireCode;

    MiningToolMode(String id, int wireCode) {
        this.id = id;
        this.wireCode = wireCode;
    }

    public String id() {
        return id;
    }

    public int wireCode() {
        return wireCode;
    }

    /** @return 严格匹配的模式；未知值或 null 返回 null。 */
    public static MiningToolMode fromId(String id) {
        for (MiningToolMode mode : values()) {
            if (mode.id.equals(id)) {
                return mode;
            }
        }
        return null;
    }

    /** @return 匹配的模式；未知 wire code 返回 null。 */
    public static MiningToolMode fromWireCode(int wireCode) {
        for (MiningToolMode mode : values()) {
            if (mode.wireCode == wireCode) {
                return mode;
            }
        }
        return null;
    }

    public static String[] ids() {
        MiningToolMode[] modes = values();
        String[] ids = new String[modes.length];
        for (int i = 0; i < modes.length; i++) {
            ids[i] = modes[i].id;
        }
        return ids;
    }
}
