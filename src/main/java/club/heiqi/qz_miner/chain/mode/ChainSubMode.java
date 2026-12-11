package club.heiqi.qz_miner.chain.mode;

import club.heiqi.qz_miner.objectrule.RuleOperation;

/**
 * 连锁子模式定义。
 */
public enum ChainSubMode {
    /**
     * CHAIN 默认子模式。
     */
    CHAIN_BASE(ChainMode.CHAIN, true, false, false),
    /**
     * CHAIN 宽泛矿石匹配子模式。
     */
    CHAIN_ORE(ChainMode.CHAIN, false, true, false),
    /**
     * CHAIN 伐木子模式。
     */
    CHAIN_LOGGING(ChainMode.CHAIN, false, false, true),
    /**
     * AREA 同类匹配子模式。
     */
    AREA_SAME_BLOCK(ChainMode.AREA, true, false, false),
    /**
     * AREA 仅要求可收获的子模式。
     */
    AREA_HARVESTABLE_ALL(ChainMode.AREA, false, false, false),
    /**
     * AREA 宽泛矿石匹配子模式。
     */
    AREA_ORE(ChainMode.AREA, false, true, false),
    /**
     * AREA 指向性隧道子模式。
     */
    AREA_TUNNEL(ChainMode.AREA, false, false, false),
    /**
     * AREA 区段清理子模式。
     */
    AREA_SECTION_CLEAR(ChainMode.AREA, false, false, false),
    /**
     * INTERACT 默认子模式。
     */
    INTERACT_BASE(ChainMode.INTERACT, true, false, false),
    /**
     * INTERACT 作物交互子模式。
     */
    INTERACT_CROP(ChainMode.INTERACT, false, false, false),
    /**
     * SPECIAL LootGames 扫雷预览子模式。
     */
    SPECIAL_LOOTGAMES_MINESWEEPER(ChainMode.SPECIAL, false, false, false),
    /**
     * SPECIAL GT 线缆替换子模式。
     */
    SPECIAL_GT_CABLE_REPLACE(ChainMode.SPECIAL, false, false, false),
    /**
     * INTERACT 同种液体源交互子模式。
     */
    INTERACT_LIQUID_SOURCE(ChainMode.INTERACT, false, false, false),
    /**
     * INTERACT 可靠未成熟作物施肥子模式。
     */
    INTERACT_FERTILIZE_IMMATURE_CROP(ChainMode.INTERACT, false, false, false),
    /**
     * AREA 双点立方体清空子模式。
     */
    AREA_CUBOID_CLEAR(ChainMode.AREA, false, false, false);

    private final ChainMode parentMode;
    private final boolean sameBlockMatchRequired;
    private final boolean oreMatchRequired;
    private final boolean logMatchRequired;

    ChainSubMode(ChainMode parentMode, boolean sameBlockMatchRequired, boolean oreMatchRequired) {
        this(parentMode, sameBlockMatchRequired, oreMatchRequired, false);
    }

    ChainSubMode(ChainMode parentMode, boolean sameBlockMatchRequired, boolean oreMatchRequired, boolean logMatchRequired) {
        this.parentMode = parentMode;
        this.sameBlockMatchRequired = sameBlockMatchRequired;
        this.oreMatchRequired = oreMatchRequired;
        this.logMatchRequired = logMatchRequired;
    }

    /**
     * 获取所属主模式。
     *
     * @return 所属主模式
     */
    public ChainMode getParentMode() {
        return parentMode;
    }

    /** 与持久化规则共用的稳定标识，不依赖枚举序号。 */
    public String getRuleId() {
        switch (this) {
            case CHAIN_BASE:
                return "chain_base";
            case CHAIN_ORE:
                return "chain_ore";
            case CHAIN_LOGGING:
                return "chain_logging";
            case AREA_SAME_BLOCK:
                return "area_same_block";
            case AREA_HARVESTABLE_ALL:
                return "area_harvestable_all";
            case AREA_ORE:
                return "area_ore";
            case AREA_TUNNEL:
                return "area_tunnel";
            case AREA_SECTION_CLEAR:
                return "area_section_clear";
            case AREA_CUBOID_CLEAR:
                return "area_cuboid_clear";
            case INTERACT_BASE:
                return "interact_base";
            case INTERACT_CROP:
                return "interact_crop";
            case INTERACT_LIQUID_SOURCE:
                return "interact_liquid_source";
            case INTERACT_FERTILIZE_IMMATURE_CROP:
                return "interact_fertilize_immature_crop";
            case SPECIAL_GT_CABLE_REPLACE:
                return "special_gt_cable_replace";
            case SPECIAL_LOOTGAMES_MINESWEEPER:
                return "special_lootgames_minesweeper";
            default:
                throw new IllegalStateException("未声明规则模式标识: " + this);
        }
    }

    /** 目标规则依据操作语义分类，不维护额外模式白名单。 */
    public RuleOperation getRuleOperation() {
        if (parentMode == ChainMode.CHAIN || parentMode == ChainMode.AREA) {
            return RuleOperation.MINING;
        }
        if (parentMode == ChainMode.INTERACT) {
            return RuleOperation.INTERACTION;
        }
        if (this == SPECIAL_GT_CABLE_REPLACE) {
            return RuleOperation.REPLACEMENT;
        }
        return RuleOperation.NONE;
    }

    /**
     * 判断当前子模式是否要求同类匹配。
     *
     * @return 是否要求同类匹配
     */
    public boolean requiresSameBlockMatch() {
        return sameBlockMatchRequired;
    }

    /**
     * 判断当前子模式是否允许宽泛矿石匹配。
     *
     * @return 是否按矿石类别匹配
     */
    public boolean requiresOreMatch() {
        return oreMatchRequired;
    }

    /**
     * 判断当前子模式是否要求原木匹配。
     *
     * @return 是否按原木类别匹配
     */
    public boolean requiresLogMatch() {
        return logMatchRequired;
    }

    /**
     * 获取用于 HUD 展示的中文名称。
     *
     * @return 中文名称
     */
    public String getDisplayNameKey() {
        switch (this) {
            case CHAIN_BASE:
                return "hud.qz_miner.sub_mode.chain.base";
            case CHAIN_ORE:
                return "hud.qz_miner.sub_mode.chain.ore";
            case CHAIN_LOGGING:
                return "hud.qz_miner.sub_mode.chain.logging";
            case AREA_SAME_BLOCK:
                return "hud.qz_miner.sub_mode.area.base";
            case AREA_HARVESTABLE_ALL:
                return "hud.qz_miner.sub_mode.area.all";
            case AREA_ORE:
                return "hud.qz_miner.sub_mode.area.ore";
            case AREA_TUNNEL:
                return "hud.qz_miner.sub_mode.area.tunnel";
            case AREA_SECTION_CLEAR:
                return "hud.qz_miner.sub_mode.area.section_clear";
            case AREA_CUBOID_CLEAR:
                return "hud.qz_miner.sub_mode.area.cuboid_clear";
            case INTERACT_BASE:
                return "hud.qz_miner.sub_mode.interact.base";
            case INTERACT_CROP:
                return "hud.qz_miner.sub_mode.interact.crop";
            case INTERACT_LIQUID_SOURCE:
                return "hud.qz_miner.sub_mode.interact.liquid_source";
            case INTERACT_FERTILIZE_IMMATURE_CROP:
                return "hud.qz_miner.sub_mode.interact.fertilize_immature_crop";
            case SPECIAL_LOOTGAMES_MINESWEEPER:
                return "hud.qz_miner.sub_mode.special.lootgames_minesweeper";
            case SPECIAL_GT_CABLE_REPLACE:
                return "hud.qz_miner.sub_mode.special.gt_cable_replace";
            default:
                return name();
        }
    }
}
