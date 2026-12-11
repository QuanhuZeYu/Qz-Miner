package club.heiqi.qz_miner.chain.client;

import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.chain.mode.ChainMode;
import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import club.heiqi.qz_miner.chain.planner.ChainTarget;
import club.heiqi.qz_miner.chain.selection.CuboidBounds;
import club.heiqi.qz_miner.chain.state.TargetPolicyRoundAnchor;
import club.heiqi.qz_miner.config.CommittedSnapshot;
import club.heiqi.qz_miner.config.ConfigBootstrap;
import club.heiqi.qz_miner.objectrule.TargetPolicy;

/**
 * 冻结世界、目标、模式、空间参数、视觉设置与配置代际的预览输入快照。
 * 语义维度变化立即换代，仅目标变化由控制器去抖；值相同的视觉快照沿用当前代。
 * 生产侧先用无分配比较判定变化，确定换代后构造快照。
 */
public final class PreviewInputSnapshot {

    private final Object world;
    private final ChainTarget target;
    private final int concreteFace;
    private final ChainMode mode;
    private final ChainSubMode subMode;
    private final int radius;
    private final int maxTargets;
    private final ChainPreviewVisualSettings visualSettings;
    private final long configRevision;
    private final TargetPolicy targetPolicy;
    private final TargetPolicyRoundAnchor requestAnchor;

    /**
     * 显式构造（生产侧由 ChainPreviewController 采样后构造）。
     *
     * @param world 世界引用身份（引用比较，null = 无世界）
     * @param target 当前瞄准目标
     * @param concreteFace 归一化命中面
     * @param mode 主模式
     * @param subMode 子模式
     * @param radius 生效预览半径
     * @param maxTargets 生效预览上限
     * @param visualSettings 当前视觉设置快照（值比较）
     * @param configRevision 启动预览时的配置提交 epoch（无提交为 0）
     * @param targetPolicy 本代已确认的完整目标策略（null = 未确认）
     */
    public PreviewInputSnapshot(
            Object world,
            ChainTarget target,
            int concreteFace,
            ChainMode mode,
            ChainSubMode subMode,
            int radius,
            int maxTargets,
            ChainPreviewVisualSettings visualSettings,
            long configRevision,
            TargetPolicy targetPolicy) {
        this(world, target, concreteFace, mode, subMode, radius, maxTargets, visualSettings, configRevision,
                targetPolicy, null);
    }

    /** 冻结完整请求空间证据；缺 anchor 的调用方仍可比较输入，但不能据此重建服务端活动轮。 */
    public PreviewInputSnapshot(
            Object world,
            ChainTarget target,
            int concreteFace,
            ChainMode mode,
            ChainSubMode subMode,
            int radius,
            int maxTargets,
            ChainPreviewVisualSettings visualSettings,
            long configRevision,
            TargetPolicy targetPolicy,
            TargetPolicyRoundAnchor requestAnchor) {
        this.world = world;
        this.target = target;
        this.concreteFace = concreteFace;
        this.mode = mode;
        this.subMode = subMode;
        this.radius = radius;
        this.maxTargets = maxTargets;
        this.visualSettings = visualSettings;
        this.configRevision = configRevision;
        this.targetPolicy = targetPolicy;
        this.requestAnchor = requestAnchor;
    }

    /** 只替换规则确认身份，继续持有本轮冻结的目标、空间与配置来源。 */
    PreviewInputSnapshot withTargetPolicy(TargetPolicy policy) {
        if (targetPolicy == policy) {
            return this;
        }
        return new PreviewInputSnapshot(world, target, concreteFace, mode, subMode, radius, maxTargets,
                visualSettings, configRevision, policy, requestAnchor);
    }

    /** @return 世界引用（引用身份） */
    public Object getWorld() {
        return world;
    }

    /** @return 当前瞄准目标 */
    public ChainTarget getTarget() {
        return target;
    }

    /** @return 归一化命中面 */
    public int getConcreteFace() {
        return concreteFace;
    }

    /** @return 主模式 */
    public ChainMode getMode() {
        return mode;
    }

    /** @return 子模式 */
    public ChainSubMode getSubMode() {
        return subMode;
    }

    /** @return 生效预览半径 */
    public int getRadius() {
        return radius;
    }

    /** @return 生效预览上限 */
    public int getMaxTargets() {
        return maxTargets;
    }

    /** @return 视觉设置快照（值比较） */
    public ChainPreviewVisualSettings getVisualSettings() {
        return visualSettings;
    }

    /** @return 启动预览时冻结的配置提交 epoch（无提交为 0） */
    public long getConfigRevision() {
        return configRevision;
    }

    /** @return 本代已确认的完整目标策略 */
    public TargetPolicy getTargetPolicy() {
        return targetPolicy;
    }

    /** @return 预览接受输入时冻结的全量请求空间身份，不是显示收窄范围。 */
    public TargetPolicyRoundAnchor getRequestAnchor() {
        return requestAnchor;
    }

    /**
     * @param other 候选快照
     * @return 除 target 外的任一语义维度是否不同（语义变化必须立即换 generation）
     */
    public boolean differsInSemanticIdentity(PreviewInputSnapshot other) {
        if (other == null) {
            return true;
        }
        return world != other.world
            || concreteFace != other.concreteFace
            || mode != other.mode
            || subMode != other.subMode
            || radius != other.radius
            || maxTargets != other.maxTargets
            || configRevision != other.configRevision
            || targetPolicy != other.targetPolicy
            || !sameRequestBounds(requestAnchor, other.requestAnchor)
            || !settingsEquals(visualSettings, other.visualSettings);
    }

    /**
     * @param other 候选快照
     * @return 两侧 target 相等（两侧均为 null 视为相同目标）；null 候选快照返回 false（保守）
     */
    public boolean hasSameTarget(PreviewInputSnapshot other) {
        return other != null && targetEquals(target, other.target);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof PreviewInputSnapshot)) {
            return false;
        }
        PreviewInputSnapshot that = (PreviewInputSnapshot) other;
        return world == that.world
            && concreteFace == that.concreteFace
            && radius == that.radius
            && maxTargets == that.maxTargets
            && configRevision == that.configRevision
            && targetPolicy == that.targetPolicy
            && java.util.Objects.equals(requestAnchor, that.requestAnchor)
            && mode == that.mode
            && subMode == that.subMode
            && targetEquals(target, that.target)
            && settingsEquals(visualSettings, that.visualSettings);
    }

    @Override
    public int hashCode() {
        int result = System.identityHashCode(world);
        result = 31 * result + (target == null ? 0 : target.hashCode());
        result = 31 * result + concreteFace;
        result = 31 * result + (mode == null ? 0 : mode.hashCode());
        result = 31 * result + (subMode == null ? 0 : subMode.hashCode());
        result = 31 * result + radius;
        result = 31 * result + maxTargets;
        result = 31 * result + (visualSettings == null ? 0 : visualSettings.hashCode());
        result = 31 * result + (int) (configRevision ^ (configRevision >>> 32));
        result = 31 * result + System.identityHashCode(targetPolicy);
        result = 31 * result + (requestAnchor == null ? 0 : requestAnchor.hashCode());
        return result;
    }

    @Override
    public String toString() {
        return "PreviewInputSnapshot{world=" + System.identityHashCode(world)
            + ", target=" + target
            + ", face=" + concreteFace
            + ", mode=" + mode
            + ", subMode=" + subMode
            + ", radius=" + radius
            + ", maxTargets=" + maxTargets
            + ", settings=" + visualSettings
            + ", configRev=" + configRevision
            + ", targetPolicy=" + targetPolicy
            + '}';
    }

    /**
     * 无分配比较：除 target 外的语义维度是否与当前快照不同。
     *
     * @param current 当前已接受快照；null 视为"需要重建"
     * @param world 本 tick 世界引用
     * @param concreteFace 本 tick 命中面
     * @param mode 本 tick 主模式
     * @param subMode 本 tick 子模式
     * @param radius 本 tick 生效半径
     * @param maxTargets 本 tick 生效上限
     * @param visualSettings 本 tick 视觉设置快照
     * @param configRevision 本 tick 配置 revision
     * @param targetPolicy 本 tick 已确认的完整目标策略
     * @return 是否需要立即换 generation（语义变化不走抖动窗口）
     */
    public static boolean semanticIdentityDiffers(
            PreviewInputSnapshot current,
            Object world,
            int concreteFace,
            ChainMode mode,
            ChainSubMode subMode,
            int radius,
            int maxTargets,
            ChainPreviewVisualSettings visualSettings,
            long configRevision,
            TargetPolicy targetPolicy) {
        if (current == null) {
            return true;
        }
        return current.world != world
            || current.concreteFace != concreteFace
            || current.mode != mode
            || current.subMode != subMode
            || current.radius != radius
            || current.maxTargets != maxTargets
            || current.configRevision != configRevision
            || current.targetPolicy != targetPolicy
            || !settingsEquals(current.visualSettings, visualSettings);
    }

    /**
     * 无分配比较：target 是否与当前快照不同。
     *
     * @param current 当前已接受快照；null 视为不同
     * @param target 本 tick 目标
     * @return 是否不同
     */
    public static boolean targetDiffers(PreviewInputSnapshot current, ChainTarget target) {
        return current == null || !targetEquals(current.target, target);
    }

    /** 全量请求界限变化立即换代；目标坐标仍交由原去抖窗口处理。 */
    static boolean requestBoundsDiffer(PreviewInputSnapshot current, int dimensionId,
            int requestedRadius, int requestedMaxBlocks, CuboidBounds cuboidBounds) {
        TargetPolicyRoundAnchor anchor = current == null ? null : current.requestAnchor;
        return anchor == null || anchor.getDimensionId() != dimensionId
                || anchor.getRequestedChainRadius() != requestedRadius
                || anchor.getRequestedChainMaxBlocks() != requestedMaxBlocks
                || !java.util.Objects.equals(anchor.getCuboidBounds(), cuboidBounds);
    }

    private static boolean sameRequestBounds(TargetPolicyRoundAnchor first, TargetPolicyRoundAnchor second) {
        if (first == second) {
            return true;
        }
        return first != null && second != null && first.getDimensionId() == second.getDimensionId()
                && first.getRequestedChainRadius() == second.getRequestedChainRadius()
                && first.getRequestedChainMaxBlocks() == second.getRequestedChainMaxBlocks()
                && java.util.Objects.equals(first.getCuboidBounds(), second.getCuboidBounds());
    }

    /** @return 当前配置 revision（ConfigBootstrap 提交 epoch；无提交为 0） */
    public static long currentConfigRevision() {
        CommittedSnapshot committed = ConfigBootstrap.currentCommittedSnapshot();
        return committed == null ? 0L : committed.epoch;
    }

    /** @return 当前已确认的完整目标策略；首次确认前返回 null，pending/rejected 保留旧确认。 */
    public static TargetPolicy currentTargetPolicy() {
        if (MyMod.chainStateService == null
                || !MyMod.chainStateService.getClientState().hasConfirmedTargetPolicy()) {
            return null;
        }
        return MyMod.chainStateService.getClientState().getConfirmedTargetPolicy();
    }

    private static boolean targetEquals(ChainTarget a, ChainTarget b) {
        return a == null ? b == null : a.equals(b);
    }

    private static boolean settingsEquals(
            ChainPreviewVisualSettings a, ChainPreviewVisualSettings b) {
        return a == b || (a != null && a.equals(b));
    }
}
