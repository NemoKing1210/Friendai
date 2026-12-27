package dev.friendai.features.acquisition.minecraft.task;

import dev.friendai.debug.DebugAction;
import dev.friendai.debug.WorkCell;
import dev.friendai.debug.WorkKind;
import dev.friendai.debug.WorkSet;
import dev.friendai.debug.WorkStatus;
import dev.friendai.features.acquisition.minecraft.kit.ExpeditionKit;
import dev.friendai.features.acquisition.minecraft.search.SearchFrontierFacts;
import dev.friendai.features.acquisition.minecraft.search.SearchTargets;
import dev.friendai.features.knowledge.ResourceKnowledgeText;
import dev.friendai.features.knowledge.ResourceQuery;
import dev.friendai.features.knowledge.search.ExpeditionKitPolicy;
import dev.friendai.features.knowledge.search.FrontierRing;
import dev.friendai.features.knowledge.search.ResourceSearchProfile;
import dev.friendai.features.knowledge.search.SearchCoverage;
import dev.friendai.features.knowledge.search.SearchFailureText;
import dev.friendai.features.knowledge.search.SearchHint;
import dev.friendai.features.knowledge.search.SearchPlanner;
import dev.friendai.features.knowledge.search.SearchSession;
import dev.friendai.features.knowledge.search.TargetKind;
import dev.friendai.features.navigation.minecraft.nav.ResourceJourney;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.perception.resource.CaveEntranceObservation;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Purposeful search over a deterministic set of local viewpoints. The target kind decides what counts as found;
 * terrain, trail, return cost and an optional model hint decide where to go next. Resource identity comes from direct
 * sight or from a face exposed by the companion's own successful break.
 */
public final class ResourceSearchDriver implements Task {
    private static final int LOCAL_INSPECT_TICKS = 40;
    private static final int ARRIVAL_WAIT_TICKS = 40;
    private final SearchSession session;
    private final TargetKind target;
    private final ResourceSearchProfile profile;
    private final int radius;
    private final boolean expedition;
    private final ResourceSearchProfile.Strategy selectedStrategy;
    private ResourceSearchProfile.Strategy activeStrategy;
    private final String requestedHeading;
    private final CaveEntranceObservation caveEntrance;
    private final SearchHint hint;
    /** A resumed trip keeps the origin it started from; a fresh one starts where the companion stands. */
    private final Pos baseOrigin;
    /** A restart interrupted a walk home: go straight there instead of planning another leg. */
    private final boolean resumeReturn;

    private final String recoveryNote;
    private final SearchPlanner planner = new SearchPlanner();
    private final long startTravel;
    private final long startTicks;
    private final int startExcavation;
    private long foundCheckedTick = Long.MIN_VALUE;
    private boolean foundCached;
    private ResourceJourney journey;
    private Pos origin;
    private Pos lastPosition;
    private boolean returning;
    private boolean found;
    private boolean waiting;
    private boolean hintLogged;
    private boolean statsRecorded;
    private String summary = "search has not started";
    private String returnFailureReason = "";
    private String historicalEvidence = "";
    private int inspected;
    private ExploreTaskFactory.MiningTask miningSearch;
    private final ExploreTaskFactory exploreTaskFactory;
    private int accountedExcavation;
    private String originDimension;
    private List<Pos> safeReturnRoute = List.of();
    private java.util.Map<String, Integer> travelNeeds = java.util.Map.of();
    private int returnSupports;
    private String startupFailure;
    private SearchPlanner.Frontier activeFrontier;
    private boolean caveScanning;
    private int caveScanTicks;
    private int localWaitTicks;
    private int arrivalWaitTicks;
    private boolean awaitingArrival;
    private SearchPlanner.Frontier pendingFrontier;

    public ResourceSearchDriver(
            SearchSession session,
            TargetKind target,
            ResourceSearchProfile profile,
            int radius,
            boolean expedition,
            ResourceSearchProfile.Strategy selectedStrategy,
            String requestedHeading,
            CaveEntranceObservation caveEntrance,
            SearchHint hint) {
        this(
                session,
                target,
                profile,
                radius,
                expedition,
                selectedStrategy,
                requestedHeading,
                caveEntrance,
                hint,
                false,
                ExploreTaskFactory.UNAVAILABLE);
    }

    public ResourceSearchDriver(
            SearchSession session,
            TargetKind target,
            ResourceSearchProfile profile,
            int radius,
            boolean expedition,
            ResourceSearchProfile.Strategy selectedStrategy,
            String requestedHeading,
            CaveEntranceObservation caveEntrance,
            SearchHint hint,
            boolean initialFound) {
        this(
                session,
                target,
                profile,
                radius,
                expedition,
                selectedStrategy,
                requestedHeading,
                caveEntrance,
                hint,
                initialFound,
                ExploreTaskFactory.UNAVAILABLE);
    }

    public ResourceSearchDriver(
            SearchSession session,
            TargetKind target,
            ResourceSearchProfile profile,
            int radius,
            boolean expedition,
            ResourceSearchProfile.Strategy selectedStrategy,
            String requestedHeading,
            CaveEntranceObservation caveEntrance,
            SearchHint hint,
            boolean initialFound,
            ExploreTaskFactory exploreTaskFactory) {
        this(
                session,
                target,
                profile,
                radius,
                expedition,
                selectedStrategy,
                requestedHeading,
                caveEntrance,
                hint,
                initialFound,
                exploreTaskFactory,
                null,
                false,
                "");
    }

    public ResourceSearchDriver(
            SearchSession session,
            TargetKind target,
            ResourceSearchProfile profile,
            int radius,
            boolean expedition,
            ResourceSearchProfile.Strategy selectedStrategy,
            String requestedHeading,
            CaveEntranceObservation caveEntrance,
            SearchHint hint,
            boolean initialFound,
            ExploreTaskFactory exploreTaskFactory,
            Pos baseOrigin,
            boolean resumeReturn,
            String recoveryNote) {
        this.session = session;
        this.target = target;
        this.profile = profile;
        this.radius = Math.max(16, radius);
        this.expedition = expedition;
        this.selectedStrategy = selectedStrategy;
        this.activeStrategy = selectedStrategy;
        this.requestedHeading = requestedHeading;
        this.caveEntrance = caveEntrance;
        this.hint = hint;
        this.exploreTaskFactory = exploreTaskFactory;
        this.baseOrigin = baseOrigin;
        this.resumeReturn = resumeReturn;
        this.recoveryNote = recoveryNote == null ? "" : recoveryNote;
        var snapshot = session.snapshot();
        this.startTravel = Math.round(snapshot.spentTravelBlocks());
        this.startTicks = snapshot.spentTicks();
        this.startExcavation = snapshot.excavationBlocks();
        this.found = initialFound || snapshot.discovered();
    }

    @Override
    public String type() {
        return "resource_search_driver";
    }

    @Override
    public boolean hasTimeout() {
        return false;
    }

    @Override
    public java.util.Map<String, Integer> travelMaterialNeeds(TaskContext context) {
        return travelNeeds;
    }

    @Override
    public void start(TaskContext context) {
        boolean resumed = baseOrigin != null;
        origin = resumed ? baseOrigin : current(context);
        originDimension = context.level().dimension().identifier().toString();
        historicalEvidence = historicalEvidence(context);
        lastPosition = current(context);
        // A resumed session already sits in the phase it must continue; advancing it here with no frontier
        // would look like "no frontier remains" and finish a valid trip by mistake.
        if (!resumed) session.advance(input(context, null, SearchSession.LegOutcome.NONE, false, 0));
        if (resumeReturn) {
            returning = true;
            if (distance(current(context), origin) > 2) journey = returnJourney(context);
            summary = diagnostic("returning to the search origin after the restart");
            return;
        }
        if (selectedStrategy == ResourceSearchProfile.Strategy.SURFACE) {
            localWaitTicks = 0;
            context.observations().scheduleSweep(context.companion(), logicalTick(context), target);
        }
        if (selectedStrategy == ResourceSearchProfile.Strategy.CAVE) {
            if (caveEntrance == null
                    || !caveEntrance
                            .dimension()
                            .equals(context.level().dimension().identifier().toString())) {
                startupFailure = "observed cave entrance is unavailable in this dimension";
                session.interrupt();
            } else {
                int remainingExcavation = Math.max(
                        0,
                        session.snapshot().limits().excavationBlocks()
                                - session.snapshot().excavationBlocks());
                String fallbackRefusal = caveFallbackRefusal(context, caveEntrance.dimension(), remainingExcavation);
                if (!fallbackRefusal.isEmpty()) {
                    // A cave scan that can never hand over to the mining fallback would spend its whole budget and
                    // then fail without a usable outcome; refuse the leg up front with the concrete cause instead.
                    startupFailure = "cave search has no mining fallback: " + fallbackRefusal;
                    session.interrupt();
                } else {
                    Pos interior = caveEntrance.interior();
                    activeFrontier = new SearchPlanner.Frontier(
                            interior,
                            caveEntrance.approach(),
                            ResourceSearchProfile.Strategy.CAVE,
                            1,
                            Math.max(1, Math.round(distance(origin, interior) * 2)));
                    if (!resumed && !approveFrontier(context, origin, caveEntrance.dimension(), activeFrontier)) {
                        // The session refused the entrance (outside the radius or unaffordable): walking to it
                        // anyway would start a leg the budget was never meant to cover.
                        activeFrontier = null;
                        if (session.snapshot().phase() == SearchSession.Phase.RETURN) {
                            returnFailureReason =
                                    "the search budget cannot cover the approach to the observed cave entrance";
                            returning = true;
                            summary = diagnostic(returnFailureReason);
                            return;
                        } else {
                            startupFailure = "the observed cave entrance is outside the search radius";
                            session.interrupt();
                        }
                    } else {
                        journey = new ResourceJourney(
                                context,
                                caveEntrance.dimension(),
                                interior,
                                session,
                                context.ownerKnowledge().trails(),
                                expedition);
                    }
                }
            }
        } else if (selectedStrategy == ResourceSearchProfile.Strategy.MINE) {
            int remainingExcavation = Math.max(
                    0,
                    session.snapshot().limits().excavationBlocks()
                            - session.snapshot().excavationBlocks());
            if (remainingExcavation == 0) {
                startupFailure = "search excavation budget is already spent";
                session.interrupt();
            } else {
                Pos mineSite = baseMineApproach(context);
                if (mineSite != null && distance(current(context), mineSite) > 2) {
                    long estimate = Math.max(1L, Math.round(distance(origin, mineSite) * 2));
                    SearchPlanner.Frontier siteFrontier =
                            new SearchPlanner.Frontier(mineSite, mineSite, strategy(), 1, estimate);
                    if (!resumed && !approveFrontier(context, origin, originDimension, siteFrontier)) {
                        returnFailureReason = "the search budget cannot cover the walk to the base mine entrance";
                        returning = true;
                        summary = diagnostic(returnFailureReason);
                        return;
                    }
                    activeFrontier = siteFrontier;
                    journey = new ResourceJourney(
                            context,
                            originDimension,
                            mineSite,
                            session,
                            context.ownerKnowledge().trails(),
                            expedition);
                    summary = diagnostic("walking to the base mine entrance to dig there");
                    return;
                }
                if (!resumed
                        && !approveFrontier(
                                context, origin, originDimension, frontier(origin.x(), origin.y(), origin.z()), 0)) {
                    // A leg starting where the companion already stands is refused only when the session has no
                    // budget left: go home through the ordinary return path instead of excavating on credit.
                    returnFailureReason = "the search budget cannot cover the excavation leg";
                    returning = true;
                    summary = diagnostic(returnFailureReason);
                    return;
                }
                startMiningSearch(context, remainingExcavation);
            }
        }
        summary = diagnostic("searching for " + target.label() + " within " + radius + " blocks");
    }

    /**
     * Starts the bounded mining child for the whole target family: an ore and its deepslate variant are the same
     * find, and the parent's per-tick check accepts either, so the child must not dig for one arbitrary id.
     */
    private void startMiningSearch(TaskContext context, int remainingExcavation) {
        Set<String> blockIds =
                target instanceof TargetKind.BlockFamily family ? family.blockIds() : Set.of(target.label());
        Pos from = current(context);
        miningSearch = exploreTaskFactory.create(
                blockIds,
                true,
                profile.shallowStone()
                        ? from.y() - 8
                        : profile.targetY().orElse(context.level().getMinY() + 16),
                session.snapshot().limits().radius(),
                remainingExcavation,
                (int) Math.min(
                        Integer.MAX_VALUE,
                        session.snapshot().limits().ticks() - session.snapshot().spentTicks()));
        accountedExcavation = miningSearch.excavationBlocks();
        miningSearch.start(context);
    }
    /** Freezes the search at a safe point while the owner catches up; the summary says why. */
    public void holdForOwner(TaskContext context, String reason) {
        if (journey != null) {
            journey.stop(context);
            journey = null;
        }
        if (miningSearch != null) {
            stopMiningSearch(context);
        }
        context.companion().getNavigation().stop();
        activeFrontier = null;
        awaitingArrival = false;
        // The journey that would have carried the old frontier is gone, so the session must not stay in TRAVEL:
        // otherwise a resume cannot approve another frontier and the pause becomes permanent.
        session.abandonInterruptedLeg();
        waiting = true;
        summary = diagnostic(reason);
    }

    public void resumeAfterOwner() {
        waiting = false;
    }

    public boolean holding() {
        return waiting;
    }

    public TargetKind target() {
        return target;
    }

    @Override
    public List<WorkSet> debugWorkSets() {
        SearchSession.Snapshot snapshot = session.snapshot();
        List<WorkCell> cells = new ArrayList<>();
        Pos base = activeFrontier == null
                ? pendingFrontier == null ? snapshot.origin() : pendingFrontier.position()
                : activeFrontier.position();
        cells.add(new WorkCell(
                base.x(), base.y(), base.z(), DebugAction.USE, WorkStatus.NEXT, "Inspect " + target.label()));
        if (origin != null && (origin.x() != base.x() || origin.y() != base.y() || origin.z() != base.z())) {
            cells.add(new WorkCell(
                    origin.x(), origin.y(), origin.z(), DebugAction.USE, WorkStatus.DONE, "Search origin"));
        }
        return List.of(new WorkSet(
                "Search for " + target.label(),
                WorkKind.SECTORS,
                cells.size(),
                cells.size() - 1,
                1,
                0,
                0,
                false,
                cells));
    }
    /** Whether this search has already seen the target; persisted when an expedition walks home. */
    public boolean discovered() {
        return found;
    }

    @Override
    public TaskStatus tick(TaskContext context) {
        Pos position = current(context);
        if (!waiting) {
            double moved = distance(lastPosition, position);
            lastPosition = position;
            boolean budgetReturn = session.accountWork(logicalTick(context), position, moved, 0);
            return advance(context, position, budgetReturn);
        }
        return TaskStatus.RUNNING;
    }

    private TaskStatus advance(TaskContext context, Pos position, boolean budgetReturn) {
        if (budgetReturn && !returning && !found && returnFailureReason.isBlank()) {
            returnFailureReason = "search budget reached before finding confirmed evidence for " + target.label();
        }
        if (startupFailure != null) {
            return fail(context, startupFailure);
        }
        if (returning && journey == null) {
            // A resumed walk home that starts at the base has no leg to tick; finish it instead of waiting forever.
            if (distance(position, origin) <= 2) return finishReturn(context);
            journey = returnJourney(context);
            return TaskStatus.RUNNING;
        }
        if (!returning && awaitingArrival) {
            context.observations().scheduleSweep(context.companion(), logicalTick(context), target);
            if (targetFound(context)) {
                awaitingArrival = false;
            } else if (++arrivalWaitTicks <= ARRIVAL_WAIT_TICKS) {
                return TaskStatus.RUNNING;
            } else {
                awaitingArrival = false;
                Pos approach = pendingFrontier == null ? position : pendingFrontier.approach();
                context.ownerKnowledge()
                        .recordCoverage(
                                context.level().dimension().identifier().toString(),
                                approach,
                                profile.family(),
                                strategy(),
                                SearchCoverage.Outcome.INSPECTED,
                                logicalTick(context));
                activeFrontier = null;
                inspected++;
                session.advance(input(context, null, SearchSession.LegOutcome.ARRIVED, false, 0));
            }
        }
        if (!returning
                && selectedStrategy == ResourceSearchProfile.Strategy.SURFACE
                && journey == null
                && miningSearch == null
                && ++localWaitTicks <= LOCAL_INSPECT_TICKS) {
            context.observations().scheduleSweep(context.companion(), logicalTick(context), target);
            return TaskStatus.RUNNING;
        }
        // A target observed while walking home is a real find too: the return sweep passes the same blocks, and
        // discarding it would report a false "search-exhausted" over confirmed evidence. It ends the search the moment
        // it is confirmed, whether that happens on an outbound or a homeward leg.
        if (targetFound(context)) {
            awaitingArrival = false;
            found = true;
            if (miningSearch != null) stopMiningSearch(context);
            if (returning) {
                // Already heading home: keep the current return journey and finish at the origin.
                if (distance(position, origin) <= 2) return finishReturn(context);
                if (journey == null) journey = returnJourney(context);
                return TaskStatus.RUNNING;
            }
            session.advance(input(context, null, SearchSession.LegOutcome.NONE, true, 0));
            if (journey != null) {
                journey.stop(context);
                journey = null;
            }
            if (!expedition) return finishOnEvidence(context);
            returning = true;
            if (distance(position, origin) <= 2) return finishReturn(context);
            journey = returnJourney(context);
            return TaskStatus.RUNNING;
        }
        if (!returning && budgetReturn && journey != null) {
            journey.stop(context);
            journey = null;
            returning = true;
            if (distance(position, origin) <= 2) return finishReturn(context);
            journey = returnJourney(context);
            return TaskStatus.RUNNING;
        }
        if (!returning && budgetReturn && miningSearch != null) {
            stopMiningSearch(context);
            returning = true;
            summary = diagnostic("mining reserve reached; stopping excavation and returning");
            if (distance(position, origin) <= 2) return finishReturn(context);
            journey = returnJourney(context);
            return TaskStatus.RUNNING;
        }
        if (journey != null) {
            ResourceJourney.State travel = journey.tick(context);
            if (travel == ResourceJourney.State.BLOCKED || travel == ResourceJourney.State.CANCELLED) {
                journey.stop(context);
                journey = null;
                if (returning) {
                    session.interrupt();
                    return fail(
                            context,
                            "return route to " + origin.x() + " " + origin.y() + " " + origin.z()
                                    + " is blocked; cargo is kept and the chunk lease was released");
                }
                context.ownerKnowledge()
                        .recordCoverage(
                                context.level().dimension().identifier().toString(),
                                activeFrontier == null ? position : activeFrontier.approach(),
                                profile.family(),
                                strategy(),
                                SearchCoverage.Outcome.BLOCKED,
                                logicalTick(context));
                activeFrontier = null;
                session.advance(input(context, null, SearchSession.LegOutcome.BLOCKED, false, 0));
                summary = diagnostic("frontier blocked; selecting another observed route");
            } else if (travel == ResourceJourney.State.ARRIVED) {
                journey.stop(context);
                journey = null;
                if (returning) return finishReturn(context);
                if (selectedStrategy == ResourceSearchProfile.Strategy.CAVE) {
                    caveScanning = true;
                    caveScanTicks = 0;
                    summary = diagnostic("inspecting the observed cave passage by direct sight");
                    return TaskStatus.RUNNING;
                }
                if (selectedStrategy == ResourceSearchProfile.Strategy.SURFACE) {
                    awaitingArrival = true;
                    pendingFrontier = activeFrontier;
                    arrivalWaitTicks = 0;
                    context.observations().scheduleSweep(context.companion(), logicalTick(context), target);
                    summary = diagnostic("inspecting the reached surface viewpoint by direct sight");
                    return TaskStatus.RUNNING;
                }
                if (selectedStrategy == ResourceSearchProfile.Strategy.MINE) {
                    context.observations().scheduleSweep(context.companion(), logicalTick(context), target);
                    context.ownerKnowledge()
                            .recordCoverage(
                                    originDimension,
                                    activeFrontier == null ? position : activeFrontier.approach(),
                                    profile.family(),
                                    strategy(),
                                    SearchCoverage.Outcome.INSPECTED,
                                    logicalTick(context));
                    activeFrontier = null;
                    inspected++;
                    if (targetFound(context)) {
                        session.advance(input(context, null, SearchSession.LegOutcome.ARRIVED, true, 0));
                        if (!expedition) return finishOnEvidence(context);
                        returning = true;
                        if (distance(current(context), origin) <= 2) return finishReturn(context);
                        journey = returnJourney(context);
                        return TaskStatus.RUNNING;
                    }
                    session.advance(input(context, null, SearchSession.LegOutcome.ARRIVED, false, 0));
                    int remainingExcavation = Math.max(
                            0,
                            session.snapshot().limits().excavationBlocks()
                                    - session.snapshot().excavationBlocks());
                    if (remainingExcavation == 0) {
                        returnFailureReason = "search excavation budget is already spent";
                        returning = true;
                        summary = diagnostic(returnFailureReason);
                        if (distance(current(context), origin) <= 2) return finishReturn(context);
                        journey = returnJourney(context);
                        return TaskStatus.RUNNING;
                    }
                    startMiningSearch(context, remainingExcavation);
                    summary = diagnostic("digging for " + target.label() + " at the base mine");
                    return TaskStatus.RUNNING;
                }
                context.observations().scheduleSweep(context.companion(), logicalTick(context), target);
                context.ownerKnowledge()
                        .recordCoverage(
                                context.level().dimension().identifier().toString(),
                                activeFrontier == null ? position : activeFrontier.approach(),
                                profile.family(),
                                strategy(),
                                SearchCoverage.Outcome.INSPECTED,
                                logicalTick(context));
                activeFrontier = null;
                inspected++;
                if (targetFound(context)) found = true;
                session.advance(input(context, null, SearchSession.LegOutcome.ARRIVED, false, 0));
            } else return TaskStatus.RUNNING;
        }
        if (miningSearch != null) {
            TaskStatus miningStatus = miningSearch.tick(context);
            travelNeeds = miningSearch.travelMaterialNeeds(context);
            int excavation = miningSearch.excavationBlocks();
            int newlyExcavated = Math.max(0, excavation - accountedExcavation);
            accountedExcavation = excavation;
            boolean exhausted = session.accountWork(logicalTick(context), current(context), 0, newlyExcavated);
            if ((exhausted || miningStatus != TaskStatus.RUNNING) && targetFoundNow(context)) {
                found = true;
                stopMiningSearch(context);
                if (miningStatus != TaskStatus.RUNNING) {
                    session.advance(input(context, null, SearchSession.LegOutcome.ARRIVED, true, 0));
                }
                if (!expedition) return finishOnEvidence(context);
                returning = true;
                if (distance(current(context), origin) <= 2) return finishReturn(context);
                journey = returnJourney(context);
                return TaskStatus.RUNNING;
            }
            if (exhausted) {
                stopMiningSearch(context);
                returning = true;
                returnFailureReason = "mining budget reached; stopping excavation";
                summary = diagnostic(returnFailureReason + "; returning");
                if (distance(current(context), origin) <= 2) return finishReturn(context);
                journey = returnJourney(context);
                return TaskStatus.RUNNING;
            }
            if (miningStatus == TaskStatus.RUNNING) return TaskStatus.RUNNING;
            String legSummary = miningSearch.resultSummary();
            // The typed refusal is what lets a repeated blocked route stop the acquisition; the full debug status
            // carries coordinates and counts and must not travel with it.
            String legWhy = SearchFailureText.whyToken(miningSearch.debugStatus());
            stopMiningSearch(context);
            session.advance(input(context, null, SearchSession.LegOutcome.ARRIVED, false, 0));
            returnFailureReason = SearchFailureText.miningLeg(target.label(), legSummary, legWhy);
            if (!found) {
                summary = diagnostic(returnFailureReason);
                session.advance(input(context, null, SearchSession.LegOutcome.NONE, false, 0));
                session.advance(input(context, null, SearchSession.LegOutcome.NONE, false, 0));
                session.advance(input(context, null, SearchSession.LegOutcome.NONE, false, 0));
                if (distance(position, origin) <= 2) return fail(context, summary);
                returning = true;
                journey = returnJourney(context);
                return TaskStatus.RUNNING;
            }
            if (!expedition) return finishOnEvidence(context);
            returning = true;
            if (distance(position, origin) <= 2) return finishReturn(context);
            journey = returnJourney(context);
            return TaskStatus.RUNNING;
        }
        if (!returning && (budgetReturn || found || session.snapshot().phase() == SearchSession.Phase.RETURN)) {
            returning = true;
            if (distance(current(context), origin) <= 2) return finishReturn(context);
            journey = returnJourney(context);
            return TaskStatus.RUNNING;
        }
        if (returning) return TaskStatus.RUNNING;
        if (caveScanning) {
            caveScanTicks++;
            context.observations().scheduleSweep(context.companion(), logicalTick(context), target);
            if (caveScanTicks < 240 && !budgetReturn) return TaskStatus.RUNNING;
            caveScanning = false;
            String dimension = context.level().dimension().identifier().toString();
            context.ownerKnowledge()
                    .recordCoverage(
                            dimension,
                            activeFrontier == null ? position : activeFrontier.approach(),
                            profile.family(),
                            strategy(),
                            SearchCoverage.Outcome.INSPECTED,
                            logicalTick(context));
            activeFrontier = null;
            inspected++;
            // One leg is one observation: three advances skipped the inspect/evaluate phases the session expects,
            // which could mark a search FAILED with NO_FRONTIER at the origin before the mining fallback ran.
            session.advance(input(context, null, SearchSession.LegOutcome.NONE, false, 0));
            int remainingExcavation = Math.max(
                    0,
                    session.snapshot().limits().excavationBlocks()
                            - session.snapshot().excavationBlocks());
            String fallbackRefusal = caveFallbackRefusal(context, dimension, remainingExcavation);
            if (fallbackRefusal.isEmpty()) {
                activeStrategy = ResourceSearchProfile.Strategy.MINE;
                startMiningSearch(context, remainingExcavation);
                summary = diagnostic("cave inspection ended without confirmed evidence; switching to a mining leg");
                return TaskStatus.RUNNING;
            }
            returning = true;
            returnFailureReason = "cave inspection ended without confirmed evidence for " + target.label()
                    + " after " + caveScanTicks + " scan ticks at " + inspected + " inspected viewpoint"
                    + (inspected == 1 ? "" : "s") + "; no mining fallback: " + fallbackRefusal;
            summary = diagnostic(returnFailureReason + "; returning to origin");
            if (distance(position, origin) <= 2) return finishReturn(context);
            journey = returnJourney(context);
            return TaskStatus.RUNNING;
        }
        if (session.snapshot().phase() == SearchSession.Phase.INSPECT) {
            session.advance(input(context, null, SearchSession.LegOutcome.NONE, false, 0));
        }
        if (session.snapshot().phase() == SearchSession.Phase.EVALUATE) {
            if (targetFound(context)) found = true;
            session.advance(input(context, null, SearchSession.LegOutcome.NONE, false, 0));
            if (found) return TaskStatus.RUNNING;
        }
        if (journey == null) {
            ResourceSearchProfile.Strategy strategy = strategy();
            if (strategy != ResourceSearchProfile.Strategy.SURFACE) {
                session.interrupt();
                return fail(
                        context,
                        "no observed entrance or safe local route for "
                                + strategy.name().toLowerCase(Locale.ROOT));
            }
            long now = logicalTick(context);
            SearchPlanner.Request request = plannerRequest(context, now);
            List<SearchPlanner.Ranked> ranked = planner.rank(request);
            if (ranked.isEmpty()) {
                summary = diagnostic("no unvisited local frontier remains after " + inspected + " viewpoints");
                session.advance(input(context, null, SearchSession.LegOutcome.NONE, false, 0));
                if (distance(current(context), origin) <= 2) return fail(context, summary);
                returning = true;
                journey = returnJourney(context);
                return TaskStatus.RUNNING;
            }
            String dimension = context.level().dimension().identifier().toString();
            SearchPlanner.Ranked approved = null;
            for (SearchPlanner.Ranked candidate : ranked) {
                if (approveFrontier(context, position, dimension, candidate.frontier())) {
                    approved = candidate;
                    break;
                }
                if (session.snapshot().phase() == SearchSession.Phase.RETURN) {
                    // The session chose home over this leg; every later candidate is heavier, so none can win.
                    break;
                }
            }
            if (approved == null) {
                if (session.snapshot().phase() == SearchSession.Phase.RETURN) {
                    if (returnFailureReason.isBlank()) {
                        returnFailureReason = "the search budget cannot cover another leg within the radius";
                    }
                    returning = true;
                    summary = diagnostic(returnFailureReason + "; returning");
                    if (distance(current(context), origin) <= 2) return finishReturn(context);
                    journey = returnJourney(context);
                    return TaskStatus.RUNNING;
                }
                summary = diagnostic(
                        "no local frontier inside the search radius remains after " + inspected + " viewpoints");
                session.advance(input(context, null, SearchSession.LegOutcome.NONE, false, 0));
                if (distance(current(context), origin) <= 2) return fail(context, summary);
                returning = true;
                journey = returnJourney(context);
                return TaskStatus.RUNNING;
            }
            SearchPlanner.Frontier frontier = approved.frontier();
            explainChoice(context, approved, ranked, now);
            activeFrontier = frontier;
            journey = new ResourceJourney(
                    context,
                    dimension,
                    frontier.position(),
                    session,
                    context.ownerKnowledge().trails(),
                    expedition);
        }
        return TaskStatus.RUNNING;
    }

    /**
     * Asks the session to approve one outbound frontier and starts nothing by itself: true only when the returned
     * decision names that frontier. A refusal leaves the session in its own next phase, so the caller decides
     * whether to try a nearer candidate or go home.
     */
    private boolean approveFrontier(
            TaskContext context, Pos position, String dimension, SearchPlanner.Frontier frontier) {
        return approveFrontier(context, position, dimension, frontier, frontier.estimatedTravelTicks());
    }

    private boolean approveFrontier(
            TaskContext context, Pos position, String dimension, SearchPlanner.Frontier frontier, long returnEstimate) {
        SearchSession.Decision decision = session.advance(new SearchSession.Input(
                logicalTick(context),
                dimension,
                position,
                true,
                false,
                SearchSession.LegOutcome.NONE,
                frontier,
                0,
                0,
                0,
                returnEstimate));
        return decision.frontier().isPresent();
    }

    /**
     * Why a cave inspection cannot hand over to the mining fallback, or empty when it can. The cause is kept concrete
     * so a refused cave leg names the missing pickaxe or strategy instead of only reporting an exhausted scan.
     */
    private String caveFallbackRefusal(TaskContext context, String dimension, int remainingExcavation) {
        if (!(target instanceof TargetKind.BlockFamily family)) {
            return "only block-family targets have a mining fallback";
        }
        if (exploreTaskFactory == ExploreTaskFactory.UNAVAILABLE) {
            return "no mining fallback task is available";
        }
        if (remainingExcavation <= 0) {
            return "excavation budget is spent";
        }
        if (session.snapshot().limits().ticks() <= session.snapshot().spentTicks()) {
            return "tick budget is spent";
        }
        if (!profile.allows(dimension, ResourceSearchProfile.Strategy.MINE)) {
            return "mining strategy is not allowed for " + target.label();
        }
        ExpeditionKitPolicy.Stage stage =
                profile.shallowStone() ? ExpeditionKitPolicy.Stage.MINE_SHALLOW : ExpeditionKitPolicy.Stage.MINE_DEEP;
        String problem = ExpeditionKitPolicy.pickaxeProblem(
                stage, new ExpeditionKit(context.companion(), family.blockIds()).facts(expedition));
        return problem == null ? "" : problem;
    }

    private SearchPlanner.Request plannerRequest(TaskContext context, long now) {
        long remaining = Math.max(
                0, session.snapshot().limits().ticks() - session.snapshot().spentTicks());
        SearchHint live = hint;
        var owner = context.companion().ownerUuid();
        if (owner != null) {
            live = context.searchHints().get(owner, now).orElse(null);
        }
        return new SearchPlanner.Request(
                context.level().dimension().identifier().toString(),
                origin,
                frontiers(context),
                profile,
                context.ownerKnowledge().searchCoverage(),
                remaining,
                now,
                heading(),
                Optional.ofNullable(live).filter(value -> !value.expired(now)));
    }

    private void explainChoice(
            TaskContext context, SearchPlanner.Ranked chosen, List<SearchPlanner.Ranked> ranked, long now) {
        SearchHint live = hint;
        var owner = context.companion().ownerUuid();
        if (owner != null) {
            live = context.searchHints().get(owner, now).orElse(null);
        }
        if (!hintLogged && live != null && !live.expired(now)) {
            context.debug("search hint: " + live.describe(now));
            hintLogged = true;
        }
        StringBuilder line = new StringBuilder("search chose ").append(describe(chosen));
        int rejected = 0;
        for (SearchPlanner.Ranked candidate : ranked) {
            if (candidate == chosen || rejected >= 3) continue;
            line.append("; rejected ").append(describe(candidate));
            rejected++;
        }
        context.debug(line.toString());
    }

    private static String describe(SearchPlanner.Ranked ranked) {
        var frontier = ranked.frontier();
        var terrain = frontier.terrain();
        return frontier.approach().x() + " " + frontier.approach().z() + " (score "
                + String.format(Locale.ROOT, "%.1f", ranked.score())
                + (terrain.biomeTransition() ? ", biome edge" : "")
                + (terrain.onTrail() ? ", known trail" : "")
                + (terrain.waterFraction() > 0 ? ", water " + Math.round(terrain.waterFraction() * 100) + "%" : "")
                + (terrain.hazardFraction() > 0 ? ", hazard " + Math.round(terrain.hazardFraction() * 100) + "%" : "")
                + ")";
    }

    /**
     * A local search ends where the target was seen: the caller walks to it from here, and a trip back to the
     * start would only make it cross the same ground twice. Expeditions still return, to release their chunks.
     */
    private TaskStatus finishOnEvidence(TaskContext context) {
        journey = null;
        travelNeeds = java.util.Map.of();
        safeReturnRoute = List.of();
        returnSupports = 0;
        found = true;
        recordStats(context, true);
        // The summary describes the search that actually finished, so it is built before the session is marked
        // interrupted; otherwise a successful find reads as an interrupted search in the task event and the log.
        summary = diagnostic("found " + target.label() + " by confirmed evidence after " + inspected + " viewpoints");
        session.interrupt();
        return TaskStatus.SUCCESS;
    }

    private TaskStatus finishReturn(TaskContext context) {
        journey = null;
        travelNeeds = java.util.Map.of();
        safeReturnRoute = List.of();
        returnSupports = 0;
        if (found) {
            session.advance(input(context, null, SearchSession.LegOutcome.NONE, false, 0));
            recordStats(context, true);
            summary = diagnostic("found " + target.label() + " by confirmed evidence after " + inspected
                    + " viewpoints; returned to origin");
            return TaskStatus.SUCCESS;
        }
        recordStats(context, false);
        String reason = returnFailureReason.isBlank()
                ? "no confirmed evidence for " + target.label() + " after " + inspected + " viewpoints"
                : returnFailureReason;
        summary = diagnostic("why=search-exhausted " + reason + "; returned to origin");
        return TaskStatus.FAILED;
    }

    private TaskStatus fail(TaskContext context, String reason) {
        travelNeeds = java.util.Map.of();
        safeReturnRoute = List.of();
        returnSupports = 0;
        // A failed search is terminal: without this the session stayed open, so the task kept offering a checkpoint
        // for a search that was over and the ledger never pruned the row.
        session.interrupt();
        recordStats(context, false);
        summary = reason.startsWith("phase=") ? reason : diagnostic(reason);
        return TaskStatus.FAILED;
    }

    private void recordStats(TaskContext context, boolean discovered) {
        if (statsRecorded) return;
        statsRecorded = true;
        var owner = context.companion().ownerUuid();
        if (owner == null) return;
        var snapshot = session.snapshot();
        var stats = context.ownerKnowledge().searchLedger().stats();
        stats.record(
                target.coverageKey(),
                discovered,
                Math.max(0, snapshot.spentTravelBlocks() - startTravel),
                Math.max(0, snapshot.spentTicks() - startTicks),
                Math.max(0, snapshot.excavationBlocks() - startExcavation));
        String statsLine = stats.summary();
        if (!statsLine.isEmpty() && summary.length() + statsLine.length() < 580) {
            summary = summary + "; " + statsLine;
        }
    }

    private boolean targetFound(TaskContext context) {
        long tick = logicalTick(context);
        if (tick == foundCheckedTick) return foundCached;
        foundCheckedTick = tick;
        foundCached = SearchTargets.found(context, target, effectiveRadius());
        return foundCached;
    }

    /** Rechecks after the mining child publishes evidence, even when the ordinary per-tick query already ran. */
    private boolean targetFoundNow(TaskContext context) {
        foundCheckedTick = logicalTick(context);
        foundCached = SearchTargets.found(context, target, effectiveRadius());
        return foundCached;
    }

    /** The live session radius: an escort cap or a reload can shrink it after this driver was built. */
    private int effectiveRadius() {
        return Math.min(radius, session.snapshot().limits().radius());
    }

    private List<SearchPlanner.Frontier> frontiers(TaskContext context) {
        List<SearchPlanner.Frontier> result = new ArrayList<>();
        var trails = context.ownerKnowledge().trails();
        // Eight headings per ring (cardinals first, then diagonals), so the diagonals between two cardinal search
        // points are sampled too instead of leaving a visible tree on a diagonal unvisited.
        for (Pos offset : FrontierRing.points(effectiveRadius())) {
            result.add(frontier(context, trails, origin.x() + offset.x(), origin.y(), origin.z() + offset.z()));
        }
        return result;
    }

    private SearchPlanner.Frontier frontier(
            TaskContext context, dev.friendai.features.knowledge.travel.TrailGraph trails, int x, int y, int z) {
        // The frontier starts at the origin's height, which is only the walking surface directly under the body.
        Pos point = SearchFrontierFacts.ground(context.companion(), new Pos(x, y, z));
        var terrain = SearchFrontierFacts.sample(context.companion(), origin, point, trails);
        // A recorded trail route is the real walked distance; without one the straight-line estimate stands in.
        double oneWay = trails == null
                ? distance(origin, point)
                : trails.routeLength(context.level().dimension().identifier().toString(), origin, point)
                        .orElse(distance(origin, point));
        return new SearchPlanner.Frontier(point, point, strategy(), 1, Math.max(1, Math.round(oneWay * 2)), terrain);
    }

    /** A frontier at the companion's own position, used only for the initial mining leg. */
    private SearchPlanner.Frontier frontier(int x, int y, int z) {
        Pos point = new Pos(x, y, z);
        return new SearchPlanner.Frontier(
                point, point, strategy(), 1, Math.max(1, Math.round(distance(origin, point) * 2)));
    }

    private ResourceSearchProfile.Strategy strategy() {
        return activeStrategy;
    }

    private SearchPlanner.Heading heading() {
        if (requestedHeading == null || requestedHeading.isBlank()) return SearchPlanner.Heading.NORTH;
        try {
            return SearchPlanner.Heading.valueOf(requestedHeading.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return SearchPlanner.Heading.NORTH;
        }
    }

    private String diagnostic(String reason) {
        SearchSession.Snapshot snapshot = session.snapshot();
        long remainingTicks = Math.max(0, snapshot.limits().ticks() - snapshot.spentTicks());
        double remainingTravel = Math.max(0, snapshot.limits().travelBlocks() - snapshot.spentTravelBlocks());
        int remainingExcavation = Math.max(0, snapshot.limits().excavationBlocks() - snapshot.excavationBlocks());
        String value = "phase=" + snapshot.phase().name().toLowerCase(Locale.ROOT)
                + "; strategy=" + strategy().name().toLowerCase(Locale.ROOT)
                + "; radius=" + effectiveRadius() + " blocks; viewpoints=" + inspected
                + "; time=" + snapshot.spentTicks() + "/" + snapshot.limits().ticks()
                + " ticks (" + remainingTicks + " left); travel="
                + Math.round(snapshot.spentTravelBlocks()) + "/"
                + Math.round(snapshot.limits().travelBlocks())
                + " blocks (" + Math.round(remainingTravel) + " left); excavation="
                + snapshot.excavationBlocks() + "/" + snapshot.limits().excavationBlocks()
                + " blocks (" + remainingExcavation + " left); "
                + (recoveryNote.isEmpty() ? "" : recoveryNote + "; ") + reason;
        return value.length() <= 600 ? value : value.substring(0, 597) + "...";
    }

    private SearchSession.Input input(
            TaskContext context,
            SearchPlanner.Frontier frontier,
            SearchSession.LegOutcome outcome,
            boolean discovered,
            long returnEstimate) {
        return new SearchSession.Input(
                logicalTick(context),
                context.level().dimension().identifier().toString(),
                current(context),
                true,
                discovered,
                outcome,
                frontier,
                0,
                0,
                0,
                returnEstimate);
    }

    @Override
    public void stop(TaskContext context) {
        if (journey != null) journey.stop(context);
        if (miningSearch != null) stopMiningSearch(context);
        travelNeeds = java.util.Map.of();
        safeReturnRoute = List.of();
        returnSupports = 0;
    }

    @Override
    public dev.friendai.task.Task cleanupAfterCancel(TaskContext context) {
        return journey == null ? null : journey.cleanupAfterCancel();
    }

    private void stopMiningSearch(TaskContext context) {
        if (miningSearch == null) return;
        safeReturnRoute = miningSearch.returnRoute();
        travelNeeds = miningSearch.travelMaterialNeeds(context);
        returnSupports =
                travelNeeds.values().stream().mapToInt(Integer::intValue).sum();
        miningSearch.stop(context);
        miningSearch = null;
    }

    private ResourceJourney returnJourney(TaskContext context) {
        boolean routeEndsAtCurrent = !safeReturnRoute.isEmpty()
                && distance(current(context), safeReturnRoute.get(safeReturnRoute.size() - 1)) <= 1.5;
        List<Pos> route = routeEndsAtCurrent ? safeReturnRoute : List.of();
        int supports = route.isEmpty() ? 0 : returnSupports;
        return new ResourceJourney(
                context,
                originDimension,
                origin,
                session,
                context.ownerKnowledge().trails(),
                expedition,
                route,
                supports);
    }

    @Override
    public String describe() {
        return "searching for " + target.label();
    }

    @Override
    public String resultSummary() {
        String base = summary;
        if (strategy() != null && strategy() != ResourceSearchProfile.Strategy.AUTO && !base.contains("strategy ")) {
            base = base + " (strategy " + strategy().name().toLowerCase(Locale.ROOT) + ")";
        }
        if (historicalEvidence.isBlank()) return base;
        String suffix = "; " + historicalEvidence;
        if (base.length() + suffix.length() <= 600) return base + suffix;
        int keep = Math.max(0, 600 - suffix.length());
        return base.substring(0, Math.min(base.length(), keep)) + suffix;
    }

    private String historicalEvidence(TaskContext context) {
        if (!(target instanceof TargetKind.BlockFamily family)
                || context.companion().ownerUuid() == null) return "";
        ResourceQuery.Request request =
                new ResourceQuery.Request(family.blockIds(), originDimension, origin, radius, 3, true);
        return ResourceKnowledgeText.summary(
                ResourceQuery.find(context.ownerKnowledge(), request, logicalTick(context)), 240);
    }

    /**
     * Where an autonomous underground search starts digging: the mine entrance of the base the companion stands in,
     * when that base reserves a mine. Owner orders and companions outside any base dig where they are.
     */
    private static Pos baseMineApproach(TaskContext context) {
        if (!context.autonomous()) return null;
        var companion = context.companion();
        if (companion.ownerUuid() == null) return null;
        String dimension = context.level().dimension().identifier().toString();
        return context.placeService()
                .book(companion)
                .baseMineApproach(dimension, current(context))
                .orElse(null);
    }

    private static Pos current(TaskContext context) {
        var p = context.companion().blockPosition();
        return new Pos(p.getX(), p.getY(), p.getZ());
    }

    private static long logicalTick(TaskContext context) {
        return context.level().getServer().overworld().getGameTime();
    }

    private static double distance(Pos a, Pos b) {
        double dx = a.x() - (double) b.x(), dy = a.y() - (double) b.y(), dz = a.z() - (double) b.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
