package dev.friendai.features.mining.minecraft.mining;

import dev.friendai.FriendaiMod;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.mining.ExplorationPlanner;
import dev.friendai.features.mining.MiningBounds;
import dev.friendai.features.mining.MiningGoal;
import dev.friendai.features.mining.MiningPathPolicy;
import dev.friendai.features.mining.ReturnAssessment;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.mining.DropRisk;
import dev.friendai.foundation.mining.FluidSeal;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.spatial.Cell;
import dev.friendai.foundation.spatial.CellView;
import dev.friendai.foundation.spatial.CostModel;
import dev.friendai.foundation.spatial.Move;
import dev.friendai.foundation.spatial.MoveGenerator;
import dev.friendai.foundation.spatial.Node;
import dev.friendai.foundation.spatial.Path;
import dev.friendai.foundation.spatial.PathGoal;
import dev.friendai.foundation.spatial.PathPolicy;
import dev.friendai.foundation.spatial.PathSearch;
import dev.friendai.foundation.spatial.PathStep;
import dev.friendai.foundation.spatial.PathingConfig;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.foundation.spatial.SearchOptions;
import dev.friendai.foundation.spatial.SearchResult;
import dev.friendai.foundation.spatial.Standable;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.task.TaskContext;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.world.block.BreakAction;
import dev.friendai.world.block.FluidSealer;
import dev.friendai.world.block.MiningRefusal;
import dev.friendai.world.block.MiningToolView;
import dev.friendai.world.movement.Approach;
import dev.friendai.world.movement.MaterialPicker;
import dev.friendai.world.movement.PathExecutor;
import dev.friendai.world.placement.PlacementLedger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;

/** Shared bounded search and guarded execution for resource extraction and underground exploration. */
public final class MiningSession {

    public enum State {
        WORKING,
        EXTRACTED,
        EXHAUSTED,
        FAILED
    }

    /**
     * The task's own cell rules for a fallback descent. The session never guesses them: a task that may take a
     * container, work in a liquid or break without the right tool passes those flags along, and {@link #SAFE} refuses
     * all three.
     */
    public record DescentRules(boolean containers, boolean allowLiquids, boolean requireTool) {
        public static final DescentRules SAFE = new DescentRules(false, false, true);
    }

    private enum Mode {
        TARGETS,
        EXPLORE
    }

    private record RefusedEdge(Node from, Node to, Move move) {}

    /** How many planned steps one search may commit to; a search per block would leave the companion standing still. */
    private static final int MAX_CHAIN = 8;

    /** Ticks a fall is waited out before planning from mid-air, so a body that never lands still reports a failure. */
    private static final int MAX_AIRBORNE_TICKS = 40;

    /** How many walk failures may accumulate without breaking a block before the session fails typed. */
    private static final int MAX_WALK_FAILURES = 6;

    /** How much of the typed refusal is carried into a task summary the model reads. */
    private static final int MAX_FAILURE_DETAIL = 220;

    private final CompanionEntity companion;
    private final MiningBounds bounds;
    private final int maxBlocks;
    private final int maxTicks;
    private final Node initialNode;
    private final Set<Pos> supports = new HashSet<>();
    private final Set<Pos> excludedTargets = new HashSet<>();
    private final Set<Node> excludedStances = new HashSet<>();
    private final Set<RefusedEdge> refusedTargetEdges = new HashSet<>();
    private final Set<Node> refusedExplorationSteps = new HashSet<>();
    /** Verified path from the last safe anchor to the companion's current exploration stance. */
    private final List<Node> verifiedReturnRoute = new ArrayList<>();

    private int requiredReturnSupports;
    private String explorationDimension;
    private Node explorationRetryFrom;
    private List<BlockPos> targets = List.of();
    private Predicate<BlockState> matches = state -> false;
    /** The target batch is a carved passage, so a forward-down cell is an intended step (see {@link #setTargets}). */
    private boolean stepDownTargets;

    private Mode mode;
    private int targetY;
    private int heading;
    private int ticks;
    /** Ticks spent before a route exists, walking one, and waiting for a landing, for the benchmark and a trace. */
    private long searchTicks;

    private long walkTicks;
    private long settleTicks;
    private int brokenBlocks;
    private int completedExplorationSteps;
    private int noProgressPlans;
    /** The target the walking route was planned for, so a failed walk can exclude it rather than retry it. */
    private Pos walkingTarget;
    /** The concrete target the last failed walk aimed at, kept for diagnostics after extraction state clears. */
    private BlockPos attemptedTarget;
    /** How many times one target was refused for unsafe support from different stances. */
    private final Map<Pos, Integer> unsafeSupportRefusals = new HashMap<>();
    /** Consecutive route-walk failures since the last broken block, bounding retries across candidates. */
    private int walkFailures;

    private PathExecutor.Failure lastWalkFailure;
    private Node walkFailureStance;

    private int airborneTicks;
    private int unsupportedAnchorTicks;
    private boolean mustRelocateFromSupport;
    private boolean closeApproach;
    private PathSearch search;
    private MiningGoal goal;
    private ExplorationPlanner exploration;
    private PathExecutor executor;
    private BreakAction extraction;
    /** The catch platform under the target while it is built, and the ledger that records its blocks. */
    private CatchPlatform platform;

    /** Plugs water or lava beside the current target before its first break. */
    private FluidSealer sealer;

    private BlockPos sealerTarget;
    private List<Pos> sealerCells = List.of();
    /** Target mining seals sealable fluid neighbours by default; excavation keeps its strict fluid refusal. */
    private boolean sealFluid = true;
    /** Generic resource gathering refuses blocks belonging to a player's or companion's build. */
    private boolean protectBuilds;

    private boolean catchChecked;
    private final PlacementLedger placements;
    private BlockPos target;
    private State lastState = State.WORKING;
    private UserMessage failure;
    /** The first concrete refusal this session hit, kept when later attempts have nothing left to try. */
    private UserMessage primaryFailure;
    /** The diagnostic token of that first concrete refusal, kept beside it for a typed failure detail. */
    private String primaryDiagnostic = "";
    /** A refusal caused by the wrong tool; it must not be replaced by the generic "unreachable" that follows. */
    private UserMessage toolFailure;

    private String phase = "";
    /** Which plan attempt last gave up, for the debug line; empty while the session is getting on with the job. */
    private String diagnostic = "";
    /** The typed cause of the last refused return route, recorded beside the diagnostic so the log names it. */
    private String returnRefusal = "";
    /** The first refused inverse leg, as {@code x,y,z->x,y,z}, when the refusal is about one leg. */
    private String returnLeg = "";
    /** The current break is the fallback descent of the support cell, which the normal target guard refuses. */
    private boolean descent;

    public MiningSession(CompanionEntity companion, MiningBounds bounds, int maxBlocks, int maxTicks) {
        this(companion, bounds, maxBlocks, maxTicks, new PlacementLedger());
    }

    /**
     * @param placements the caller's ledger, so a catch platform built under a target is taken down by the same task
     */
    public MiningSession(
            CompanionEntity companion, MiningBounds bounds, int maxBlocks, int maxTicks, PlacementLedger placements) {
        if (maxBlocks < 0 || maxTicks < 1) {
            throw new IllegalArgumentException("Mining limits must be non-negative blocks and positive ticks");
        }
        this.companion = companion;
        this.bounds = bounds;
        this.maxBlocks = maxBlocks;
        this.maxTicks = maxTicks;
        this.placements = placements;
        BlockPos initial = companion.blockPosition();
        this.initialNode = new Node(initial.getX(), initial.getY(), initial.getZ());
    }

    /** Selects a batch of explicitly requested resources while keeping this session's route and limits. */
    public void setTargets(List<BlockPos> targets, Predicate<BlockState> matches) {
        setTargets(targets, matches, false);
    }

    /**
     * Turns fluid sealing before a target break on or off. On by default for resource mining: a target beside water
     * or lava gets the fluid cell plugged with a carried block first, or is refused with the typed cause. Excavation
     * turns it off because its own liquid rules refuse fluid-adjacent cells instead of filling them.
     */
    public void setFluidSealing(boolean enabled) {
        this.sealFluid = enabled;
    }

    /** Generic resource gathering refuses blocks belonging to a player's or companion's build. */
    public void setBuildProtection(boolean enabled) {
        this.protectBuilds = enabled;
    }

    /**
     * Selects a batch and says whether a target one block forward and one block down is an intended step. An
     * excavation region planned its own passage, so its cells may be carved from the step above; a resource request
     * keeps the stricter floor rule and takes a side stance instead.
     */
    public void setTargets(List<BlockPos> targets, Predicate<BlockState> matches, boolean stepDownTargets) {
        if (executor != null || extraction != null) {
            throw new IllegalStateException("Cannot replace mining targets while an action is active");
        }
        this.mode = Mode.TARGETS;
        this.targets = new ArrayList<>(targets);
        this.matches = matches;
        this.stepDownTargets = stepDownTargets;
        this.target = null;
        this.attemptedTarget = null;
        this.failure = null;
        this.primaryFailure = null;
        this.primaryDiagnostic = "";
        this.toolFailure = null;
        this.diagnostic = "";
        this.airborneTicks = 0;
        this.lastState = State.WORKING;
        this.descent = false;
        this.search = null;
        this.goal = null;
        this.exploration = null;
        this.excludedTargets.clear();
        this.excludedStances.clear();
        this.refusedTargetEdges.clear();
        this.walkFailures = 0;
        this.refusedExplorationSteps.clear();
        this.explorationRetryFrom = null;
        this.sealer = null;
        this.sealerTarget = null;
        this.sealerCells = List.of();
        this.mustRelocateFromSupport =
                this.targets.stream().anyMatch(pos -> pos.equals(blockPos(initialNode.support())));
        this.closeApproach = false;
        this.remainingSteps = List.of();
        rememberCurrentSupport();
    }

    /** Selects one underground exploration round; heading uses north, east, south, west as 0..3. */
    public void explore(int targetY, int heading) {
        if (executor != null || extraction != null) {
            throw new IllegalStateException("Cannot replace exploration while an action is active");
        }
        this.mode = Mode.EXPLORE;
        this.targetY = targetY;
        this.heading = heading;
        this.targets = List.of();
        this.stepDownTargets = false;
        this.target = null;
        this.attemptedTarget = null;
        this.failure = null;
        this.primaryFailure = null;
        this.primaryDiagnostic = "";
        this.toolFailure = null;
        this.diagnostic = "";
        this.lastState = State.WORKING;
        this.descent = false;
        this.search = null;
        this.goal = null;
        this.exploration = null;
        this.remainingSteps = List.of();
        this.refusedExplorationSteps.clear();
        this.explorationRetryFrom = null;
        this.walkFailures = 0;
        this.verifiedReturnRoute.clear();
        this.requiredReturnSupports = 0;
        this.explorationDimension = null;
        rememberCurrentSupport();
    }

    public State tick(TaskContext context) {
        if (lastState == State.FAILED || lastState == State.EXHAUSTED) {
            return lastState;
        }
        if (++ticks > maxTicks) {
            return exhaust(context, "ticks");
        }
        if (executor != null) {
            walkTicks++;
            return tickExecutor(context);
        }
        if (extraction != null) {
            return tickExtraction(context);
        }
        if (waitForGround()) {
            settleTicks++;
            return State.WORKING;
        }
        if (mode == Mode.EXPLORE) {
            searchTicks++;
            return tickExplore(context);
        }
        return tickTargets(context);
    }

    /** Ticks spent planning the route, walking it, and waiting for a landing; for a failing trace and a benchmark. */
    public long searchTicks() {
        return searchTicks;
    }

    public long walkTicks() {
        return walkTicks;
    }

    public long settleTicks() {
        return settleTicks;
    }

    public BlockPos target() {
        return target;
    }

    /** Immutable copy of the current task-owned candidate set for diagnostics. */
    public List<BlockPos> targets() {
        return targets.stream().map(BlockPos::immutable).toList();
    }

    /** Whether {@code pos} is one of this batch's outstanding targets, so breaking it is region progress. */
    public boolean isCurrentTarget(BlockPos pos) {
        return targets.contains(pos);
    }

    public UserMessage failure() {
        return failure;
    }

    /** The catch cells being placed under the current target, for the debug overlay; empty otherwise. */
    public List<net.minecraft.core.BlockPos> catchCells() {
        return platform == null ? List.of() : platform.cells();
    }

    public String phase() {
        return phase;
    }

    /**
     * One line on why the last plans gave up, for the debug status and a failing test's trace: which refusal fired,
     * how many plans it took to reach the limit, how many candidates are left, and what the companion is standing in.
     * A session that gives up within a few ticks never sets a phase, so this is the only account of what happened.
     */
    public String debugReason() {
        if (diagnostic.isEmpty() && primaryFailure == null) {
            return "";
        }
        BlockPos at = companion.blockPosition();
        String reason = diagnostic.isEmpty() ? shortKey(primaryFailure.key()) : diagnostic;
        return "why=" + reason
                + " x" + noProgressPlans
                + " cand=" + targets.size()
                + " ex=" + excludedTargets.size() + "/" + excludedStances.size()
                + " feet=" + cell(at)
                + " head=" + cell(at.above())
                + " below=" + cell(at.below())
                + walkFailureDetail();
    }

    private static String shortKey(String key) {
        int dot = key.lastIndexOf('.');
        return dot < 0 ? key : key.substring(dot + 1);
    }

    /**
     * The typed cause of the last refusal as one bounded sentence the model can act on: what failed, at which block,
     * what the refused return edge was and how much work is left. Empty when the session recorded no refusal.
     */
    public String failureDetail() {
        if (diagnostic.isEmpty() && returnRefusal.isEmpty() && primaryFailure == null) {
            return "";
        }
        boolean fluidFailure = primaryFailure != null
                && ("friendai.mining.lava_ahead".equals(primaryFailure.key())
                        || "friendai.mining.water_ahead".equals(primaryFailure.key()));
        String why;
        if (fluidFailure && !primaryDiagnostic.isEmpty()) {
            why = primaryDiagnostic;
        } else {
            why = diagnostic.isEmpty()
                    ? "refused-" + shortKey(primaryFailure == null ? "" : primaryFailure.key())
                    : diagnostic;
        }
        String detail = detailText(why, target == null ? "" : coords(target), targets.size(), excludedTargets.size())
                + walkFailureDetail();
        return detail.length() > MAX_FAILURE_DETAIL ? detail.substring(0, MAX_FAILURE_DETAIL) : detail;
    }

    /** The bounded sentence itself, kept separate so its wording and its bound are testable without a world. */
    static String detailText(String diagnostic, String at, int candidates, int refused) {
        StringBuilder text = new StringBuilder(describeDiagnostic(diagnostic));
        if (at != null && !at.isBlank()) {
            text.append(" at ").append(at);
        }
        if (candidates > 0) {
            text.append("; ").append(candidates).append(" candidate(s) left");
        }
        if (refused > 0) {
            text.append("; ").append(refused).append(" refused");
        }
        return text.length() > MAX_FAILURE_DETAIL ? text.substring(0, MAX_FAILURE_DETAIL) : text.toString();
    }

    /** One readable phrase per recorded diagnostic token; an unknown token is shown as it was recorded. */
    static String describeDiagnostic(String token) {
        if (token.startsWith("return-route") || token.startsWith("return-needs-supports")) {
            return returnPhrase(token);
        }
        if (token.startsWith("refused-")) {
            return "the plan was refused (" + token.substring("refused-".length()) + ")";
        }
        if (token.startsWith("target-refused-")) {
            return "the block cannot be taken here (" + token.substring("target-refused-".length()) + ")";
        }
        return switch (token) {
            case "no-path", "no-path-close" -> "no route to a stance that can break it";
            case "cut-passage" -> "the planned passage is no longer walkable";
            case "blind-stance" -> "the stance cannot see the block";
            case "no-route" -> "no route to the block";
            case "walk-failed" -> "the walk to the block failed";
            case "target-gone" -> "the block is gone";
            case "inventory-full" -> "the inventory is full";
            case "catch-refused", "platform-refused" -> "there is no safe place for the drops";
            case "break-blocked" -> "the break was refused";
            case "break-failed" -> "the break failed";
            default -> {
                if (token.startsWith("lava-ahead") || token.startsWith("water-ahead")) {
                    String fluid = token.startsWith("lava") ? "lava" : "water";
                    int open = token.indexOf('(');
                    String reason = open >= 0 && token.endsWith(")")
                            ? " (" + token.substring(open + 1, token.length() - 1) + ")"
                            : "";
                    yield fluid + " is beside or above the block and cannot be sealed" + reason;
                }
                yield token;
            }
        };
    }

    static String returnPhrase(String token) {
        if (token.startsWith("return-needs-supports")) {
            return "the way back needs more support blocks than are free";
        }
        if (token.startsWith("return-route-unloaded") || token.equals("return-route-anchor-unloaded")) {
            return "the way back crosses an unloaded chunk";
        }
        if (token.startsWith("return-route-obstructed")) {
            return "the way back is obstructed";
        }
        if (token.startsWith("return-route-chain")) {
            return "the way back no longer connects to where the companion stands";
        }
        if (token.startsWith("return-route-anchor")) {
            return "the way back does not end at the safe anchor";
        }
        if (token.equals("return-route-dimension")) {
            return "the way back is in another dimension";
        }
        return "the way back cannot be verified";
    }

    private String cell(BlockPos pos) {
        return companion.level().getBlockState(pos).isAir() ? "air" : "solid";
    }

    /**
     * Every block this leg has removed, including the ones the running executor has already broken.
     *
     * <p>The executor's count only folds into the settled total when the walk ends, so a leg that is stopped mid-walk
     * — the search finds the target through the opening the last break made — used to report nothing dug and the
     * bounded session recorded no excavation at all.
     */
    public int brokenBlocks() {
        return brokenBlocks + (executor == null ? 0 : executor.brokenBlocks());
    }

    /** Whether a route, a break, a plug or a catch platform is already running; a stalled planning phase is not work. */
    public boolean busy() {
        return executor != null || extraction != null || platform != null || sealer != null;
    }

    /**
     * Whether the task's cell rules allow a fallback descent through this support. Pure, so the rule is unit-tested
     * without a world: a container, a liquid or a block that needs the wrong tool is refused unless the task opted in.
     */
    public static boolean descentAllowed(
            DescentRules rules, boolean container, boolean fluid, boolean needsTool, boolean hasTool) {
        return (rules.containers() || !container)
                && (rules.allowLiquids() || !fluid)
                && (!rules.requireTool() || !needsTool || hasTool);
    }

    /**
     * Starts one deterministic descent when a stance search has stalled: the block under the companion's feet is
     * broken through the same {@link MiningRefusal}, {@link DropGuard} and {@link BreakAction} checks as every other
     * break, so the body drops onto a fresh stance. Returns false, having changed nothing, while a route or break runs,
     * when the cell below is already open or outside the session's bounds, when the task's own cell rules refuse it, or
     * when any check refuses the break.
     *
     * <p>The normal target guard refuses a support cell by design; {@link MiningRefusal#check} with {@code
     * allowSupport} is the existing rule that decides when breaking it is safe (a solid, non-lava landing below).
     */
    public boolean forceDescent(TaskContext context, DescentRules rules) {
        if (busy()) {
            return false;
        }
        BlockPos support = companion.blockPosition().below();
        Pos at = plain(support);
        BlockState state = context.level().getBlockState(support);
        if (state.isAir() || !bounds.contains(at)) {
            return false;
        }
        boolean needsTool = state.requiresCorrectToolForDrops();
        boolean hasTool =
                !needsTool || MiningToolView.currentToolFor(companion, state).isPresent();
        boolean container = context.level().getBlockEntity(support) instanceof Container;
        if (!descentAllowed(rules, container, !state.getFluidState().isEmpty(), needsTool, hasTool)) {
            return false;
        }
        if (MiningRefusal.check(context, support, true, protectBuilds) != null || !DropRoom.hasRoom(context, support)) {
            return false;
        }
        DropGuard.Plan plan = DropGuard.plan(context, support, placements);
        if (plan.refusal() != null) {
            return false;
        }
        search = null;
        exploration = null;
        activeSteps = List.of();
        remainingSteps = List.of();
        target = support;
        descent = true;
        catchChecked = true;
        platform = plan.platform();
        diagnostic = "";
        extraction = new BreakAction(support, true, protectBuilds);
        setPhase("extract");
        return true;
    }

    /** Previously used supports stay intact so the companion can return along its route. */
    public boolean protects(BlockPos pos) {
        return supports.contains(plain(pos));
    }

    public int protectedSupportCount() {
        return supports.size();
    }

    public int completedExplorationSteps() {
        return completedExplorationSteps;
    }

    /** The verified route from its safe anchor to the current stance, retained after the session stops. */
    public List<Pos> returnRoute() {
        return verifiedReturnRoute.stream().map(Node::pos).toList();
    }

    /** Support blocks kept aside for the return route, after the active order's work reserve. */
    public Map<String, Integer> travelMaterialNeeds(TaskContext context) {
        if (requiredReturnSupports <= 0) return Map.of();
        var reserve = context.materialReserve().forReturnLeg();
        int dirt = reserve.free("minecraft:dirt", companion.inventory().countItem(Items.DIRT));
        int cobblestone =
                reserve.free("minecraft:cobblestone", companion.inventory().countItem(Items.COBBLESTONE));
        int dirtNeed = Math.min(requiredReturnSupports, dirt);
        int cobblestoneNeed = Math.min(requiredReturnSupports - dirtNeed, cobblestone);
        if (dirtNeed + cobblestoneNeed < requiredReturnSupports) return Map.of();
        if (dirtNeed == 0) return Map.of("minecraft:cobblestone", cobblestoneNeed);
        if (cobblestoneNeed == 0) return Map.of("minecraft:dirt", dirtNeed);
        return Map.of("minecraft:dirt", dirtNeed, "minecraft:cobblestone", cobblestoneNeed);
    }

    /**
     * Every cell the planned passage still has to break, the running chain first, for the debug overlay: the owner
     * sees the corridor of the whole plan instead of only the step under execution.
     */
    public List<Pos> plannedBreaks() {
        List<Pos> cells = new ArrayList<>();
        for (PathStep step : activeSteps) {
            cells.addAll(step.breaks());
        }
        for (PathStep step : remainingSteps) {
            cells.addAll(step.breaks());
        }
        return cells;
    }

    public void stop(TaskContext context) {
        if (executor != null) {
            executor.stop(context);
            executor = null;
        }
        if (extraction != null) {
            extraction.stop(context);
            extraction = null;
        }
        if (platform != null) {
            platform.stop();
            platform = null;
        }
        sealer = null;
        sealerTarget = null;
        sealerCells = List.of();
        search = null;
        exploration = null;
        activeSteps = List.of();
        remainingSteps = List.of();
        descent = false;
    }

    private State tickTargets(TaskContext context) {
        State resumed = continueRemaining(context);
        if (resumed != null) {
            return resumed;
        }
        if (search == null) {
            // A target that became air is already mined: do not spend a search on it again. This is what lets one
            // session own a whole vein or region while the caller keeps ticking it after EXTRACTED.
            targets.removeIf(pos -> context.level().hasChunkAt(pos)
                    && context.level().getBlockState(pos).isAir());
            if (targets.isEmpty()) {
                lastState = State.EXHAUSTED;
                stop(context);
                return lastState;
            }
            createTargetSearch(context);
        }
        long searchBegin = System.nanoTime();
        SearchResult result = search.step(searchBudget(context), System::nanoTime);
        context.reportSearchWork(System.nanoTime() - searchBegin);
        if (result.status() == SearchResult.Status.RUNNING) {
            setPhase("approach");
            return State.WORKING;
        }
        Path path = result.path();
        if (result.status() == SearchResult.Status.NO_PATH || path == null) {
            if (!closeApproach) {
                closeApproach = true;
                search = null;
                diagnostic = "no-path-close";
                return State.WORKING;
            }
            diagnostic = "no-path";
            return retryPlan(context, "friendai.mining.unreachable");
        }
        Path passage = path.passagePrefix().orElse(null);
        if (passage == null) {
            // A partial route that places a block is a stair cut short; the route that would reach is planned from
            // the material the companion carries, so search again rather than spend the block on half a rise.
            diagnostic = "cut-passage";
            return retryPlan(context, "friendai.mining.unreachable");
        }
        Node current = node();
        if (passage.steps().isEmpty()) {
            var visibleTarget = goal.targetAt(current, ExcavationGuard.planningView(context, context.pathingConfig()));
            if (visibleTarget.isEmpty()) {
                excludedStances.add(current);
                diagnostic = "blind-stance";
                return retryPlan(context, "friendai.mining.unreachable");
            }
            target = blockPos(visibleTarget.get());
            setPhase("extract");
            search = null;
            catchChecked = false;
            if (!guard(context).allowTarget(context, target, stepDownTargets, sealFluid)) {
                UserMessage reason = guard(context).targetFailure(context, target, sealFluid);
                if (reason.key().equals("friendai.mining.no_tool")
                        || reason.key().equals("friendai.mining.unsafe_passage")
                        || !companion.hands().canInteract(target)) {
                    excludedTargets.add(plain(target));
                } else if (reason.key().equals("friendai.mining.unsafe_support")
                        && unsafeSupportRefusals.merge(plain(target), 1, Integer::sum) >= 2) {
                    // A second stance refuses the same block for the same reason: stop offering the target
                    // instead of cycling stances until the task times out.
                    excludedTargets.add(plain(target));
                    unsafeSupportRefusals.remove(plain(target));
                } else {
                    excludedStances.add(current);
                }
                diagnostic = "refused-" + shortKey(reason.key());
                return retryPlan(context, reason);
            }
            extraction = new BreakAction(target, false, protectBuilds);
            return State.WORKING;
        }
        walkingTarget = passage.end() == null
                ? null
                : goal.plannedTarget(passage.end(), ExcavationGuard.planningView(context, context.pathingConfig()))
                        .orElse(null);
        return executeSteps(context, passage.steps());
    }

    /**
     * Walks the rest of the passage already planned instead of searching for it again. Only when its first step still
     * starts where the companion stands; the executor checks every step against the live world and a stale step
     * fails the run, which drops the rest.
     */
    private State continueRemaining(TaskContext context) {
        if (remainingSteps.isEmpty()) {
            return null;
        }
        if (!remainingSteps.get(0).from().equals(node())) {
            remainingSteps = List.of();
            return null;
        }
        return executeSteps(context, remainingSteps);
    }

    private State tickExplore(TaskContext context) {
        String currentDimension = context.level().dimension().identifier().toString();
        if (explorationDimension == null) explorationDimension = currentDimension;
        Node current = node();
        if (verifiedReturnRoute.isEmpty()) {
            CellView view = ExcavationGuard.planningView(context, context.pathingConfig(), protectBuilds);
            if (!Standable.at(view, current) && !(companion.body().crawling() && Standable.crawlable(view, current))) {
                if (++unsupportedAnchorTicks > MAX_AIRBORNE_TICKS) {
                    diagnostic = "return-anchor-unsupported";
                    returnLeg = nodeText(current);
                    return fail(context, UserMessage.of("friendai.mining.unreachable"));
                }
                setPhase("settle");
                return State.WORKING;
            }
            unsupportedAnchorTicks = 0;
            verifiedReturnRoute.add(current);
        } else if (!verifiedReturnRoute.getLast().equals(current) && !rejoinReturnRoute(context, current)) {
            diagnostic = "return-route-stale-chain";
            returnRefusal = ReturnAssessment.Refusal.STALE.name();
            returnLeg = nodeText(current) + "->" + nodeText(verifiedReturnRoute.getLast());
            return retryPlan(context, "friendai.mining.unreachable");
        }
        if (exploration != null && !current.equals(explorationRetryFrom)) {
            exploration = null;
        }
        MiningRefusal.PlaceProtected protectedExplore = exploreBoundsPlaceRefusal(context);
        if (protectedExplore != null) {
            diagnostic = "refused-place_protected";
            return retryPlan(context, ownerMessage(protectedExplore), true, true);
        }
        if (exploration == null) {
            if (!current.equals(explorationRetryFrom)) {
                refusedExplorationSteps.clear();
                explorationRetryFrom = current;
            }
            var view = ExcavationGuard.planningView(context, context.pathingConfig(), protectBuilds);
            exploration = new ExplorationPlanner(
                    view,
                    current,
                    targetY,
                    heading,
                    bounds,
                    supports,
                    refusedExplorationSteps,
                    verifiedReturnRoute,
                    CostModel.DEFAULTS,
                    context.pathingConfig().maxNodes());
        }
        long exploreBegin = System.nanoTime();
        ExplorationPlanner.Status result = exploration.step(searchBudget(context), System::nanoTime);
        context.reportSearchWork(System.nanoTime() - exploreBegin);
        if (result == ExplorationPlanner.Status.RUNNING) {
            setPhase(node().y() <= targetY ? "tunnel" : "descend");
            return State.WORKING;
        }
        if (result == ExplorationPlanner.Status.NO_ROUTE) {
            exploration = null;
            MiningRefusal.PlaceProtected placeRefusal = placeRefusalAt(context);
            if (placeRefusal != null) {
                diagnostic = "refused-place_protected";
                return retryPlan(context, ownerMessage(placeRefusal), true, true);
            }
            diagnostic = "no-route";
            return retryPlan(context, "friendai.mining.unreachable");
        }
        PathStep next = exploration.nextStep().orElseThrow();
        // The look-ahead already validated a short run of consecutive edges. Walking the whole run as one route
        // avoids pausing to plan again at every landing, which was what made a descent onto lower blocks slow.
        List<PathStep> chain = exploration.plannedPath();
        if (chain.isEmpty() || !chain.getFirst().equals(next) || chain.size() > MAX_CHAIN) {
            chain = List.of(next);
        }
        if (chain.stream().anyMatch(step -> step.to().y() < step.from().y())
                && !assessReturnBeforeDescent(context, chain)) {
            explorationRetryFrom = next.from();
            refusedExplorationSteps.add(next.to());
            exploration = null;
            return retryPlan(context, UserMessage.of("friendai.mining.unreachable"));
        }
        setPhase(phaseFor(next.move()));
        exploration = null;
        return executeSteps(context, chain);
    }

    private State tickExecutor(TaskContext context) {
        PathExecutor.State state = executor.tick(context);
        if (state == PathExecutor.State.RUNNING) {
            return State.WORKING;
        }
        if (state == PathExecutor.State.FAILED) {
            lastWalkFailure = executor.failure();
            walkFailureStance = node();
            brokenBlocks += executor.brokenBlocks();
            rememberWalked(executor.stepIndex());
            rememberReturnRoute(executor.stepIndex());
            if (mode == Mode.EXPLORE && executor.stepIndex() < activeSteps.size()) {
                PathStep refused = activeSteps.get(executor.stepIndex());
                if (node().equals(refused.from())) {
                    explorationRetryFrom = refused.from();
                    refusedExplorationSteps.add(refused.to());
                }
            }
            if (mode == Mode.TARGETS) {
                if (lastWalkFailure != null && lastWalkFailure.step() != null) {
                    PathStep failed = lastWalkFailure.step();
                    refusedTargetEdges.add(new RefusedEdge(failed.from(), failed.to(), failed.move()));
                }
                // The route to this target failed: exclude it, or at least the stance it aimed for, so the next
                // plan tries another remaining candidate instead of walking the same way three times.
                Pos attempted = walkingTarget;
                if (attempted == null && goal != null) {
                    Node end = activeSteps.isEmpty()
                            ? node()
                            : activeSteps.getLast().to();
                    attempted = goal.plannedTarget(end, ExcavationGuard.planningView(context, context.pathingConfig()))
                            .orElse(null);
                }
                if (attempted != null) {
                    attemptedTarget = blockPos(attempted);
                    excludedTargets.add(attempted);
                }
                for (PathStep step : activeSteps) {
                    excludedStances.add(step.to());
                }
                if (activeSteps.isEmpty()) excludedStances.add(node());
            }
            walkingTarget = null;
            executor.stop(context);
            executor = null;
            activeSteps = List.of();
            remainingSteps = List.of();
            search = null;
            exploration = null;
            diagnostic = "walk-failed";
            walkFailures++;
            boolean exhausted =
                    mode == Mode.TARGETS && (walkFailures >= MAX_WALK_FAILURES || remainingTargets(context) == 0);
            return retryPlan(context, walkFailure(), mode != Mode.TARGETS, exhausted);
        }
        brokenBlocks += executor.brokenBlocks();
        executor.stop(context);
        executor = null;
        rememberWalked(activeSteps.size());
        rememberReturnRoute(activeSteps.size());
        for (PathStep completed : activeSteps) {
            if (mode == Mode.EXPLORE
                    && completed.to().y() <= targetY
                    && Math.abs(completed.from().x() - completed.to().x())
                                    + Math.abs(completed.from().z()
                                            - completed.to().z())
                            == 1) {
                completedExplorationSteps++;
            }
        }
        walkingTarget = null;
        if (mode != Mode.TARGETS) {
            noProgressPlans = 0;
            diagnostic = "";
            excludedStances.clear();
        }
        refusedExplorationSteps.clear();
        explorationRetryFrom = null;
        activeSteps = List.of();
        if (mustRelocateFromSupport && !node().equals(initialNode)) {
            mustRelocateFromSupport = false;
        }
        search = null;
        exploration = null;
        return State.WORKING;
    }

    /**
     * Combat or momentum can leave the body on a different stance between chains. Keep the original anchor and resume
     * only from an already walked stance or one with a verified, unobstructed step back to a breadcrumb.
     */
    private boolean rejoinReturnRoute(TaskContext context, Node current) {
        int visited = verifiedReturnRoute.lastIndexOf(current);
        if (visited >= 0) {
            verifiedReturnRoute.subList(visited + 1, verifiedReturnRoute.size()).clear();
            return true;
        }
        CellView view = ExcavationGuard.planningView(context, context.pathingConfig(), protectBuilds);
        for (int i = verifiedReturnRoute.size() - 1; i >= 0; i--) {
            Node previous = verifiedReturnRoute.get(i);
            if (Math.abs(current.x() - previous.x()) + Math.abs(current.z() - previous.z()) > 1
                    || Math.abs(current.y() - previous.y()) > 1) {
                continue;
            }
            ReturnAssessment.Leg back = probeInverse(view, current, previous);
            if (back.loaded() && back.verified() && back.supports() == 0) {
                verifiedReturnRoute.subList(i + 1, verifiedReturnRoute.size()).clear();
                verifiedReturnRoute.add(current);
                rememberSupport(current);
                return true;
            }
        }
        return false;
    }

    /** Checks every inverse edge in the current excavation route against the live, loaded terrain. */
    private boolean assessReturnBeforeDescent(TaskContext context, PathStep next) {
        return assessReturnBeforeDescent(context, List.of(next));
    }

    /** The same check for a chain of consecutive edges: every new cell counts as broken once the chain is walked. */
    private boolean assessReturnBeforeDescent(TaskContext context, List<PathStep> chain) {
        Node current = node();
        returnRefusal = "";
        returnLeg = "";
        if (verifiedReturnRoute.isEmpty()) {
            diagnostic = "return-route-stale-empty";
            requiredReturnSupports = 0;
            return false;
        }
        if (!verifiedReturnRoute.get(verifiedReturnRoute.size() - 1).equals(current)) {
            diagnostic = "return-route-stale-chain";
            requiredReturnSupports = 0;
            return false;
        }
        if (verifiedReturnRoute.size() + chain.size() >= 64) {
            diagnostic = "return-route-stale-long";
            requiredReturnSupports = 0;
            return false;
        }
        if (!explorationDimension.equals(
                context.level().dimension().identifier().toString())) {
            diagnostic = "return-route-dimension";
            returnRefusal = ReturnAssessment.Refusal.DIMENSION_CHANGED.name();
            requiredReturnSupports = 0;
            return false;
        }
        List<Node> forward = new ArrayList<>(verifiedReturnRoute);
        if (!forward.get(forward.size() - 1).equals(chain.getFirst().from())) {
            diagnostic = "return-route-stale-chain";
            requiredReturnSupports = 0;
            return false;
        }
        Set<Pos> newlyBroken = new HashSet<>();
        for (PathStep step : chain) {
            if (!step.from().equals(forward.getLast())) {
                diagnostic = "return-route-stale-chain";
                requiredReturnSupports = 0;
                return false;
            }
            forward.add(step.to());
            newlyBroken.addAll(step.breaks());
        }

        CellView live = ExcavationGuard.planningView(context, context.pathingConfig(), protectBuilds);
        CellView afterDescent = (x, y, z) -> {
            Pos pos = new Pos(x, y, z);
            return newlyBroken.contains(pos) ? Cell.AIR : live.at(x, y, z);
        };
        int spare = availableReturnSupports(context);
        List<ReturnAssessment.Leg> returnLegs = new ArrayList<>();
        for (int i = forward.size() - 1; i > 0; i--) {
            Node from = forward.get(i);
            Node to = forward.get(i - 1);
            returnLegs.add(probeInverse(afterDescent, from, to));
        }
        Node anchor = forward.getFirst();
        boolean anchorLoaded = context.level().hasChunkAt(blockPos(anchor.pos()));
        var evidence = new ReturnAssessment.RouteEvidence(
                explorationDimension,
                context.level().dimension().identifier().toString(),
                anchor,
                chain.getLast().to(),
                returnLegs,
                anchorLoaded,
                true);
        ReturnAssessment.Result result = ReturnAssessment.assess(evidence, spare);
        if (result.status() != ReturnAssessment.Status.SAFE) {
            requiredReturnSupports = 0;
            diagnostic = returnDiagnostic(result, spare);
            returnRefusal = result.refusal() == null ? "" : result.refusal().name();
            returnLeg = legText(result.failedLeg());
            return false;
        }
        requiredReturnSupports = result.requiredSupports();
        diagnostic = "";
        return true;
    }

    /** One bounded line naming the first refused inverse edge and its cause, for the debug trace and the log. */
    private static String returnDiagnostic(ReturnAssessment.Result result, int spare) {
        return switch (result.refusal()) {
            case SUPPORTS -> "return-needs-supports-" + result.requiredSupports() + "-spare-" + spare;
            case LEG_UNLOADED -> "return-route-unloaded-" + legText(result.failedLeg());
            case LEG_OBSTRUCTED -> "return-route-obstructed-" + legText(result.failedLeg());
            case LEG_BROKEN_CHAIN -> "return-route-chain-" + legText(result.failedLeg());
            case ANCHOR_UNREACHED -> "return-route-anchor-" + legText(result.failedLeg());
            case ANCHOR_UNLOADED -> "return-route-anchor-unloaded";
            case DIMENSION_CHANGED -> "return-route-dimension";
            case STALE -> "return-route-stale";
            case null -> "return-route-unknown";
        };
    }

    private static String legText(ReturnAssessment.Leg leg) {
        if (leg == null) return "none";
        return nodeText(leg.from()) + "->" + nodeText(leg.to());
    }

    private static String nodeText(Node node) {
        return node.x() + "," + node.y() + "," + node.z();
    }

    private ReturnAssessment.Leg probeInverse(CellView view, Node from, Node to) {
        int[][] relevant = {
            {from.x(), from.y(), from.z()},
            {from.x(), from.y() + 1, from.z()},
            {from.x(), from.y() - 1, from.z()},
            {to.x(), to.y(), to.z()},
            {to.x(), to.y() + 1, to.z()},
            {to.x(), to.y() - 1, to.z()}
        };
        for (int[] cell : relevant) {
            if (view.at(cell[0], cell[1], cell[2]).kind() == Cell.Kind.UNLOADED) {
                return new ReturnAssessment.Leg(from, to, 0, false, false);
            }
        }
        PathGoal goal = new PathGoal() {
            @Override
            public boolean isGoal(Node ignored, CellView ignoredView) {
                return false;
            }

            @Override
            public double heuristic(Node ignored, CostModel ignoredCosts) {
                return 0;
            }

            @Override
            public boolean protects(Pos pos) {
                return supports.contains(pos);
            }
        };
        List<PathStep> options = new ArrayList<>();
        new MoveGenerator(
                        view,
                        CostModel.DEFAULTS,
                        goal,
                        1.0,
                        companion.canSprint(),
                        MoveGenerator.underwaterRunLimit(
                                companion.getAirSupply(),
                                companion.canBreatheUnderwater()
                                        || companion.hasEffect(net.minecraft.world.effect.MobEffects.WATER_BREATHING)))
                .neighbours(from, 0, 32, 0, options::add);
        PathStep best = null;
        for (PathStep option : options) {
            if (!option.to().equals(to) || !option.breaks().isEmpty()) continue;
            if (best == null
                    || option.places().size() < best.places().size()
                    || (option.places().size() == best.places().size() && option.cost() < best.cost())) {
                best = option;
            }
        }
        if (best == null) return new ReturnAssessment.Leg(from, to, 0, true, false);
        for (Pos placed : best.places()) {
            if (view.at(placed.x(), placed.y(), placed.z()).kind() == Cell.Kind.UNLOADED) {
                return new ReturnAssessment.Leg(from, to, 0, false, false);
            }
        }
        return new ReturnAssessment.Leg(from, to, best.places().size(), true, true);
    }

    private int availableReturnSupports(TaskContext context) {
        if (!context.pathingConfig().allowPlace()) return 0;
        var reserve = context.materialReserve().forReturnLeg();
        return reserve.free("minecraft:dirt", companion.inventory().countItem(Items.DIRT))
                + reserve.free("minecraft:cobblestone", companion.inventory().countItem(Items.COBBLESTONE));
    }

    private void rememberReturnRoute(int count) {
        if (mode != Mode.EXPLORE || count <= 0 || verifiedReturnRoute.isEmpty()) return;
        for (int i = 0; i < Math.min(count, activeSteps.size()); i++) {
            PathStep step = activeSteps.get(i);
            if (!verifiedReturnRoute.getLast().equals(step.from())) {
                verifiedReturnRoute.clear();
                requiredReturnSupports = 0;
                return;
            }
            verifiedReturnRoute.add(step.to());
        }
    }

    private State tickExtraction(TaskContext context) {
        boolean sealPending = sealFluid && !descent;
        MiningRefusal supportRefusal =
                descent && target != null ? MiningRefusal.check(context, target, true, protectBuilds) : null;
        boolean refused = target == null
                || (descent
                        ? supportRefusal != null
                        : !guard(context).allowTarget(context, target, stepDownTargets, sealPending));
        if (refused) {
            UserMessage lost = target == null
                    ? UserMessage.of("friendai.mining.unreachable")
                    : descent
                            ? ownerMessage(supportRefusal)
                            : guard(context).targetFailure(context, target, sealPending);
            return refuseExtractionTarget(
                    context, lost, target == null ? "target-gone" : "target-refused-" + shortKey(lost.key()), false);
        }
        if (sealPending) {
            var place = PlaceGuard.protecting(context, target);
            if (place != null) {
                MiningRefusal refusal = new MiningRefusal.PlaceProtected(
                        target,
                        place.name(),
                        place.kind(),
                        place.radius(),
                        place.anchor().x(),
                        place.anchor().z());
                return refuseExtractionTarget(context, ownerMessage(refusal), "target-refused-place_protected", false);
            }
        }
        if (!DropRoom.hasRoom(context, target)) {
            return inventoryFull(context);
        }
        if (!catchChecked) {
            catchChecked = true;
            DropGuard.Plan plan = DropGuard.plan(context, target, placements);
            if (plan.refusal() != null) {
                excludedTargets.add(plain(target));
                UserMessage refusal = ownerMessage(plan.refusal());
                stopExtraction(context);
                target = null;
                search = null;
                descent = false;
                diagnostic = "catch-refused";
                return retryPlan(context, refusal);
            }
            platform = plan.platform();
        }
        if (platform != null) {
            CatchPlatform.State state = platform.tick(context);
            if (state == CatchPlatform.State.WORKING) {
                return State.WORKING;
            }
            CatchPlatform finished = platform;
            platform = null;
            if (state == CatchPlatform.State.REFUSED) {
                stopExtraction(context);
                MiningRefusal refusal = new MiningRefusal.DropUnprotected(
                        target, null, DropRisk.Reason.PROTECTED_CELL, finished.failure());
                excludedTargets.add(plain(target));
                target = null;
                search = null;
                descent = false;
                diagnostic = "platform-refused";
                return retryPlan(context, ownerMessage(refusal));
            }
        }
        if (sealPending) {
            State sealing = sealBeforeBreak(context);
            if (sealing != null) {
                return sealing;
            }
            if (!guard(context).allowTarget(context, target, stepDownTargets)) {
                UserMessage lost = guard(context).targetFailure(context, target, false);
                return refuseExtractionTarget(context, lost, "target-refused-" + shortKey(lost.key()), false);
            }
            if (extraction == null) {
                extraction = new BreakAction(target, false, protectBuilds);
            }
        }
        BreakAction.State result = extraction.tick(context, matches);
        if (result == BreakAction.State.WORKING) {
            setPhase("extract");
            return State.WORKING;
        }
        MiningRefusal refusal = extraction.refusal();
        extraction.stop(context);
        extraction = null;
        if (result == BreakAction.State.BROKEN) {
            brokenBlocks++;
            noProgressPlans = 0;
            walkFailures = 0;
            diagnostic = "";
            attemptedTarget = null;
            unsafeSupportRefusals.clear();
            search = null;
            descent = false;
            return lastState = State.EXTRACTED;
        }
        if (target != null) {
            if (result == BreakAction.State.BLOCKED) {
                excludedStances.add(node());
            } else {
                excludedTargets.add(plain(target));
            }
        }
        target = null;
        search = null;
        descent = false;
        diagnostic = result == BreakAction.State.BLOCKED ? "break-blocked" : "break-failed";
        return retryPlan(
                context,
                result == BreakAction.State.BLOCKED
                        ? ownerMessage(refusal)
                        : UserMessage.of("friendai.mining.unreachable"));
    }

    private void stopExtraction(TaskContext context) {
        if (extraction != null) {
            extraction.stop(context);
            extraction = null;
        }
    }

    private State refuseExtractionTarget(TaskContext context, UserMessage lost, String token, boolean stance) {
        stopExtraction(context);
        if (target != null) {
            if (stance) {
                excludedStances.add(node());
            } else {
                excludedTargets.add(plain(target));
            }
        }
        diagnostic = token;
        target = null;
        descent = false;
        return retryPlan(context, lost);
    }

    private State inventoryFull(TaskContext context) {
        stopExtraction(context);
        target = null;
        search = null;
        descent = false;
        diagnostic = "inventory-full";
        return fail(context, UserMessage.of("friendai.mining.inventory_full"));
    }

    /**
     * Plugs the current target's fluid neighbours before the first break. Returns {@code WORKING} while a plug is
     * being placed, a failed state with the typed refusal when the fluid cannot be sealed, or null once the target is
     * dry and the ordinary break check may run.
     */
    private State sealBeforeBreak(TaskContext context) {
        if (PlaceGuard.protects(context, target)) {
            return null;
        }
        CellView view = ExcavationGuard.planningView(context, context.pathingConfig());
        Pos at = plain(target);
        FluidSeal.Plan plan = FluidSeal.plan(view, at, pos -> canSealFluid(context, pos));
        if (plan.blocked()) {
            return refuseFluid(context, plan, blockedSealReason(context, plan.blockedAt()));
        }
        if (!plan.needsSeal()) {
            sealer = null;
            sealerTarget = null;
            sealerCells = List.of();
            return null;
        }
        // A break already in progress must restart after the plug: the opening is about to change under its crack.
        stopExtraction(context);
        if (sealer == null || !target.equals(sealerTarget) || !plan.cells().equals(sealerCells)) {
            MaterialPicker materials = materials(context);
            if (materials.count(companion.inventory()) < plan.cells().size()) {
                return refuseFluid(context, plan, "not enough building blocks to seal every fluid cell");
            }
            List<BlockPos> cells = new ArrayList<>(plan.cells().size());
            for (Pos cell : plan.cells()) {
                cells.add(blockPos(cell));
            }
            sealer = new FluidSealer(target, cells, materials);
            sealerTarget = target;
            sealerCells = List.copyOf(plan.cells());
        }
        FluidSealer.State state = sealer.tick(context);
        if (state == FluidSealer.State.WORKING) {
            setPhase("seal");
            return State.WORKING;
        }
        if (state == FluidSealer.State.REFUSED) {
            return refuseFluid(context, plan, sealer.failure());
        }
        sealer = null;
        sealerTarget = null;
        sealerCells = List.of();
        return null;
    }

    private MaterialPicker materials(TaskContext context) {
        return new MaterialPicker(
                context.pathingConfig(), context.breakList(), context.placeList(), context.materialReserve());
    }

    /** Whether the live block at a fluid neighbour can actually be replaced by a carried block. */
    private boolean canSealFluid(TaskContext context, Pos pos) {
        if (!context.pathingConfig().allowPlace()) {
            return false;
        }
        BlockPos at = blockPos(pos);
        if (!context.level().hasChunkAt(at)
                || PlaceGuard.protects(context, at)
                || !companion.hands().canInteract(at)) {
            return false;
        }
        BlockState state = context.level().getBlockState(at);
        return state.getDestroySpeed(context.level(), at) >= 0 && state.canBeReplaced();
    }

    private String blockedSealReason(TaskContext context, Pos blockedAt) {
        if (blockedAt == null) {
            return "";
        }
        if (!context.pathingConfig().allowPlace()) {
            return "placing is disabled";
        }
        BlockPos at = blockPos(blockedAt);
        if (PlaceGuard.protects(context, at) || !companion.hands().canInteract(at)) {
            return "the fluid cell is protected";
        }
        BlockState state = context.level().getBlockState(at);
        if (state.getDestroySpeed(context.level(), at) < 0) {
            return "the fluid cell is unbreakable";
        }
        if (!state.canBeReplaced()) {
            return "the fluid cell cannot be replaced";
        }
        return "the fluid cell cannot be sealed";
    }

    /** Stops work on the target because its fluid neighbour cannot be sealed first, and types the cause. */
    private State refuseFluid(TaskContext context, FluidSeal.Plan plan, String detail) {
        stopExtraction(context);
        sealer = null;
        sealerTarget = null;
        sealerCells = List.of();
        FluidSeal.Kind kind = plan.fluid() == null ? FluidSeal.Kind.WATER : plan.fluid();
        String reason = detail == null ? "" : detail;
        MiningRefusal.FluidAhead refusal = new MiningRefusal.FluidAhead(target, kind, reason);
        boolean lava = kind == FluidSeal.Kind.LAVA;
        diagnostic = (lava ? "lava-ahead" : "water-ahead") + (reason.isBlank() ? "" : " (" + reason + ")");
        if (target != null) {
            excludedTargets.add(plain(target));
        }
        target = null;
        search = null;
        descent = false;
        return retryPlan(context, ownerMessage(refusal));
    }

    /** A translated sentence for the owner, one per typed refusal; the model gets the English one elsewhere. */
    private static UserMessage ownerMessage(MiningRefusal refusal) {
        if (refusal == null) {
            return UserMessage.of("friendai.mining.unsafe_support");
        }
        return switch (refusal) {
            case MiningRefusal.ServerProtected p -> UserMessage.of("friendai.mining.server_protected", coords(p.pos()));
            case MiningRefusal.PlaceProtected p -> UserMessage.of("friendai.mining.place_protected", coords(p.pos()));
            case MiningRefusal.OwnSupport p -> UserMessage.of("friendai.mining.own_support_unsafe", coords(p.pos()));
            case MiningRefusal.LavaBelow p -> UserMessage.of("friendai.mining.lava_below", coords(p.pos()));
            case MiningRefusal.FluidAhead f ->
                UserMessage.of(
                        f.fluid() == FluidSeal.Kind.LAVA ? "friendai.mining.lava_ahead" : "friendai.mining.water_ahead",
                        coords(f.pos()));
            case MiningRefusal.Blacklisted p -> UserMessage.of("friendai.mining.not_breakable", coords(p.pos()));
            case MiningRefusal.Unbreakable p -> UserMessage.of("friendai.mining.not_breakable", coords(p.pos()));
            case MiningRefusal.OutOfReach p -> UserMessage.of("friendai.mining.unreachable");
            case MiningRefusal.DropUnprotected p -> UserMessage.of("friendai.mining.drop_unprotected", coords(p.pos()));
            case MiningRefusal.WrongTool p -> UserMessage.of("friendai.mining.no_tool");
            case MiningRefusal.BuildProtected p -> UserMessage.of("friendai.mining.build_protected");
            case MiningRefusal.OutsideBounds p -> UserMessage.of("friendai.mining.outside_bounds", coords(p.pos()));
        };
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    /**
     * Walks a run of consecutive steps without planning in between. The executor still checks every step against the
     * live world, so a stale step fails and the next plan starts from where the companion stands. The steps beyond the
     * chain stay planned: the next tick continues the same passage instead of searching for the same route again.
     */
    private State executeSteps(TaskContext context, List<PathStep> steps) {
        long remaining = maxBlocks - brokenBlocks;
        List<PathStep> chain = new ArrayList<>();
        long breaks = 0;
        double cost = 0;
        int consumed = 0;
        for (PathStep step : steps) {
            if (chain.size() >= MAX_CHAIN || breaks + step.breaks().size() > remaining) {
                break;
            }
            breaks += step.breaks().size();
            cost += step.cost();
            chain.add(step);
            consumed++;
        }
        remainingSteps = List.copyOf(steps.subList(consumed, steps.size()));
        if (chain.isEmpty()) {
            remainingSteps = List.of();
            return exhaust(context, "blocks");
        }
        Path route = new Path(chain, cost, (int) breaks, 0, false);
        PathingConfig config = context.pathingConfig().withActions(true, false);
        executor = new PathExecutor(
                route,
                new MaterialPicker(config, context.breakList(), context.placeList(), context.materialReserve()),
                config,
                guard(context),
                null,
                context.breakList(),
                protectBuilds);
        activeSteps = List.copyOf(chain);
        search = null;
        return State.WORKING;
    }

    /** Keeps the floors of the first {@code count} steps of the running route, so they are never mined away. */
    private void rememberWalked(int count) {
        for (int i = 0; i < Math.min(count, activeSteps.size()); i++) {
            rememberSupport(activeSteps.get(i).from());
            rememberSupport(activeSteps.get(i).to());
        }
    }

    private void createTargetSearch(TaskContext context) {
        var view = ExcavationGuard.planningView(context, context.pathingConfig(), protectBuilds);
        List<Pos> candidates = new ArrayList<>();
        for (BlockPos candidate : targets) {
            Pos plain = plain(candidate);
            if (!excludedTargets.contains(plain)) {
                candidates.add(plain);
            }
        }
        boolean allowWater = ExcavationGuard.hasBreathForWater(companion);
        goal = new MiningGoal(
                candidates,
                closeApproach ? 1.5 : Approach.REACH,
                companion.getEyeHeight(),
                supports,
                excludedStances,
                closeApproach,
                stepDownTargets,
                sealFluid,
                allowWater);
        MiningPathPolicy miningPolicy = new MiningPathPolicy(view, bounds, supports, CostModel.DEFAULTS, allowWater);
        PathPolicy policy = (freshView, step) -> {
            if (!refusedTargetEdges.isEmpty()
                    && refusedTargetEdges.contains(new RefusedEdge(step.from(), step.to(), step.move()))) {
                return java.util.Optional.empty();
            }
            // A body standing on one of its targets has to leave that cell before it can be mined, and the move
            // generator never offers a step that breaks the block under the feet. Refusing every dig from the first
            // stance instead walls the companion into a stone layer: it may neither walk out nor open the neighbour
            // that would give it a place to stand. Only the support cell itself is off limits here.
            if (mustRelocateFromSupport
                    && step.from().equals(initialNode)
                    && step.breaks().contains(initialNode.support())) {
                return java.util.Optional.empty();
            }
            return miningPolicy.prepare(freshView, step);
        };
        search = new PathSearch(
                view,
                CostModel.DEFAULTS,
                goal,
                node(),
                new SearchOptions(
                        context.pathingConfig().maxNodes(),
                        bounds.radius(),
                        0,
                        1,
                        companion.canSprint(),
                        MoveGenerator.underwaterRunLimit(
                                companion.getAirSupply(),
                                companion.canBreatheUnderwater()
                                        || companion.hasEffect(net.minecraft.world.effect.MobEffects.WATER_BREATHING))),
                policy);
    }

    private void rememberCurrentSupport() {
        Pos support = node().support();
        if (!targets.contains(blockPos(support))) {
            supports.add(support);
        }
    }

    private void rememberSupport(Node at) {
        Pos support = at.support();
        if (!targets.contains(blockPos(support))) {
            supports.add(support);
        }
    }

    /**
     * Whether a fall has to be waited out before planning. A body in the air has no stance of its own: nothing under
     * its feet holds it up, so every candidate is refused and three plans in a row turn a landing — a companion that
     * dropped into the hole it just opened — into "the resource cannot be reached safely". The wait is bounded, because
     * a body that never lands (a void, a long drop) still has to report something.
     */
    private boolean waitForGround() {
        if (companion.onGround()) {
            airborneTicks = 0;
            return false;
        }
        if (++airborneTicks > MAX_AIRBORNE_TICKS) {
            airborneTicks = 0;
            return false;
        }
        setPhase("settle");
        return true;
    }

    /**
     * When the local exploration bounds sit inside a place the owner protects, no first dig can succeed. Report that
     * once instead of walking around or retrying a route the planner can never find. A partly covered area is left to
     * the planner so it can still route around the protected cells and dig outside them.
     */
    private MiningRefusal.PlaceProtected exploreBoundsPlaceRefusal(TaskContext context) {
        BlockPos at = blockPos(node().pos());
        Place place = PlaceGuard.protecting(context, at);
        if (place == null) return null;
        int radius = bounds.radius();
        for (int x : new int[] {at.getX() - radius, at.getX(), at.getX() + radius}) {
            for (int z : new int[] {at.getZ() - radius, at.getZ(), at.getZ() + radius}) {
                if (!place.contains(new Pos(x, at.getY(), z)) || !place.contains(new Pos(x, at.getY() - 1, z))) {
                    return null;
                }
            }
        }
        return placeRefusal(place, at);
    }

    private MiningRefusal.PlaceProtected placeRefusalAt(TaskContext context) {
        BlockPos at = blockPos(node().pos());
        Place place = PlaceGuard.protecting(context, at);
        return place == null ? null : placeRefusal(place, at);
    }

    private static MiningRefusal.PlaceProtected placeRefusal(Place place, BlockPos at) {
        return new MiningRefusal.PlaceProtected(
                at,
                place.name(),
                place.kind(),
                place.radius(),
                place.anchor().x(),
                place.anchor().z());
    }

    private State retryPlan(TaskContext context, String key) {
        return retryPlan(context, UserMessage.of(key));
    }

    /** A route the executor could not walk is a blocked way to the target, not a safety refusal. */
    static UserMessage walkFailure() {
        return UserMessage.of("friendai.mining.unreachable");
    }

    private State retryPlan(TaskContext context, UserMessage reason) {
        return retryPlan(context, reason, true, false);
    }

    private State retryPlan(TaskContext context, UserMessage reason, boolean countsNoProgress, boolean exhausted) {
        if (!diagnostic.isEmpty()) {
            Map<String, String> facts = new java.util.LinkedHashMap<>();
            facts.put("diagnostic", diagnostic);
            facts.put(
                    "target",
                    target != null ? coords(target) : attemptedTarget != null ? coords(attemptedTarget) : "none");
            facts.put("excludedTargets", Integer.toString(excludedTargets.size()));
            facts.put("excludedStances", Integer.toString(excludedStances.size()));
            facts.put("candidates", Integer.toString(targets.size()));
            facts.put("ticks", Integer.toString(ticks));
            facts.put("walkFailures", Integer.toString(walkFailures));
            addRouteFailureDetails(facts);
            context.decision(LogEvents.RESOURCE_DECISION, "diagnostic", facts);
        }
        if (countsNoProgress) noProgressPlans++;
        if (primaryFailure == null) {
            primaryFailure = reason;
            primaryDiagnostic = diagnostic;
        }
        if ("friendai.mining.no_tool".equals(reason.key())) {
            toolFailure = reason;
        }
        search = null;
        exploration = null;
        sealer = null;
        sealerTarget = null;
        sealerCells = List.of();
        remainingSteps = List.of();
        if (exhausted || noProgressPlans >= 3) {
            return fail(context, reason);
        }
        return State.WORKING;
    }

    /** Targets still present and not excluded by a failed walk or refusal. */
    private int remainingTargets(TaskContext context) {
        int remaining = 0;
        for (BlockPos candidate : targets) {
            if (excludedTargets.contains(plain(candidate))) continue;
            if (context.level().hasChunkAt(candidate)
                    && context.level().getBlockState(candidate).isAir()) continue;
            remaining++;
        }
        return remaining;
    }

    private State fail(TaskContext context, UserMessage reason) {
        // A missing tool is the actionable cause; retries after excluding that target only see "no candidates"
        // and would otherwise report the vague "unreachable" instead.
        failure = toolFailure != null ? toolFailure : primaryFailure != null ? primaryFailure : reason;
        logFailure(context, failure, "");
        lastState = State.FAILED;
        return lastState;
    }

    private State exhaust(TaskContext context, String budget) {
        failure = UserMessage.of("friendai.mining.search_limit");
        logFailure(context, failure, budget);
        lastState = State.EXHAUSTED;
        stop(context);
        return lastState;
    }

    /** Records why mining stopped in the task log and the game log instead of a screen message. */
    private void logFailure(TaskContext context, UserMessage reason, String budget) {
        String targetText = failureTarget();
        int broken = brokenBlocks();
        Map<String, String> facts = exhaustionFacts(
                reason.key(),
                diagnostic,
                targetText,
                targets.size(),
                excludedTargets.size(),
                excludedStances.size(),
                broken,
                maxBlocks,
                ticks,
                maxTicks,
                budget);
        addRouteFailureDetails(facts);
        context.decision(LogEvents.RESOURCE_DECISION, "mining_failed", facts);
        FriendaiMod.LOGGER.warn(
                "{}{}{}",
                exhaustionWarning(
                        companion.getName().getString(),
                        reason.key(),
                        diagnostic,
                        targetText,
                        targets.size(),
                        broken,
                        maxBlocks,
                        ticks,
                        maxTicks,
                        budget),
                walkFailureDetail(),
                returnLeg.isEmpty() ? "" : " (return leg " + returnLeg + ")");
    }

    private void addRouteFailureDetails(Map<String, String> facts) {
        if (!returnRefusal.isEmpty()) facts.put("returnRefusal", returnRefusal);
        if (!returnLeg.isEmpty()) facts.put("returnLeg", returnLeg);
        if (!diagnostic.equals("walk-failed") || lastWalkFailure == null) return;
        facts.put("walkCause", walkCause(lastWalkFailure));
        facts.put("walkAt", nodeText(walkFailureStance));
        if (lastWalkFailure.step() != null) {
            facts.put("walkLeg", walkLeg(lastWalkFailure.step()));
        }
        if (lastWalkFailure.cell() != null) {
            facts.put("walkCell", positionText(lastWalkFailure.cell()));
        }
    }

    private String walkFailureDetail() {
        if (!diagnostic.equals("walk-failed") || lastWalkFailure == null) return "";
        return " (walk cause=" + walkCause(lastWalkFailure)
                + ", stance=" + nodeText(walkFailureStance)
                + (lastWalkFailure.step() == null ? "" : ", " + walkLeg(lastWalkFailure.step()))
                + (lastWalkFailure.cell() == null ? "" : ", cell=" + positionText(lastWalkFailure.cell()))
                + ")";
    }

    private static String walkCause(PathExecutor.Failure failure) {
        return failure.detail().isEmpty() ? failure.reason() : failure.reason() + " (" + failure.detail() + ")";
    }

    private static String positionText(Pos pos) {
        return pos.x() + "," + pos.y() + "," + pos.z();
    }

    private static String walkLeg(PathStep step) {
        return step.move().name().toLowerCase(java.util.Locale.ROOT) + " " + nodeText(step.from()) + "->"
                + nodeText(step.to());
    }

    /** The block this session was working on, or the depth it was exploring when no single target is active. */
    private String failureTarget() {
        if (target != null) return coords(target);
        if (attemptedTarget != null) return coords(attemptedTarget);
        if (!targets.isEmpty()) return coords(targets.getFirst());
        if (mode == Mode.EXPLORE) return "explore y=" + targetY + " heading=" + heading;
        return "none";
    }

    private static String resolvedDiagnostic(String diagnostic, String budget) {
        if (diagnostic != null && !diagnostic.isBlank()) return diagnostic;
        if (budget != null && !budget.isBlank()) return "budget-" + budget;
        return "none";
    }

    static Map<String, String> exhaustionFacts(
            String failureKey,
            String diagnostic,
            String target,
            int candidates,
            int excludedTargets,
            int excludedStances,
            int broken,
            int maxBlocks,
            int ticks,
            int maxTicks,
            String budget) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("failure", failureKey);
        facts.put("diagnostic", resolvedDiagnostic(diagnostic, budget));
        facts.put("target", target == null || target.isBlank() ? "none" : target);
        facts.put("candidates", Integer.toString(candidates));
        facts.put("excludedTargets", Integer.toString(excludedTargets));
        facts.put("excludedStances", Integer.toString(excludedStances));
        facts.put("broken", Integer.toString(broken));
        facts.put("max_blocks", Integer.toString(maxBlocks));
        facts.put("ticks", Integer.toString(ticks));
        facts.put("max_ticks", Integer.toString(maxTicks));
        if (budget != null && !budget.isBlank()) facts.put("budget", budget);
        return facts;
    }

    static String exhaustionWarning(
            String companionName,
            String failureKey,
            String diagnostic,
            String target,
            int candidates,
            int broken,
            int maxBlocks,
            int ticks,
            int maxTicks,
            String budget) {
        return "Mining stopped for " + companionName + ": " + failureKey + " (diagnostic="
                + resolvedDiagnostic(diagnostic, budget) + ", target="
                + (target == null || target.isBlank() ? "none" : target) + ", candidates=" + candidates
                + ", broken=" + broken + "/" + maxBlocks + ", ticks=" + ticks + "/" + maxTicks
                + ", budget=" + (budget == null || budget.isBlank() ? "none" : budget) + ")";
    }

    private void setPhase(String next) {
        if (phase.equals(next)) {
            return;
        }
        phase = next;
    }

    /** The shared per-tick search slice: mining and exploration searches obey the same server-wide allowance. */
    private long searchBudget(TaskContext context) {
        return context.searchBudgetNanos();
    }

    private ExcavationGuard guard(TaskContext context) {
        return new ExcavationGuard(bounds, supports, protectBuilds, mode == Mode.TARGETS);
    }

    private Node node() {
        BlockPos pos = companion.blockPosition();
        return new Node(pos.getX(), pos.getY(), pos.getZ());
    }

    /** The steps of the route the running executor walks; empty while none runs. */
    private List<PathStep> activeSteps = List.of();

    /** The planned steps after the running chain: the rest of the same passage, walked before planning again. */
    private List<PathStep> remainingSteps = List.of();

    private static String phaseFor(Move move) {
        return switch (move) {
            case ASCEND, DIG_ASCEND -> "ascend";
            case DESCEND, DIG_DESCEND -> "descend";
            case DIG -> "tunnel";
            case CRAWL -> "crawl";
            default -> "approach";
        };
    }

    private static Pos plain(BlockPos pos) {
        return new Pos(pos.getX(), pos.getY(), pos.getZ());
    }

    private static BlockPos blockPos(Pos pos) {
        return new BlockPos(pos.x(), pos.y(), pos.z());
    }
}
