package club.heiqi.qz_miner.chain.planner;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import club.heiqi.qz_miner.Config;
import club.heiqi.qz_miner.MyMod;
import club.heiqi.qz_miner.chain.mode.ChainMode;
import club.heiqi.qz_miner.chain.mode.ChainModeDefinition;
import club.heiqi.qz_miner.chain.mode.ChainModeRegistry;
import club.heiqi.qz_miner.chain.mode.ChainSubMode;
import club.heiqi.qz_miner.chain.mode.ChainSubModeRegistry;
import club.heiqi.qz_miner.chain.state.ChainSession;
import club.heiqi.qz_miner.compat.adapter.TileIdentityToken;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

/**
 * 规划运行时装配工厂。
 */
public final class ChainPlanningRuntimeFactory {

    /** 每个 planning round 最多输出的候选明细数。 */
    public static final int DEFAULT_DIAGNOSTIC_CANDIDATE_BUDGET = 12;

    private ChainPlanningRuntimeFactory() {}

    public static ChainPlanningRuntime createForServer(
        World world,
        EntityPlayer player,
        ChainSession session,
        BlockSeedSnapshot seedSnapshot) {
        return createForServer(world, player, session, seedSnapshot, null,
                captureToolCapabilitiesForMode(player, session));
    }

    /** 使用 round 级有界诊断器装配服务端规划运行时。 */
    public static ChainPlanningRuntime createForServer(
        World world,
        EntityPlayer player,
        ChainSession session,
        BlockSeedSnapshot seedSnapshot,
        PlanningDiagnostics diagnostics) {
        return createForServer(world, player, session, seedSnapshot, diagnostics,
                captureToolCapabilitiesForMode(player, session));
    }

    /** 使用 PlanStarted 主线程按顶层模式冻结的工具能力装配服务端规划运行时。 */
    public static ChainPlanningRuntime createForServer(
        World world,
        EntityPlayer player,
        ChainSession session,
        BlockSeedSnapshot seedSnapshot,
        PlanningDiagnostics diagnostics,
        PlanningToolCapabilitySnapshot capabilitySnapshot) {
        if (world == null || session == null || seedSnapshot == null) {
            return null;
        }

        session.getTraversalTargets().clear();
        int requestedRadius = session.getRequest().getRequestedChainRadius();
        int requestedMaxBlocks = session.getRequest().getRequestedChainMaxBlocks();
        int effectiveRadius = requestedRadius > 0 ? Math.min(Config.chainRadius, requestedRadius) : Config.chainRadius;
        int effectiveMaxBlocks = requestedMaxBlocks > 0 ? Math.min(Config.chainMaxBlocks, requestedMaxBlocks) : Config.chainMaxBlocks;
        if (session.getRequest().getSubMode() == ChainSubMode.SPECIAL_GT_CABLE_REPLACE) {
            // GT 按完整连通分量规划，半径使用 MAX_VALUE 哨兵；
            // 数量上限与执行前预检共同保证整个链路可原子替换。
            effectiveRadius = Integer.MAX_VALUE;
            effectiveMaxBlocks = Math.min(effectiveMaxBlocks, Config.cableReplaceMaxPerTick);
        }
        ChainSearchContext searchContext = createSearchContext(
            world,
            seedSnapshot,
            session.getRequest().getSubMode(),
            effectiveRadius,
            effectiveMaxBlocks,
            session.getTraversalTargets(), session.getRequest().getModeExtension());

        searchContext.setRuleReads(new LoadedPlanningWorldView(world, session, searchContext));
        ChainPlanningRuntime runtime = createRuntime(player, session, searchContext, session.getRequest().getMode(), diagnostics,
                capabilitySnapshot);
        if (runtime == null) searchContext.getRuleReads().close();
        return runtime;
    }

    public static ChainPlanningRuntime createForPreview(
        World world,
        EntityPlayer player,
        ChainSession session,
        BlockSeedSnapshot seedSnapshot,
        int maxRadius,
        int maxTargets) {
        if (world == null || seedSnapshot == null || session == null) {
            return null;
        }

        ChainSearchContext searchContext = createSearchContext(
            world,
            seedSnapshot,
            session.getRequest().getSubMode(),
            maxRadius,
            maxTargets,
            new ConcurrentLinkedQueue<ChainTarget>(), session.getRequest().getModeExtension());

        PlanningToolCapabilitySnapshot capabilitySnapshot = captureToolCapabilitiesForMode(player, session);
        ChainBlockMatcher mainMatcher = createMainPreviewMatcher(player, session, searchContext, capabilitySnapshot);
        if (mainMatcher == null) return null;
        searchContext.setRuleReads(new LoadedPlanningWorldView(world, session, searchContext));
        ChainPlanningRuntime runtime = createRuntime(player, session, searchContext, session.getRequest().getMode(), null,
                capabilitySnapshot);
        if (runtime == null) { searchContext.getRuleReads().close(); return null; }
        return new ChainPlanningRuntime(searchContext, runtime.getResolverContext(), runtime.getCandidateFilter(),
                runtime.getTraverser(), runtime.getMatcher(), mainMatcher);
    }

    /** 预览 origin 在启动主线程保持即时判定；worker 使用另行绑定的任务视图。 */
    private static ChainBlockMatcher createMainPreviewMatcher(EntityPlayer player, ChainSession session,
            ChainSearchContext searchContext, PlanningToolCapabilitySnapshot capabilitySnapshot) {
        ChainMode mode = session.getRequest().getMode();
        ChainModeDefinition definition = ChainModeRegistry.getDefinition(mode);
        if (definition == null) return null;
        ChainBlockMatcher matcher = definition.createMatcher(new ChainResolverContext(player, session, searchContext));
        ChainHarvestRules.HarvestEvaluator evaluator = selectPlanningEvaluator(mode, capabilitySnapshot);
        if (matcher == null || evaluator == null) return null;
        return decorateModeExtensionMatcher(searchContext, bindMatcherPlanning(matcher, evaluator, null),
                null, evaluator, RuleReadContext.live(searchContext.getWorld()));
    }

    private static ChainPlanningRuntime createRuntime(
        EntityPlayer player,
        ChainSession session,
        ChainSearchContext searchContext,
        ChainMode mode,
        PlanningDiagnostics diagnostics,
        PlanningToolCapabilitySnapshot capabilitySnapshot) {
        ChainModeDefinition definition = ChainModeRegistry.getDefinition(mode);
        if (definition == null || searchContext == null) {
            return null;
        }
        ChainResolverContext resolverContext = new ChainResolverContext(player, session, searchContext);
        ChainCandidateFilter candidateFilter = createCandidateFilter(searchContext, diagnostics);

        BudgetedChainTraverser traverser = definition.createTraverser(resolverContext);
        ChainBlockMatcher matcher = definition.createMatcher(resolverContext);
        if (matcher != null) matcher = matcher.withRuleReads(searchContext.getRuleReads());
        if (candidateFilter == null || traverser == null || matcher == null) {
            return null;
        }
        ChainHarvestRules.HarvestEvaluator planningEvaluator =
                selectPlanningEvaluator(mode, capabilitySnapshot);
        if (planningEvaluator == null) {
            return null;
        }
        planningEvaluator = ChainHarvestRules.planningEvaluator(
                usesFrozenToolCapabilities(mode) ? capabilitySnapshot : null, searchContext.getRuleReads());
        DiagnosticAssembly diagnosticAssembly = assembleDiagnosticRuntime(
                searchContext, candidateFilter, matcher, diagnostics, planningEvaluator);
        candidateFilter = diagnosticAssembly.getCandidateFilter();
        matcher = diagnosticAssembly.getMatcher();
        searchContext.setCandidateFilter(candidateFilter);

        return new ChainPlanningRuntime(searchContext, resolverContext, candidateFilter, traverser, matcher);
    }

    /** 只有顶层 CHAIN 使用 PlanStarted 冻结工具能力决定连通拓扑。 */
    static boolean usesFrozenToolCapabilities(ChainMode mode) {
        return mode == ChainMode.CHAIN;
    }

    /** 按顶层模式选择规划 evaluator；CHAIN 缺快照时返回 null 让 runtime fail-closed。 */
    static ChainHarvestRules.HarvestEvaluator selectPlanningEvaluator(ChainMode mode,
            PlanningToolCapabilitySnapshot capabilitySnapshot) {
        if (!usesFrozenToolCapabilities(mode)) {
            return ChainHarvestRules.DEFAULT_EVALUATOR;
        }
        return capabilitySnapshot == null ? null : ChainHarvestRules.planningEvaluator(capabilitySnapshot);
    }

    /** 优先复用动作快照；缺失授权的内部兼容入口只按手持能力规划。 */
    private static PlanningToolCapabilitySnapshot captureToolCapabilitiesForMode(EntityPlayer player,
            ChainSession session) {
        ChainMode mode = session == null || session.getRequest() == null
                ? null : session.getRequest().getMode();
        if (!usesFrozenToolCapabilities(mode)) {
            return null;
        }
        MiningToolSnapshot tools = session.getRequest().getMiningTools();
        return tools == null
                ? PlanningToolCapabilitySnapshot.capture(player, java.util.Collections.emptyList(),
                        club.heiqi.qz_miner.toolswap.MiningToolPolicy.heldOnly())
                : tools.getCapabilities();
    }

    /** 为所有正式采掘 matcher 返回绑定同一 round 诊断上下文的不可变副本。 */
    private static ChainBlockMatcher bindMatcherDiagnostics(ChainBlockMatcher matcher,
            PlanningDiagnostics diagnostics) {
        if (matcher instanceof HarvestableBlockMatcher) {
            return ((HarvestableBlockMatcher) matcher).withDiagnostics(diagnostics);
        } else if (matcher instanceof SameBlockHarvestableMatcher) {
            return ((SameBlockHarvestableMatcher) matcher).withDiagnostics(diagnostics);
        } else if (matcher instanceof OreBlockHarvestableMatcher) {
            return ((OreBlockHarvestableMatcher) matcher).withDiagnostics(diagnostics);
        } else if (matcher instanceof LogBlockHarvestableMatcher) {
            return ((LogBlockHarvestableMatcher) matcher).withDiagnostics(diagnostics);
        }
        return matcher;
    }

    /** 为 CHAIN 四类正式采掘 matcher 绑定同一冻结 round evaluator。 */
    private static ChainBlockMatcher bindMatcherPlanning(ChainBlockMatcher matcher,
            ChainHarvestRules.HarvestEvaluator evaluator, PlanningDiagnostics diagnostics) {
        if (evaluator == null || evaluator == ChainHarvestRules.DEFAULT_EVALUATOR) {
            return bindMatcherDiagnostics(matcher, diagnostics);
        }
        if (matcher instanceof HarvestableBlockMatcher) {
            return ((HarvestableBlockMatcher) matcher).withPlanningEvaluator(evaluator, diagnostics);
        } else if (matcher instanceof SameBlockHarvestableMatcher) {
            return ((SameBlockHarvestableMatcher) matcher).withPlanningEvaluator(evaluator, diagnostics);
        } else if (matcher instanceof OreBlockHarvestableMatcher) {
            return ((OreBlockHarvestableMatcher) matcher).withPlanningEvaluator(evaluator, diagnostics);
        } else if (matcher instanceof LogBlockHarvestableMatcher) {
            return ((LogBlockHarvestableMatcher) matcher).withPlanningEvaluator(evaluator, diagnostics);
        }
        return matcher;
    }

    /**
     * 按生产顺序原子装配最终 candidate/matcher；生产运行时与纯 JVM 测试共用此唯一接缝。
     *
     * @param searchContext 当前规划搜索上下文
     * @param candidateFilter 原始 candidate filter
     * @param matcher 原始 matcher
     * @param diagnostics 当前 planning round 诊断器
     * @return 绑定、模式扩展和最终诊断包装后的不可变装配结果
     */
    static DiagnosticAssembly assembleDiagnosticRuntime(ChainSearchContext searchContext,
            ChainCandidateFilter candidateFilter, ChainBlockMatcher matcher, PlanningDiagnostics diagnostics) {
        return assembleDiagnosticRuntime(searchContext, candidateFilter, matcher, diagnostics,
                ChainHarvestRules.DEFAULT_EVALUATOR);
    }

    /** 生产 runtime 使用的原子装配接缝；同一 evaluator 同时约束原 matcher 与对象组扩展。 */
    static DiagnosticAssembly assembleDiagnosticRuntime(ChainSearchContext searchContext,
            ChainCandidateFilter candidateFilter, ChainBlockMatcher matcher, PlanningDiagnostics diagnostics,
            ChainHarvestRules.HarvestEvaluator planningEvaluator) {
        ChainBlockMatcher boundMatcher = bindMatcherPlanning(matcher, planningEvaluator, diagnostics);
        ChainBlockMatcher decoratedMatcher = decorateModeExtensionMatcher(
                searchContext, boundMatcher, diagnostics, planningEvaluator);
        return new DiagnosticAssembly(decorateCandidateFilterWithDiagnostics(candidateFilter, diagnostics),
                decorateMatcherWithDiagnostics(decoratedMatcher, diagnostics));
    }

    /**
     * 为模式扩展装饰器复用同一诊断接缝；无诊断或非采掘模式保持原装饰路径。
     */
    private static ChainBlockMatcher decorateModeExtensionMatcher(final ChainSearchContext searchContext,
            ChainBlockMatcher matcher, final PlanningDiagnostics diagnostics,
            final ChainHarvestRules.HarvestEvaluator planningEvaluator) {
        return decorateModeExtensionMatcher(searchContext, matcher, diagnostics, planningEvaluator, searchContext.getRuleReads());
    }

    private static ChainBlockMatcher decorateModeExtensionMatcher(final ChainSearchContext searchContext,
            ChainBlockMatcher matcher, final PlanningDiagnostics diagnostics,
            final ChainHarvestRules.HarvestEvaluator planningEvaluator, final RuleReadContext reads) {
        final ChainSubMode subMode = searchContext.getSubMode();
        final FrozenModePredicate extension = searchContext.getFrozenModePredicate();
        if (extension == null || extension.snapshot().isEmpty() || !isHarvestSubMode(subMode)) {
            return ModeExtensionMatcherDecorator.decorateMatcher(subMode, matcher, extension, reads);
        }
        final ChainHarvestRules.HarvestEvaluator evaluator = planningEvaluator == null
                ? ChainHarvestRules.DEFAULT_EVALUATOR : planningEvaluator;
        return ModeExtensionMatcherDecorator.decorateMatcher(subMode, matcher,
                (currentPlayer, target) -> currentPlayer != null
                        && extension.matchesRead(reads, target),
                (currentPlayer, target) -> {
                    ChainHarvestRules.HarvestEvaluation evaluation = evaluator.evaluate(currentPlayer, target,
                            diagnostics != null && diagnostics.isTracking(target));
                    evaluation.record(diagnostics, target);
                    return evaluation.isAccepted();
                },
                (currentPlayer, target) -> false);
    }

    /** 最终 matcher 诊断包装只观察单次业务返回值，不重复调用原 matcher。 */
    private static ChainBlockMatcher decorateMatcherWithDiagnostics(final ChainBlockMatcher matcher,
            final PlanningDiagnostics diagnostics) {
        if (diagnostics == null || matcher == null) {
            return matcher;
        }
        return (currentPlayer, target) -> {
            boolean result = matcher.matches(currentPlayer, target);
            diagnostics.recordMatcherResult(target, result);
            return result;
        };
    }

    /** @return 是否为会执行共享采掘门的正式子模式。 */
    private static boolean isHarvestSubMode(ChainSubMode subMode) {
        return subMode == ChainSubMode.CHAIN_BASE
                || subMode == ChainSubMode.CHAIN_ORE
                || subMode == ChainSubMode.CHAIN_LOGGING
                || subMode == ChainSubMode.AREA_SAME_BLOCK
                || subMode == ChainSubMode.AREA_ORE;
    }

    private static ChainSearchContext createSearchContext(
        World world,
        BlockSeedSnapshot seedSnapshot,
        ChainSubMode subMode,
        int maxRadius,
        int maxTargets,
        ConcurrentLinkedQueue<ChainTarget> currentFrontier,
        club.heiqi.qz_miner.objectgroup.ModeExtensionSnapshot modeExtension) {
        ConcurrentLinkedQueue<ChainTarget> nextFrontier = new ConcurrentLinkedQueue<ChainTarget>();
        Set<ChainTarget> visited = ConcurrentHashMap.newKeySet();
        // 普通 same-block 规划仅传播纯值 token，GT 线缆保留 profile/preview 使用的专用引用。
        TileEntity specialModeTileEntity = subMode == ChainSubMode.SPECIAL_GT_CABLE_REPLACE
                ? seedSnapshot.getSampleTileEntity() : null;
        return new ChainSearchContext(
            world,
            seedSnapshot.getOrigin(),
            seedSnapshot.getSampleBlock(),
            seedSnapshot.getSampleMeta(),
            seedSnapshot.getSampleTileIdentity(),
            specialModeTileEntity,
            subMode,
            maxRadius,
            maxTargets,
            currentFrontier,
            nextFrontier,
            visited, modeExtension);
    }

    private static ChainCandidateFilter createCandidateFilter(final ChainSearchContext context,
            final PlanningDiagnostics diagnostics) {
        ChainCandidateFilter fallback = target -> {
            if (context == null || target == null) {
                return false;
            }

            RuleReadContext.BlockRead read = context.getRuleReads().read(target);
            Block block = read.block();
            if (diagnostics != null) {
                diagnostics.captureCandidateBlock(target, block, -1);
            }
            if (block == null || block == Blocks.air) {
                return false;
            }

            ChainSubMode subMode = context.getSubMode();
            if (subMode == ChainSubMode.INTERACT_CROP) {
                return read.isCrop();
            }

            if (subMode != null && subMode.requiresOreMatch()) {
                return read.isOre();
            }

            if (subMode != null && subMode.requiresLogMatch()) {
                int meta = read.metadata();
                if (diagnostics != null) {
                    diagnostics.captureCandidateBlock(target, block, meta);
                }
                return read.isLog();
            }

            if (subMode != null && subMode.requiresSameBlockMatch()) {
                return ChainBlockIdentity.matchesRead(
                    read,
                    context.getSampleBlock(),
                    context.getSampleMeta(),
                    context.getSampleTileIdentity(),
                    target,
                    diagnostics);
            }

            return true;
        };
        final ChainCandidateFilter base = ChainSubModeRegistry.createCandidateFilter(context, fallback);
        final ChainCandidateFilter decorated = ModeExtensionMatcherDecorator.decorateCandidateFilterRead(
            context.getSubMode(), base, context.getFrozenModePredicate(), context.getRuleReads());
        return decorated;
    }

    /** 最终 candidate filter 诊断包装只观察单次业务返回值，不重复调用原 predicate。 */
    private static ChainCandidateFilter decorateCandidateFilterWithDiagnostics(final ChainCandidateFilter filter,
            final PlanningDiagnostics diagnostics) {
        if (diagnostics == null || filter == null) {
            return filter;
        }
        return target -> {
            diagnostics.beginCandidate(target);
            boolean result = filter.canTraverse(target);
            diagnostics.recordCandidateResult(target, result);
            return result;
        };
    }

    /** 生产实际复用的不可变诊断装配结果。 */
    static final class DiagnosticAssembly {

        private final ChainCandidateFilter candidateFilter;
        private final ChainBlockMatcher matcher;

        private DiagnosticAssembly(ChainCandidateFilter candidateFilter, ChainBlockMatcher matcher) {
            this.candidateFilter = candidateFilter;
            this.matcher = matcher;
        }

        ChainCandidateFilter getCandidateFilter() {
            return candidateFilter;
        }

        ChainBlockMatcher getMatcher() {
            return matcher;
        }
    }

    /** 单行文本诊断输出边界，便于纯 JVM 验证预算与格式。 */
    public interface DiagnosticSink {
        void log(String message);
    }

    /**
     * 单个 planning round 的并发安全有界诊断器。
     *
     * <p>只保存坐标和字符串/primitive 快照；候选预算在最终 decorated filter 调用前领取，
     * 超预算候选只累计计数。所有业务 predicate 仍只调用一次。</p>
     */
    public static final class PlanningDiagnostics {

        private final UUID playerUUID;
        private final long serverRoundId;
        private final int generation;
        private final String mode;
        private final String subMode;
        private final int detailBudget;
        private final DiagnosticSink sink;
        private final AtomicInteger candidateCount = new AtomicInteger();
        private final AtomicInteger detailCount = new AtomicInteger();
        private final AtomicInteger suppressedCount = new AtomicInteger();
        private final ConcurrentHashMap<ChainTarget, CandidateObservation> observations =
                new ConcurrentHashMap<ChainTarget, CandidateObservation>();

        /** 创建生产诊断器，DEBUG 输出文件日志，候选明细受 round 预算限制。 */
        public static PlanningDiagnostics production(UUID playerUUID, long serverRoundId, int generation,
                String mode, String subMode) {
            return new PlanningDiagnostics(playerUUID, serverRoundId, generation, mode, subMode,
                    DEFAULT_DIAGNOSTIC_CANDIDATE_BUDGET, new DiagnosticSink() {
                        @Override
                        public void log(String message) {
                            MyMod.LOG.debug(message);
                        }
                    });
        }

        /** 包级构造供纯 JVM 测试注入 sink 与预算。 */
        PlanningDiagnostics(UUID playerUUID, long serverRoundId, int generation, String mode, String subMode,
                int detailBudget, DiagnosticSink sink) {
            if (playerUUID == null || detailBudget < 0 || sink == null) {
                throw new IllegalArgumentException("diagnostic identity, budget and sink must be valid");
            }
            this.playerUUID = playerUUID;
            this.serverRoundId = serverRoundId;
            this.generation = generation;
            this.mode = String.valueOf(mode);
            this.subMode = String.valueOf(subMode);
            this.detailBudget = detailBudget;
            this.sink = sink;
        }

        /** 在最终 decorated candidate filter 调用前领取一次候选预算。 */
        void beginCandidate(ChainTarget target) {
            candidateCount.incrementAndGet();
            if (target == null || !claimDetail()) {
                suppressedCount.incrementAndGet();
                return;
            }
            observations.put(target, new CandidateObservation(target));
        }

        /** 复用 candidate filter 已读取的 block/meta，不做第二次世界读取。 */
        void captureCandidateBlock(ChainTarget target, Block block, int meta) {
            CandidateObservation observation = observations.get(target);
            if (observation != null) {
                observation.blockRegistry = registryName(block);
                observation.blockMeta = meta;
            }
        }

        /**
         * 记录纯值 TileEntity 身份矩阵结果；只输出状态/策略/类型，不输出 identity key、NBT 或对象。
         */
        void recordTileIdentityResult(ChainTarget target, TileIdentityToken sampleIdentity,
                TileIdentityToken targetIdentity, boolean result) {
            CandidateObservation observation = observations.get(target);
            if (observation == null) {
                return;
            }
            observation.tileIdentityResult = tileIdentitySummary(sampleIdentity, targetIdentity, result);
            if (!result) {
                observation.reason = tileIdentityReason(sampleIdentity, targetIdentity);
            }
        }

        /** @return 当前候选是否已领取明细预算。 */
        boolean isTracking(ChainTarget target) {
            return target != null && observations.containsKey(target);
        }

        /** 记录最终 decorated candidate filter 结果。 */
        void recordCandidateResult(ChainTarget target, boolean result) {
            CandidateObservation observation = observations.get(target);
            if (observation == null) {
                return;
            }
            observation.candidateResult = result;
            if (!result) {
                if ("not-run".equals(observation.reason)) {
                    observation.reason = "candidate-filter";
                }
                emitAndRemove(target, observation);
            }
        }

        /** 记录 ChainHarvestRules 单次判定中已读取的纯值事实。 */
        void recordHarvestResult(ChainTarget target, Block block, int meta, String toolSummary,
                String durabilityResult, String canHarvestResult, String reason) {
            CandidateObservation observation = observations.get(target);
            if (observation == null) {
                return;
            }
            observation.blockRegistry = registryName(block);
            observation.blockMeta = meta;
            observation.toolSummary = safe(toolSummary);
            observation.durabilityResult = safe(durabilityResult);
            observation.canHarvestResult = safe(canHarvestResult);
            observation.harvestReason = safe(reason);
        }

        /** @return 当前候选由正式 matcher 记录的采掘原因，未记录时返回 {@code not-run} */
        String getPendingHarvestReason(ChainTarget target) {
            CandidateObservation observation = observations.get(target);
            return observation == null ? "not-run" : observation.harvestReason;
        }

        /** 记录最终 decorated matcher 结果并输出一条完整候选明细。 */
        void recordMatcherResult(ChainTarget target, boolean result) {
            CandidateObservation observation = observations.get(target);
            if (observation == null) {
                return;
            }
            observation.matcherResult = String.valueOf(result);
            observation.reason = result ? "accepted"
                    : (observation.harvestReason.equals("not-run") ? "matcher-rejected" : observation.harvestReason);
            emitAndRemove(target, observation);
        }

        /** 输出 PlanStarted 主线程纯值上下文。 */
        public void logPlanStarted(String seedRegistry, int seedMeta, ChainTarget origin, String threadName,
                int selectedSlot, String toolSummary) {
            log("stage=PlanStarted read=main-seed seed=" + safe(seedRegistry) + "@" + seedMeta
                    + " origin=" + coordinates(origin) + " thread=" + safe(threadName)
                    + " selected=" + selectedSlot + " tool=[" + safe(toolSummary) + "]");
        }

        /** 输出一次 worker 首次真实采掘判定线程。 */
        void logWorkerReadOnce(String threadName) {
            // 利用特殊 observation key 不安全；原子 CAS 以 detailCount 外独立字段实现。
            if (workerReadLogged.compareAndSet(false, true)) {
                log("stage=WorkerRead read=worker thread=" + safe(threadName));
            }
        }

        private final java.util.concurrent.atomic.AtomicBoolean workerReadLogged =
                new java.util.concurrent.atomic.AtomicBoolean();

        /** 输出 round 规划汇总。 */
        public void logPlanCompleted(int confirmedCount) {
            log("stage=PlanCompleted workerConfirmed=" + confirmedCount
                    + " candidates=" + candidateCount.get()
                    + " details=" + detailCount.get()
                    + " suppressed=" + suppressedCount.get()
                    + " pendingDetails=" + observations.size());
        }

        /** 沿用业务 reason 输出本轮取消汇总。 */
        public void logPlanCancelled(String reason) {
            log("stage=PlanCancelled reason=" + safe(reason)
                    + " candidates=" + candidateCount.get()
                    + " details=" + detailCount.get()
                    + " suppressed=" + suppressedCount.get());
        }

        public int getCandidateCount() {
            return candidateCount.get();
        }

        public int getDetailCount() {
            return detailCount.get();
        }

        public int getSuppressedCount() {
            return suppressedCount.get();
        }

        private boolean claimDetail() {
            while (true) {
                int current = detailCount.get();
                if (current >= detailBudget) {
                    return false;
                }
                if (detailCount.compareAndSet(current, current + 1)) {
                    return true;
                }
            }
        }

        private void emitAndRemove(ChainTarget target, CandidateObservation observation) {
            if (!observations.remove(target, observation)) {
                return;
            }
            log("stage=Candidate pos=(" + observation.x + "," + observation.y + "," + observation.z + ")"
                    + " block=" + observation.blockRegistry + "@" + observation.blockMeta
                    + " canTraverse=" + observation.candidateResult
                    + " matcher=" + observation.matcherResult
                    + " tileIdentity=" + observation.tileIdentityResult
                    + " durability=" + observation.durabilityResult
                    + " canHarvestBlock=" + observation.canHarvestResult
                    + " harvestReason=" + observation.harvestReason
                    + " resultReason=" + observation.reason
                    + " tool=[" + observation.toolSummary + "]");
        }

        private void log(String payload) {
            try {
                sink.log("[ChainPlanDiag] player=" + playerUUID
                        + " round=" + serverRoundId
                        + " generation=" + generation
                        + " mode=" + mode
                        + " subMode=" + subMode
                        + " " + payload);
            } catch (RuntimeException ignored) {
                // 诊断 sink 与业务 predicate 隔离。
            } catch (LinkageError ignored) {
                // 日志链接失败留在诊断边界内，规划沿原结果继续。
            }
        }

        private static String registryName(Block block) {
            if (block == null) {
                return "null";
            }
            Object name = Block.blockRegistry.getNameForObject(block);
            return name == null ? "minecraft:unknown" : String.valueOf(name);
        }

        private static String coordinates(ChainTarget target) {
            return target == null ? "unavailable"
                    : "(" + target.getX() + "," + target.getY() + "," + target.getZ() + ")";
        }

        private static String safe(String value) {
            return value == null ? "unavailable" : value.replace('\n', '_').replace('\r', '_');
        }

        private static String tileIdentitySummary(TileIdentityToken sampleIdentity,
                TileIdentityToken targetIdentity, boolean result) {
            return "seed=" + tileIdentityDescriptor(sampleIdentity)
                    + ",target=" + tileIdentityDescriptor(targetIdentity)
                    + ",match=" + result;
        }

        private static String tileIdentityDescriptor(TileIdentityToken identity) {
            if (identity == null) {
                return "UNRESOLVED";
            }
            if (identity.getState() != TileIdentityToken.State.PRESENT) {
                return identity.getState().name();
            }
            return "PRESENT:" + safe(identity.getStrategyId()) + ":" + safe(identity.getTypeName());
        }

        private static String tileIdentityReason(TileIdentityToken sampleIdentity,
                TileIdentityToken targetIdentity) {
            if (sampleIdentity == null || targetIdentity == null
                    || !sampleIdentity.isResolved() || !targetIdentity.isResolved()) {
                return "tile-identity-unresolved";
            }
            if (sampleIdentity.getState() != targetIdentity.getState()) {
                return "tile-identity-presence-mismatch";
            }
            if (!sampleIdentity.getStrategyId().equals(targetIdentity.getStrategyId())) {
                return "tile-identity-strategy-mismatch";
            }
            if (!sampleIdentity.getTypeName().equals(targetIdentity.getTypeName())) {
                return "tile-identity-type-mismatch";
            }
            return "tile-identity-key-mismatch";
        }
    }

    /** 仅含 primitive/string 的单条候选诊断快照。 */
    private static final class CandidateObservation {

        private final int x;
        private final int y;
        private final int z;
        private String blockRegistry = "unavailable-without-reread";
        private int blockMeta = -1;
        private boolean candidateResult;
        private String matcherResult = "not-run";
        private String tileIdentityResult = "not-run";
        private String durabilityResult = "not-run";
        private String canHarvestResult = "not-run";
        private String harvestReason = "not-run";
        private String reason = "not-run";
        private String toolSummary = "not-read";

        private CandidateObservation(ChainTarget target) {
            this.x = target.getX();
            this.y = target.getY();
            this.z = target.getZ();
        }
    }
}
