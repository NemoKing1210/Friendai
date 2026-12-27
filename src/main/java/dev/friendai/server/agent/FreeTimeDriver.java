package dev.friendai.server.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.friendai.FriendaiMod;
import dev.friendai.agent.autonomy.AutonomousWork;
import dev.friendai.agent.autonomy.AutonomyBounds;
import dev.friendai.agent.autonomy.AutonomyFacts;
import dev.friendai.agent.autonomy.AwaySummary;
import dev.friendai.agent.autonomy.DevelopmentPlan;
import dev.friendai.agent.autonomy.Executor;
import dev.friendai.agent.autonomy.FreeTime;
import dev.friendai.agent.autonomy.FreeTimeLogEvents;
import dev.friendai.agent.autonomy.FreeTimePriority;
import dev.friendai.agent.autonomy.FreeTimeService;
import dev.friendai.agent.autonomy.FreeTimeSettings;
import dev.friendai.agent.autonomy.FreeTimeStatus;
import dev.friendai.agent.autonomy.FreeTimeText;
import dev.friendai.agent.autonomy.IdleStartPolicy;
import dev.friendai.agent.autonomy.IdleWatchdog;
import dev.friendai.agent.autonomy.Need;
import dev.friendai.agent.autonomy.NeedKind;
import dev.friendai.agent.autonomy.NeedsAssessor;
import dev.friendai.agent.autonomy.PlanAdmission;
import dev.friendai.agent.autonomy.ProgressionLadder;
import dev.friendai.agent.autonomy.ReflexPlans;
import dev.friendai.agent.autonomy.ReflexStep;
import dev.friendai.agent.autonomy.Shift;
import dev.friendai.agent.autonomy.ShiftBudget;
import dev.friendai.agent.autonomy.ShiftInputs;
import dev.friendai.agent.autonomy.ShiftOutcome;
import dev.friendai.agent.autonomy.ShiftPolicy;
import dev.friendai.agent.autonomy.ShiftStopWhen;
import dev.friendai.agent.autonomy.SpendingFloors;
import dev.friendai.agent.autonomy.WishPlans;
import dev.friendai.agent.autonomy.WorkConflict;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.agent.plan.PlannerScope;
import dev.friendai.agent.route.PlannerMode;
import dev.friendai.agent.route.PlanningPolicy;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.turn.AgentSettings.Initiative;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.PlanStatus;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.cooking.minecraft.FuelPolicy;
import dev.friendai.features.crafting.CraftPlan;
import dev.friendai.features.crafting.CraftPlanner;
import dev.friendai.features.crafting.Station;
import dev.friendai.features.crafting.minecraft.RecipeIndex;
import dev.friendai.features.crafting.minecraft.Stations;
import dev.friendai.features.places.minecraft.PlaceService;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.foundation.places.PlaceProtection;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.infrastructure.persistence.places.PlaceStore;
import dev.friendai.server.configuration.ServerSettings;
import dev.friendai.server.execution.tools.QueueTools;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/**
 * Runs free time on the server thread: starts it after an idle spell, queues reflexes and fallbacks, keeps the
 * shift in step with its queue plan, and ends it on stop. Ticked once a second from {@link CompanionSessions}.
 */
public final class FreeTimeDriver {
    /** Tools free time never uses, whatever the director or a template asks for. */
    public static final Set<String> DENIED = Set.of(
            "attack_player",
            "trust_player",
            "untrust_player",
            "forget",
            "set_name",
            "allow_food",
            "forbid_food",
            "reset_food_rule",
            "set_combat_settings",
            "set_goal",
            "update_goal",
            "finish_goal",
            "start_free_time",
            "end_free_time",
            "choose_activity",
            "follow_player",
            "execute_command",
            "give_items",
            "drop_items");
    /** About one night: how long a shelter reflex stays home. */
    static final int SHELTER_MINUTES = 8;

    private static final Pattern PLAN_ID = Pattern.compile("plan #(\\d+)");
    /** Every free-time plan's goal starts with this, so a reused plan id is never mistaken for one. */
    public static final String PLAN_PREFIX = AutonomousWork.PLAN_PREFIX;

    /** How long a director turn may take to start thinking before the request counts as unanswered. */
    static final long CHOICE_GRACE_MILLIS = 3_000;

    private final MinecraftServer server;
    private final CompanionSessions brains;
    private final Supplier<ServerConfig> config;
    private final Supplier<ServerSettings> settings;
    private final FreeTimeService freeTimeService;
    /** Live goal boards: an asynchronous shift answer must see the owner's current goal, not a stale tick flag. */
    private final dev.friendai.agent.goal.GoalService goals;

    private final PlaceStore places;
    private final PlaceService placeService;
    private final Map<String, TaskToolDefinition> taskTools;
    private final Map<String, TaskToolDefinition> planTools;
    private final ShiftReporter reporter;
    private final ReflexQueue reflexQueue;
    private final ShiftPlanRequester planRequester;
    /** The lookahead adapter sharing this driver's facts, queue admission and boundary hooks. */
    private LookaheadDriver lookahead;

    void setLookahead(LookaheadDriver lookahead) {
        this.lookahead = lookahead;
    }

    LookaheadDriver lookahead() {
        return lookahead;
    }

    private record BodyKey(UUID owner, CompanionId companion) {}

    private final Map<BodyKey, Long> awaitingSince = new HashMap<>();
    /** Each companion's in-flight planner request; the request itself owns the cancellation flag. */
    private final Map<BodyKey, ShiftPlanRequester.Request> planRequests = new HashMap<>();
    /** Bumped whenever one companion's pending planner reply stops being welcome. */
    private final Map<BodyKey, Integer> planEpoch = new HashMap<>();

    private final AutonomyFactsBuilder facts = new AutonomyFactsBuilder();
    /** Owner-wide place probe shared by siblings deciding in the same idle pass. */
    private record CachedCrewFacts(DevelopmentFactsBuilder.CrewFacts facts, long atMillis) {}

    private final Map<UUID, CachedCrewFacts> crewFacts = new HashMap<>();
    /** Each body keeps its own director allowance and backoff: one sibling's spent hour never silences another. */
    private final Map<BodyKey, ShiftBudget> budgets = new HashMap<>();
    /** A hunger cooldown observed without food, per body; another sibling's food never clears it. */
    private final Map<BodyKey, Long> hungerBlockedWithoutFood = new HashMap<>();

    /** An owner-wide event (return, free-time command): the quiet spell reaches every body. */
    private final Map<UUID, Long> ownerWideActivity = new HashMap<>();

    /** A line addressed to one body: its quiet spell is its own, and a sibling is not delayed by it. */
    private final Map<BodyKey, Long> bodyActivity = new HashMap<>();
    /** Whether each body ran a movement order on the previous tick, to notice when one ends. */
    private final Map<BodyKey, Boolean> wasMovementOrder = new HashMap<>();

    private final Map<UUID, Boolean> wasOnline = new HashMap<>();
    private final Set<UUID> seenOnline = new java.util.HashSet<>();
    /** The last decision per owner, for the status line; in memory only, it is not work state. */
    private final Map<UUID, String> lastDecision = new HashMap<>();
    /** Bounded attempts at one autonomous development objective signature, keyed by owner. */
    private record DevelopmentObjectiveAttempt(String key, int attempts) {}

    private final Map<UUID, DevelopmentObjectiveAttempt> developmentObjectiveAttempts = new HashMap<>();
    /** How many explicit approved placements one generated milestone objective may carry. */
    private static final int MAX_DEVELOPMENT_PLACEMENTS = 6;
    /** How many times one milestone signature may start an autonomous objective before waiting for a change. */
    private static final int MAX_DEVELOPMENT_ATTEMPTS = 3;
    /** Per-body waiting intervals for diagnostics: reason, opening wall time, last bounded sample time. */
    private record WaitState(String reason, long sinceMillis, long lastSampleMillis) {}

    private static final long WAIT_SAMPLE_MILLIS = 60_000L;
    private final Map<BodyKey, WaitState> waitStates = new HashMap<>();
    /** Milestones parked by a failed attempt, each with the relevant facts that were true when it failed. */
    private final Map<BodyKey, Map<String, String>> developmentBlockers = new HashMap<>();
    /** Free-time plans cancelled on purpose; their end event is swallowed once. */
    private record ReleasedPlan(CompanionId companion, long plan) {
        static ReleasedPlan of(CompanionEntity companion, long plan) {
            return new ReleasedPlan(companion.companionId().orElseThrow(), plan);
        }
    }

    private final Set<ReleasedPlan> released = new java.util.HashSet<>();

    FreeTimeDriver(
            MinecraftServer server,
            CompanionSessions brains,
            Supplier<ServerConfig> config,
            Supplier<ServerSettings> settings,
            FreeTimeService freeTimeService,
            dev.friendai.agent.goal.GoalService goals,
            PlaceStore places,
            PlaceService placeService,
            Map<String, TaskToolDefinition> taskTools,
            Map<String, TaskToolDefinition> planTools) {
        this.server = server;
        this.brains = brains;
        this.config = config;
        this.settings = settings;
        this.freeTimeService = freeTimeService;
        this.goals = goals;
        this.places = places;
        this.placeService = placeService;
        this.taskTools = taskTools;
        this.planTools = planTools;
        this.reporter = new ShiftReporter(server, freeTimeService, brains);
        this.reflexQueue = new ReflexQueue(
                new ReflexQueue.Host() {
                    @Override
                    public Optional<String> refusalToStart(
                            CompanionEntity companion, boolean ownerGoalActive, List<ReflexStep> steps) {
                        return FreeTimeDriver.this.refusalToStart(companion, ownerGoalActive, steps);
                    }

                    @Override
                    public FreeTimeQueueResult queue(
                            UUID owner,
                            CompanionEntity companion,
                            String goal,
                            List<ReflexStep> steps,
                            int minutes,
                            Map<String, TaskToolDefinition> tools,
                            Runnable recordStart) {
                        // The driver's own queue, not this host method again: an unqualified call here binds to the
                        // override and recurses until the stack ends.
                        return FreeTimeDriver.this.queue(owner, companion, goal, steps, minutes, tools, recordStart);
                    }

                    @Override
                    public void factsInvalidated(UUID owner) {
                        invalidateOwnerFacts(owner);
                    }
                },
                freeTimeService,
                brains,
                taskTools,
                (companion, need, steps) -> FreeTimePlanGate.reviewSteps(config.get(), companion, need, steps));
        this.planRequester = new ShiftPlanRequester(
                brains,
                freeTimeService,
                reporter,
                facts,
                placeService,
                (owner, body) -> planEpoch.getOrDefault(new BodyKey(owner, body), 0),
                new ShiftPlanRequester.PendingRequests() {
                    @Override
                    public ShiftPlanRequester.Request begin(UUID owner, CompanionId companion) {
                        ShiftPlanRequester.Request request = new ShiftPlanRequester.Request();
                        ShiftPlanRequester.Request previous = planRequests.put(new BodyKey(owner, companion), request);
                        if (previous != null) {
                            previous.cancel();
                        }
                        return request;
                    }

                    @Override
                    public void release(UUID owner, CompanionId companion, ShiftPlanRequester.Request request) {
                        planRequests.remove(new BodyKey(owner, companion), request);
                    }
                },
                new ShiftPlanRequester.Liveness() {
                    @Override
                    public boolean acceptingWork() {
                        return brains.acceptingWork();
                    }

                    @Override
                    public boolean isCurrent(UUID owner, CompanionEntity companion) {
                        return companion
                                        .companionId()
                                        .flatMap(CompanionManager.get(server)::findById)
                                        .orElse(null)
                                == companion;
                    }

                    @Override
                    public PlanAdmission.Admission admitsWork(UUID owner, CompanionEntity companion) {
                        ServerConfig cfg = config.get();
                        return PlanAdmission.admit(
                                service().state(owner),
                                cfg.freeTime.toSettings(),
                                Initiative.parse(cfg.agent.initiative),
                                companion.owner().isPresent());
                    }
                },
                this::budget,
                taskTools,
                planTools,
                new ShiftPlanRequester.Refusal() {
                    @Override
                    public Optional<String> check(
                            CompanionEntity companion, boolean ownerGoalActive, List<ReflexStep> steps) {
                        return refusalToStart(companion, ownerGoalActive, steps);
                    }

                    @Override
                    public Optional<String> queued(CompanionEntity companion) {
                        return companion.executionCoordinator().autonomousWorkQueued()
                                ? Optional.of("the queue already holds this work")
                                : Optional.empty();
                    }
                },
                (companion, shift, steps) -> FreeTimePlanGate.review(config.get(), companion, shift, steps),
                (owner, companion, need, nowMillis) -> coolDownNeed(
                        owner,
                        companion.companionId().orElse(null),
                        need,
                        facts.build(companion, owner, nowMillis, placeService),
                        ShiftOutcome.retryAt(nowMillis, config.get().freeTime.toSettings())),
                new ShiftPlanRequester.Queuer() {
                    @Override
                    public FreeTimeQueueResult queueJson(
                            UUID owner,
                            CompanionEntity companion,
                            String goal,
                            JsonArray steps,
                            int minutes,
                            Map<String, TaskToolDefinition> tools,
                            Runnable recordStart) {
                        return queue(owner, companion, goal, steps, minutes, tools, recordStart);
                    }

                    @Override
                    public FreeTimeQueueResult queueSteps(
                            UUID owner,
                            CompanionEntity companion,
                            String goal,
                            List<ReflexStep> steps,
                            int minutes,
                            Map<String, TaskToolDefinition> tools,
                            Runnable recordStart) {
                        return queue(owner, companion, goal, steps, minutes, tools, recordStart);
                    }
                },
                new PlanningPolicy(),
                () -> PlannerMode.parse(config.get().agent.plannerMode),
                new ShiftPlanRequester.Fallbacks() {
                    @Override
                    public Optional<List<ReflexStep>> forNeed(Shift shift, AutonomyFacts facts) {
                        return ReflexPlans.fallback(shift.need(), facts);
                    }

                    @Override
                    public Optional<List<ReflexStep>> forWish(Shift shift, AutonomyFacts facts) {
                        return wishPlan(shift, facts);
                    }

                    @Override
                    public String wishRefusal(Shift shift) {
                        return FreeTimeDriver.this.wishRefusal(shift);
                    }
                },
                this::finishShift);
    }

    /** Free time is switched off on this server ({@code freeTime.enabled} or a passive {@code agent.initiative}). */
    public boolean disabled() {
        ServerConfig cfg = config.get();
        return !cfg.freeTime.enabled || Initiative.parse(cfg.agent.initiative) == Initiative.PASSIVE;
    }

    private FreeTimeService service() {
        return freeTimeService;
    }

    public ShiftBudget budget(UUID owner, CompanionId companion) {
        return budgets.computeIfAbsent(new BodyKey(owner, companion), key -> new ShiftBudget());
    }

    /** The owner spoke or gave an order: new shifts wait for a quiet spell, and a spent backoff may try again. */
    public void ownerActivity(UUID owner, long nowMillis) {
        ownerActivity(owner, null, nowMillis);
    }

    /**
     * The owner spoke to one companion: only that companion's quiet spell, spent backoff and pending activity choice
     * are touched. A line to a sibling leaves the addressed companion's choice intact and does not delay the other
     * bodies. An owner-wide event still reaches every body.
     *
     * @param addressed the companion the line reached, or null for an owner-wide event
     */
    public void ownerActivity(UUID owner, CompanionId addressed, long nowMillis) {
        if (lookahead != null) lookahead.invalidate(owner);
        FreeTime state = service().state(owner);
        if (addressed == null) {
            ownerWideActivity.put(owner, nowMillis);
            budgets.forEach((key, budget) -> {
                if (key.owner().equals(owner)) {
                    budget.ownerSpoke();
                }
            });
            awaitingSince.keySet().removeIf(key -> key.owner().equals(owner));
            if (state.awaitingChoice()) {
                service().clearChoice(owner);
            }
            return;
        }
        bodyActivity.put(new BodyKey(owner, addressed), nowMillis);
        budget(owner, addressed).ownerSpoke();
        if (state.awaitingChoiceFor(addressed)) {
            clearPendingChoice(owner, addressed); // the owner takes over the conversation; their orders are not limited
        }
    }

    /** The quiet spell an owner's activity leaves for one body, from an owner-wide event and a line to that body. */
    private long lastOwnerActivity(UUID owner, BodyKey body, long nowMillis) {
        long ownerWide = ownerWideActivity.computeIfAbsent(owner, id -> nowMillis);
        return Math.max(ownerWide, bodyActivity.getOrDefault(body, Long.MIN_VALUE));
    }

    private void clearPendingChoice(UUID owner, CompanionId companion) {
        if (companion != null) {
            awaitingSince.remove(new BodyKey(owner, companion));
            service().clearChoice(owner, companion);
        } else {
            awaitingSince.keySet().removeIf(key -> key.owner().equals(owner));
            service().clearChoice(owner);
        }
    }

    public FreeTime state(UUID owner) {
        return service().state(owner);
    }

    /** Stores or clears the lasting owner preference for free time; it survives shifts and reloads. */
    public void setPriority(UUID owner, FreeTimePriority priority) {
        service().setPriority(owner, priority);
    }

    /** What free time is doing, why, what it will decide next and what the budget allows. */
    public FreeTimeStatus status(UUID owner) {
        FreeTime state = service().state(owner);
        if (!state.on()) {
            return FreeTimeStatus.off(brains.plannerModel());
        }
        ServerConfig cfg = config.get();
        boolean online = wasOnline.getOrDefault(owner, true);
        int perHour = online ? cfg.freeTime.maxShiftsPerHour : cfg.freeTime.offlineShiftsPerHour;
        long now = now();
        // The status line shows the busiest body's hour; each body still has its own full allowance.
        int used = 0;
        int failStreak = 0;
        for (var entry : budgets.entrySet()) {
            if (!entry.getKey().owner().equals(owner)) continue;
            used = Math.max(used, entry.getValue().used(now));
            failStreak = Math.max(failStreak, entry.getValue().failStreak());
        }
        return FreeTimeStatus.of(
                state, lastDecision.getOrDefault(owner, "waiting"), used, perHour, failStreak, brains.plannerModel());
    }

    /**
     * Turns free time on. A command that names a wish becomes a shift and a plan at once: the owner heard "I'll do
     * that", so the work must start now instead of waiting for the director. A command start does not wait for the
     * quiet spell the order itself began either.
     */
    public FreeTime start(CompanionEntity companion, FreeTime.Origin origin, String wish) {
        UUID owner = companion.ownerUuid();
        if (lookahead != null) lookahead.invalidate(owner);
        developmentObjectiveAttempts.remove(owner);
        long now = now();
        String hint = wish == null ? "" : wish.strip();
        if (origin == FreeTime.Origin.COMMAND) {
            ownerWideActivity.put(owner, now - config.get().freeTime.resumeAfterSec * 1000L);
            // The owner asking for free time is new work: it ends the stop their last order began.
            companion.executionCoordinator().releaseStopForOwnerWork();
        }
        invalidateOwnerFacts(owner);
        brains.ensureBrain(companion); // this body's task listener reports how its plans end
        FreeTime state = service().start(owner, origin, hint, now);
        if (origin == FreeTime.Origin.COMMAND
                && !hint.isBlank()
                && state.shiftFor(companion.companionId().orElse(null)) == null) {
            startWishShift(companion, hint, now);
        }
        return service().state(owner);
    }

    /** The owner's wish is the shift's goal: the planner drafts it directly, without a director turn. */
    private void startWishShift(CompanionEntity companion, String wish, long nowMillis) {
        UUID owner = companion.ownerUuid();
        FreeTimeSettings s = config.get().freeTime.toSettings();
        AutonomyFacts f = facts.build(companion, owner, nowMillis, placeService);
        NeedKind need =
                NeedsAssessor.kindNamed("", NeedsAssessor.assess(f, service().state(owner), s));
        Shift shift = service()
                .beginShift(
                        owner,
                        companion.companionId().orElseThrow(),
                        wish,
                        List.of(),
                        "the owner asked for it",
                        need,
                        false,
                        nowMillis,
                        nowMillis + s.shiftMinutes() * 60_000L)
                .shiftFor(companion.companionId().orElse(null));
        requestPlan(owner, companion, shift.id(), s.shiftMinutes(), true);
    }

    /** Ends free time and cancels only free time's own plan. */
    /**
     * Invalidates any planner reply in flight for this owner: a teleport, a dismissal or a stop makes the answer
     * stale even when the shift itself survives, and a stale answer must not enqueue work or end the shift.
     */
    public void invalidatePlanning(UUID owner) {
        if (lookahead != null) lookahead.invalidate(owner);
        List<BodyKey> keys = planRequests.keySet().stream()
                .filter(key -> key.owner().equals(owner))
                .toList();
        for (BodyKey key : keys) {
            invalidatePlanning(key.owner(), key.companion());
        }
        planEpoch.keySet().removeIf(key -> key.owner().equals(owner) && !planRequests.containsKey(key));
    }

    /** The current planning epoch of one body; it moves when a stale planner answer is invalidated. */
    public int planningEpoch(UUID owner, CompanionId companion) {
        return planEpoch.getOrDefault(new BodyKey(owner, companion), 0);
    }

    /** Invalidates only one companion's planner answer; its siblings' in-flight planning is untouched. */
    public void invalidatePlanning(UUID owner, CompanionId companion) {
        BodyKey key = new BodyKey(owner, companion);
        planEpoch.merge(key, 1, Integer::sum);
        ShiftPlanRequester.Request request = planRequests.remove(key);
        if (request != null) {
            request.cancel();
        }
    }

    /** The owner's body left the world (death, dismissal, unload): no answer may touch it any more. */
    void onCompanionInvalidated(UUID owner) {
        if (lookahead != null) lookahead.invalidate(owner);
        invalidatePlanning(owner);
    }

    void onCompanionInvalidated(UUID owner, CompanionId companion) {
        if (lookahead != null) lookahead.invalidate(owner, companion);
        invalidatePlanning(owner, companion);
        if (companion != null && service().state(owner).awaitingChoiceFor(companion)) {
            clearPendingChoice(owner, companion);
        }
    }

    /** The runtime stopped accepting work: every pending proposal is abandoned exactly once. */
    public void close() {
        if (lookahead != null) lookahead.close();
        for (BodyKey key : List.copyOf(planRequests.keySet())) {
            invalidatePlanning(key.owner(), key.companion());
        }
        planEpoch.clear();
    }

    public void stop(UUID owner, String reason) {
        stop(owner, reason, ShiftStopWhen.OWNER_SPOKE);
    }

    /**
     * Ends only the addressed companion's shift and invalidates only its planner answer; siblings keep running. A stop
     * or a dismissal of one body must not silently end another companion's free time.
     */
    public void stop(UUID owner, CompanionId companion, String reason, ShiftStopWhen stopWhen) {
        if (companion == null) {
            stop(owner, reason, stopWhen);
            return;
        }
        if (lookahead != null) lookahead.invalidate(owner, companion);
        invalidatePlanning(owner, companion);
        FreeTime state = service().state(owner);
        Shift shift = state.shiftFor(companion);
        if (shift == null) {
            // Free time awaiting a choice or on its single legacy state has no per-companion shift yet; the owner's
            // stop still ends it instead of leaving the state on with nothing left to stop.
            if (state.on() && state.companionShifts().isEmpty()) {
                stop(owner, reason, stopWhen);
            }
            return;
        }
        awaitingSince.remove(new BodyKey(owner, companion));
        service().stopShift(owner, companion, reason, now(), stopWhen);
        shiftBody(owner, shift).ifPresent(body -> release(body, shift, reason));
    }

    /** As above, recording which stop condition the owner's action was. */
    public void stop(UUID owner, String reason, ShiftStopWhen stopWhen) {
        if (lookahead != null) lookahead.invalidate(owner);
        invalidatePlanning(owner);
        developmentObjectiveAttempts.remove(owner);
        ServerRuntimeRegistry.find(server)
                .ifPresent(runtime -> runtime.coordination().stopAutonomousObjective(owner));
        // The owner's own stop is not news to them: the command, the menu or the dismissal is the answer, so no
        // end report is said here. A shift that ends on its own is reported in endShift and onPlanEnded.
        FreeTime state = service().state(owner);
        if (!state.on()) {
            return;
        }
        List<Shift> active = new ArrayList<>(state.activeShifts());
        if (active.isEmpty() && state.shift() != null) active.add(state.shift());
        awaitingSince.keySet().removeIf(key -> key.owner().equals(owner));
        service().stop(owner, reason, now(), stopWhen);
        for (Shift shift : active) {
            shiftBody(owner, shift).ifPresent(companion -> release(companion, shift, reason));
        }
    }

    /**
     * Yields one worker's non-safety shift to a due routine without touching sibling bodies or a safety reflex.
     *
     * @return true when the worker's shift was ended, false when it is a safety reflex or there is none
     */
    public boolean yieldForRoutine(CompanionEntity companion, String reason) {
        UUID owner = companion.ownerUuid();
        if (owner == null) return false;
        Shift shift = service().state(owner).shiftFor(companion.companionId().orElse(null));
        if (shift == null || ShiftPolicy.cancelsRunningShift(shift.need())) {
            return false;
        }
        endShift(owner, companion, reason, ShiftStopWhen.WORK_CONFLICTS);
        return true;
    }

    /**
     * Ends the running shift but leaves free time on: the owner came back, spoke or paused, so this stretch of work
     * stops now and the next one waits for its own quiet spell. Records the condition the audit keeps.
     */
    private void endShift(UUID owner, CompanionEntity companion, String reason, ShiftStopWhen stopWhen) {
        Shift shift = service().state(owner).shiftFor(companion.companionId().orElse(null));
        if (shift == null) {
            return;
        }
        finishShift(owner, companion, shift, false, reason, stopWhen, now(), true);
        release(companion, shift, reason);
        invalidateOwnerFacts(owner);
    }

    /**
     * Closes a shift once: saves the end, writes the durable record and, when asked, tells the owner. Every path that
     * ends a shift goes through here, so no shift is left with a start and no end in the log.
     */
    private void finishShift(
            UUID owner,
            CompanionEntity companion,
            Shift shift,
            boolean success,
            String summary,
            ShiftStopWhen stopWhen,
            long nowMillis,
            boolean report) {
        finishShift(owner, companion, shift, success, summary, stopWhen, nowMillis, report, "");
    }

    private void finishShift(
            UUID owner,
            CompanionEntity companion,
            Shift shift,
            boolean success,
            String summary,
            ShiftStopWhen stopWhen,
            long nowMillis,
            boolean report,
            String diagnosisKind) {
        // A shift that ends — on its deadline, because the owner came back or paused, or through an interruption —
        // ends what it was planning for: the request still with the provider stops retrying, and the one planning slot
        // is free for the next shift instead of waiting for an answer that can no longer be applied.
        invalidatePlanning(owner, companion.companionId().orElse(null));
        reporter.finish(owner, companion, shift, success, summary, stopWhen, nowMillis, report, diagnosisKind);
    }

    /** Cancels a free-time plan on purpose, so its end is not reported as news. */
    private void release(CompanionEntity companion, Shift shift, String reason) {
        long planId = shift.planId();
        var runner = companion.executionCoordinator();
        if (runner.queue()
                .plan(planId)
                .filter(plan -> plan.goal().equals(planGoal(shift.goal())))
                .isEmpty()) return;
        runner.unmarkAutonomousPlan(planId);
        released.add(ReleasedPlan.of(companion, planId));
        runner.cancelPlan(planId, reason);
    }

    /** Legacy saves lack a body id. A plan number alone is local to a queue and can collide with a sibling's. */
    private Optional<CompanionEntity> shiftBody(UUID owner, Shift shift) {
        var manager = CompanionManager.get(server);
        if (shift.companion() != null)
            return manager.findById(shift.companion()).filter(body -> owner.equals(body.ownerUuid()));
        if (shift.planId() == 0) return Optional.empty();
        List<CompanionEntity> candidates = manager.loadedForOwner(owner).stream()
                .filter(body -> hasShiftPlan(body, shift, true))
                .limit(2)
                .toList();
        return candidates.size() == 1 ? Optional.of(candidates.getFirst()) : Optional.empty();
    }

    private static boolean hasShiftPlan(CompanionEntity companion, Shift shift, boolean includeArchive) {
        var queue = companion.executionCoordinator().queue();
        String goal = planGoal(shift.goal());
        return queue.plan(shift.planId())
                        .filter(plan -> plan.goal().equals(goal))
                        .isPresent()
                || includeArchive
                        && queue.archives().stream()
                                .anyMatch(plan -> plan.id() == shift.planId()
                                        && plan.goal().equals(goal));
    }

    boolean drives(UUID owner, CompanionEntity companion, long nowMillis) {
        // Every released body of the owner gets its own disposition; one body's shift or wait never hides a sibling.
        return companion != null && owner != null && owner.equals(companion.ownerUuid());
    }

    private boolean ownsPlan(UUID owner, CompanionEntity companion, long planId) {
        Shift shift = service().state(owner).shiftFor(companion.companionId().orElse(null));
        return planId != 0
                && shift != null
                && shift.planId() == planId
                && hasShiftPlan(companion, shift, true)
                && (shift.companion() == null
                        ? shiftBody(owner, shift).orElse(null) == companion
                        : companion
                                .companionId()
                                .filter(shift.companion()::equals)
                                .isPresent());
    }

    /**
     * A queue plan ended or got stuck. True when it was free time's: the shift is closed here and the model is not
     * told; false for any other plan.
     */
    public boolean onPlanEnded(UUID owner, CompanionEntity companion, long planId, boolean success, String summary) {
        return onPlanEnded(owner, companion, planId, success, summary, java.util.Optional.empty());
    }

    public boolean onPlanEnded(
            UUID owner,
            CompanionEntity companion,
            long planId,
            boolean success,
            String summary,
            java.util.Optional<dev.friendai.execution.TaskWorkResult> workResult) {
        if (released.remove(ReleasedPlan.of(companion, planId))) {
            return true;
        }
        if (!ownsPlan(owner, companion, planId)) {
            return false;
        }
        boolean settledSuccess = success;
        String settledSummary = summary;
        if (success && workResult.isPresent()) {
            var work = workResult.get();
            boolean gain = work.lines().stream().anyMatch(line -> line.verified() > 0)
                    || !work.committedEvents().isEmpty();
            boolean nothingDone = "nothing_done".equals(work.reasonCode());
            boolean zeroMeasured = !work.lines().isEmpty() && !gain;
            if (nothingDone || zeroMeasured) {
                settledSuccess = false;
                StringBuilder text =
                        new StringBuilder(summary == null || summary.isBlank() ? "plan finished" : summary);
                text.append(": no verified gain");
                if (!work.blocker().isBlank())
                    text.append(" (").append(work.blocker()).append(')');
                if (!work.lines().isEmpty()) text.append("; ").append(work.compact());
                settledSummary = text.toString();
            }
        }
        if (companion.executionCoordinator().queue().plan(planId).isPresent()
                && companion.executionCoordinator().queue().planStatus(planId)
                        != dev.friendai.execution.queue.PlanStatus.ACTIVE) {
            // a stuck plan: free time does not wait for a decision, it gives up on the shift
            released.add(ReleasedPlan.of(companion, planId));
            companion.executionCoordinator().cancelPlan(planId, "free time gave up");
        }
        companion.executionCoordinator().unmarkAutonomousPlan(planId);
        long now = now();
        Shift shift = service().state(owner).shiftFor(companion.companionId().orElse(null));
        invalidateOwnerFacts(owner);
        AutonomyFacts settledFacts = facts.build(companion, owner, now, placeService);
        updateDevelopmentBlocker(owner, companion, settledSuccess, shift, settledFacts);
        var diagnosis = success
                ? null
                : new dev.friendai.agent.recover.RecoveryAdvisor()
                        .diagnose("", summary == null ? "" : summary, Set.of());
        String diagnosisLine = diagnosis == null ? "" : diagnosis.line();
        // A plan that ended because its own time limit ran out stopped on its budget, not because the work was done.
        ShiftStopWhen stopWhen =
                !settledSuccess && settledSummary != null && settledSummary.contains(ShiftOutcome.TIME_UP)
                        ? ShiftStopWhen.BUDGET_SPENT
                        : ShiftStopWhen.DONE;
        ShiftOutcome.Result outcome = ShiftOutcome.of(
                shift,
                settledSuccess,
                settledSummary,
                diagnosisLine,
                now,
                config.get().freeTime.toSettings(),
                stopWhen);
        finishShift(
                owner,
                companion,
                shift,
                outcome.record().success(),
                outcome.record().summary(),
                stopWhen,
                now,
                true);
        outcome.lesson().ifPresent(lesson -> service().addLesson(owner, lesson));
        brains.skillOutcome(
                owner,
                "shift:" + planId,
                settledSuccess
                        ? dev.friendai.foundation.teaching.TeachingContext.OutcomeKind.SHIFT_SUCCESS
                        : dev.friendai.foundation.teaching.TeachingContext.OutcomeKind.SHIFT_FAILURE,
                settledSummary);
        outcome.cooldownUntil()
                .ifPresent(until ->
                        coolDownNeed(owner, companion.companionId().orElse(null), shift.need(), settledFacts, until));
        if (settledSuccess && shift.need() == NeedKind.LIGHT && shift.goal().contains("dark spot")) {
            // One repaired maintenance site is enough for this cycle: move on instead of chaining lamp-by-lamp work.
            coolDownNeed(
                    owner,
                    companion.companionId().orElse(null),
                    NeedKind.LIGHT,
                    settledFacts,
                    ShiftOutcome.retryAt(now, config.get().freeTime.toSettings()));
        }
        CompanionId body = companion.companionId().orElse(null);
        if (settledSuccess) {
            // Any finished shift, template included, shows the companion is working: retry the director later.
            budget(owner, body).succeeded();
        } else if (settledSummary != null && settledSummary.contains(ShiftOutcome.TIME_UP)) {
            // The plan ran; hitting its limit is not an unanswered director either.
            budget(owner, body).succeeded();
        } else if (!shift.reflex() && outcome.cooldownUntil().isPresent()) {
            budget(owner, body).failed();
        }
        if (lookahead != null) {
            lookahead.onFreeTimePlanEnded(owner, companion, planId);
        }
        return true;
    }

    /** Closes a cancelled free-time shift without diagnosing it as failed or charging the director budget. */
    public boolean onPlanEnded(
            UUID owner, CompanionEntity companion, long planId, TaskDisposition disposition, String summary) {
        return onPlanEnded(owner, companion, planId, disposition, summary, java.util.Optional.empty());
    }

    public boolean onPlanEnded(
            UUID owner,
            CompanionEntity companion,
            long planId,
            TaskDisposition disposition,
            String summary,
            java.util.Optional<dev.friendai.execution.TaskWorkResult> workResult) {
        if (disposition != TaskDisposition.CANCELLED)
            return onPlanEnded(owner, companion, planId, disposition == TaskDisposition.SUCCESS, summary, workResult);
        if (released.remove(ReleasedPlan.of(companion, planId))) return true;
        if (!ownsPlan(owner, companion, planId)) return false;
        companion.executionCoordinator().unmarkAutonomousPlan(planId);
        Shift shift = service().state(owner).shiftFor(companion.companionId().orElse(null));
        if (shift != null) {
            finishShift(
                    owner,
                    companion,
                    shift,
                    false,
                    summary == null || summary.isBlank() ? "cancelled" : summary,
                    ShiftStopWhen.OWNER_SPOKE,
                    now(),
                    false,
                    "CANCELLED");
        }
        invalidateOwnerFacts(owner);
        return true;
    }

    private void noteWait(
            UUID owner, CompanionId body, CompanionEntity companion, FreeTime state, String reason, long nowMillis) {
        if (body == null) return;
        BodyKey key = new BodyKey(owner, body);
        if (reason == null || reason.isBlank()) {
            releaseWait(owner, body, companion, state, "work resumed", nowMillis);
            return;
        }
        WaitState previous = waitStates.get(key);
        long plan = state.shift() == null ? 0L : state.shift().planId();
        if (previous == null) {
            waitStates.put(key, new WaitState(reason, nowMillis, nowMillis));
            brains.logFreeTime(FreeTimeLogEvents.wait(
                    owner,
                    companion.getUUID(),
                    brains.logSession(companion),
                    plan,
                    "start",
                    reason,
                    0L,
                    "",
                    companion.companionId().map(Object::toString).orElse("")));
        } else if (!previous.reason().equals(reason)) {
            long elapsed = Math.max(0L, nowMillis - previous.sinceMillis());
            companion.executionCoordinator().loopMetrics().waitCompleted(elapsed);
            brains.logFreeTime(FreeTimeLogEvents.wait(
                    owner,
                    companion.getUUID(),
                    brains.logSession(companion),
                    plan,
                    "change",
                    reason,
                    elapsed,
                    previous.reason(),
                    companion.companionId().map(Object::toString).orElse("")));
            waitStates.put(key, new WaitState(reason, nowMillis, nowMillis));
        } else if (nowMillis - previous.lastSampleMillis() >= WAIT_SAMPLE_MILLIS) {
            long elapsed = Math.max(0L, nowMillis - previous.sinceMillis());
            brains.logFreeTime(FreeTimeLogEvents.wait(
                    owner,
                    companion.getUUID(),
                    brains.logSession(companion),
                    plan,
                    "sample",
                    reason,
                    elapsed,
                    "",
                    companion.companionId().map(Object::toString).orElse("")));
            waitStates.put(key, new WaitState(reason, previous.sinceMillis(), nowMillis));
        }
    }

    private void releaseWait(
            UUID owner, CompanionId body, CompanionEntity companion, FreeTime state, String release, long nowMillis) {
        if (body == null) return;
        WaitState previous = waitStates.remove(new BodyKey(owner, body));
        if (previous == null) return;
        long elapsed = Math.max(0L, nowMillis - previous.sinceMillis());
        companion.executionCoordinator().loopMetrics().waitCompleted(elapsed);
        long plan = state.shift() == null ? 0L : state.shift().planId();
        brains.logFreeTime(FreeTimeLogEvents.wait(
                owner,
                companion.getUUID(),
                brains.logSession(companion),
                plan,
                "released",
                previous.reason(),
                elapsed,
                release == null ? "" : release,
                companion.companionId().map(Object::toString).orElse("")));
    }

    /** One owner's free time, once a second. */
    void tick(UUID owner, CompanionEntity companion, boolean brainThinking, boolean ownerGoalActive, long nowMillis) {
        if (!drives(owner, companion, nowMillis)) return;
        if (companion.isDeadOrDying()) {
            // The body is between death and its replacement: its shift and plan are carried over, so free
            // time must not read a zero-health corpse as an emergency and cancel what is being restored.
            return;
        }
        ServerConfig cfg = config.get();
        FreeTimeSettings s = cfg.freeTime.toSettings();
        Initiative ceiling = Initiative.parse(cfg.agent.initiative);
        FreeTimeService service = service();
        CompanionId bodyId = companion.companionId().orElse(null);
        FreeTime raw = service.state(owner);
        Shift previousShift = raw.shift();
        if (previousShift != null
                && previousShift.companion() == null
                && shiftBody(owner, previousShift).orElse(null) == companion) {
            raw = service.adoptShift(owner, companion.companionId().orElseThrow());
        }
        FreeTime state = raw.forCompanion(bodyId);
        var runner = companion.executionCoordinator();
        boolean online = companion.owner().isPresent();
        boolean movementOrder = runner.movementOrderActive();
        BodyKey movementKey = new BodyKey(owner, bodyId);
        if (Boolean.TRUE.equals(wasMovementOrder.put(movementKey, movementOrder)) && !movementOrder) {
            // The order the owner gave already served the quiet spell: work resumes at once, not a minute later.
            // A sibling still walking keeps the owner-wide spell active; an idle sibling's pass is not an edge.
            long past = nowMillis - s.resumeAfterSec() * 1000L;
            bodyActivity.put(movementKey, past);
            boolean siblingMoving = CompanionManager.get(server).loadedForOwner(owner).stream()
                    .anyMatch(other ->
                            other != companion && other.executionCoordinator().movementOrderActive());
            if (!siblingMoving) ownerWideActivity.put(owner, past);
        }
        long lastOwner = lastOwnerActivity(owner, movementKey, nowMillis);
        boolean combat = runner.paused()
                || runner.suspended() && online
                || companion.isSleeping()
                || companion.getTarget() != null;
        Boolean before = wasOnline.put(owner, online);
        if (online && !Boolean.TRUE.equals(before)) {
            onOwnerReturned(owner);
            state = service.state(owner).forCompanion(bodyId); // the owner's return ends the shift it found running
            lastOwner = lastOwnerActivity(owner, movementKey, nowMillis);
        }
        if (!state.on()) {
            // An idle start means the owner left the companion without work: they must have been here this run.
            // An owner's stop also means "stay idle": free time waits for a new order instead of starting itself.
            boolean startedIdle = wasOnlineThisRun(owner, online)
                    && !runner.stoppedByOrder()
                    && IdleStartPolicy.shouldStart(
                            state,
                            s,
                            ceiling,
                            ownerGoalActive,
                            !runner.hasWork(),
                            combat,
                            online,
                            nowMillis,
                            lastOwner,
                            service.lastEndMillis(owner));
            if (startedIdle) {
                service.start(owner, FreeTime.Origin.IDLE, "", nowMillis);
                if (ServerRuntimeRegistry.find(server)
                        .map(runtime -> runtime.socialDirector().allowsRoutineSpeech(owner))
                        .orElse(true)) {
                    notice(
                            owner,
                            companion,
                            new BrainEvent.AutonomyNotice(BrainEvent.AutonomyNotice.Kind.FREE_TIME_STARTED, "", ""),
                            "free time started while the owner was away");
                }
                releaseWait(owner, bodyId, companion, state, "free time started", nowMillis);
                if (lookahead != null) {
                    lookahead.onIdleStart(owner, companion, nowMillis, ownerGoalActive);
                }
            } else {
                String reason = !online
                        ? "owner unavailable"
                        : combat
                                ? "in combat or paused"
                                : runner.manualPause()
                                        ? "held: the owner paused the work"
                                        : runner.stoppedByOrder()
                                                ? "stopped by owner"
                                                : ownerGoalActive || runner.hasWork() ? "owner work active" : "idle";
                noteWait(owner, bodyId, companion, state, reason, nowMillis);
            }
            return;
        }
        if (runner.manualPause()) {
            // The owner holds the companion still: the shift stops now and nothing new starts until they release it.
            endShift(owner, companion, "the owner paused the work", ShiftStopWhen.OWNER_PAUSED);
            noteWait(owner, bodyId, companion, state, "held: the owner paused the work", nowMillis);
            return;
        }
        Shift runningShift = state.shift();
        // A reused local id alone does not make an owner plan part of free time.
        long shiftPlan =
                runningShift != null && runningShift.companion() != null && hasShiftPlan(companion, runningShift, false)
                        ? runningShift.planId()
                        : 0;
        boolean ownerWork = runner.busyWithOther()
                || runner.queue().jobs().stream()
                        .anyMatch(job -> !JobQueue.terminal(job) && (shiftPlan == 0 || job.planId() != shiftPlan));
        if ((ownerWork || ownerGoalActive)
                && bodyId != null
                && service().state(owner).awaitingChoiceFor(bodyId)) {
            // The owner's work took over: the pending director choice can no longer run and would block the
            // recovery turn that has to repair the owner's plan.
            clearPendingChoice(owner, bodyId);
            state = service().state(owner).forCompanion(bodyId);
        }
        if (!online && s.whileOffline() && runner.suspended() && !ownerWork) {
            runner.resume(); // free time may work while the owner is away; owner work stays suspended
        }
        if (shiftPlan != 0) {
            runner.markAutonomousPlan(shiftPlan); // after a restart the runner forgot its marks
        }
        AutonomyFacts f = facts.build(companion, owner, nowMillis, placeService);
        DevelopmentPlan.State previousDevelopment = state.developmentFor(bodyId);
        DevelopmentPlan.Resolution development = resolveDevelopment(companion, owner, bodyId, state, f, s, nowMillis);
        if (!java.util.Objects.equals(previousDevelopment, development.state())) {
            long developmentPlan = state.shift() == null ? 0L : state.shift().planId();
            state = service().setDevelopment(owner, bodyId, development.state()).forCompanion(bodyId);
            brains.logFreeTime(FreeTimeLogEvents.development(
                    owner,
                    companion.getUUID(),
                    brains.logSession(companion),
                    developmentPlan,
                    development.milestone() == null
                            ? ""
                            : DevelopmentPlan.goal(development.milestone().id()),
                    development.nextStep(),
                    development.blocker(),
                    development.completed()));
        }
        coordinateDevelopmentObjective(owner, companion, state.developmentFor(bodyId), development);
        BodyKey bodyKey = new BodyKey(owner, bodyId);
        Long hungerBlock = hungerBlockedWithoutFood.get(bodyKey);
        if (hungerBlock != null && (hungerBlock <= nowMillis || f.foodPoints() > 0)) {
            hungerBlockedWithoutFood.remove(bodyKey);
            if (ShiftPolicy.foodUnblocksHunger(hungerBlock, state, f))
                state = service.cooldown(owner, bodyId, NeedKind.HUNGER, nowMillis)
                        .forCompanion(bodyId);
        }
        IdleWatchdog.Choice choice = choiceState(owner, bodyId, state, brainThinking, nowMillis);
        if (choice == IdleWatchdog.Choice.UNANSWERED) {
            clearPendingChoice(owner, bodyId);
            state = service.state(owner).forCompanion(bodyId);
            budget(owner, bodyId).failed();
        }
        boolean planExists = shiftPlan != 0;
        ShiftInputs in = new ShiftInputs(
                state,
                f,
                s,
                ceiling,
                ownerGoalActive,
                planExists,
                planningInFlight(owner, bodyId),
                ownerWork,
                brainThinking,
                lastOwner,
                movementOrder);
        ShiftPolicy.Decision decision = ShiftPolicy.decide(in, budget(owner, bodyId));
        lastDecision.put(
                owner,
                choice == IdleWatchdog.Choice.STALE_IN_FLIGHT
                        ? ShiftPolicy.WaitReason.STALE_DECISION.label()
                        : FreeTimeText.decisionLabel(decision));
        switch (decision) {
            case ShiftPolicy.CloseStale ignored -> {
                Shift shift = state.shift();
                finishShift(
                        owner, companion, shift, false, "plan is gone", ShiftStopWhen.WORK_CONFLICTS, nowMillis, true);
                coolDownNeed(owner, bodyId, shift.need(), f, ShiftOutcome.retryAt(nowMillis, s));
            }
            case ShiftPolicy.Expired ignored -> {
                Shift shift = state.shift();
                if (shift != null) {
                    release(companion, shift, "ran out of time");
                    finishShift(
                            owner,
                            companion,
                            shift,
                            false,
                            ShiftOutcome.TIME_UP,
                            ShiftStopWhen.BUDGET_SPENT,
                            nowMillis,
                            true);
                    coolDownNeed(owner, bodyId, shift.need(), f, ShiftOutcome.retryAt(nowMillis, s));
                    budget(owner, bodyId).succeeded(); // the plan ran; a timeout is not an unanswered director
                }
            }
            case ShiftPolicy.Reflex reflex -> {
                if (state.shift() != null) {
                    interrupt(owner, companion, state.shift(), reflex.need(), nowMillis);
                }
                queueTemplate(
                        owner,
                        companion,
                        reflex.need(),
                        ReflexPlans.plan(reflex.need(), f, s),
                        s,
                        nowMillis,
                        ownerGoalActive);
                if (reflex.need().kind() == NeedKind.HUNGER && f.foodPoints() == 0) {
                    Long until = service.state(owner).cooldownFor(bodyId).get(NeedKind.HUNGER);
                    if (until != null && until > nowMillis) hungerBlockedWithoutFood.put(bodyKey, until);
                }
            }
            case ShiftPolicy.Fallback fallback -> {
                var verified = verifiedTemplate(companion, state, f, s, development);
                if (verified.isPresent()
                        && verified.get().need().kind() == fallback.need().kind()) {
                    queueTemplate(
                            owner,
                            companion,
                            verified.get().need(),
                            Optional.of(verified.get().steps()),
                            s,
                            nowMillis,
                            ownerGoalActive);
                    lastDecision.put(owner, "template: " + verified.get().need().kind());
                } else {
                    queueTemplate(
                            owner,
                            companion,
                            fallback.need(),
                            ReflexPlans.fallback(fallback.need(), f),
                            s,
                            nowMillis,
                            ownerGoalActive);
                }
            }
            case ShiftPolicy.Director ignored -> {
                var verified = verifiedTemplate(companion, state, f, s, development);
                if (verified.isPresent()) {
                    boolean queued = queueTemplate(
                            owner,
                            companion,
                            verified.get().need(),
                            Optional.of(verified.get().steps()),
                            s,
                            nowMillis,
                            ownerGoalActive);
                    if (queued)
                        lastDecision.put(
                                owner, "template: " + verified.get().need().kind());
                    else askDirector(owner, companion, f, nowMillis);
                } else {
                    askDirector(owner, companion, f, nowMillis);
                }
            }
            case ShiftPolicy.None ignored -> {}
            case ShiftPolicy.WaitBudget ignored -> {}
        }
        coordinateCrewDevelopment(owner, companion, bodyId, development, s, nowMillis);
        String waitReason = switch (decision) {
            case ShiftPolicy.None none ->
                none.reason() == ShiftPolicy.WaitReason.ACTIVE_SHIFT
                        ? ""
                        : choice == IdleWatchdog.Choice.STALE_IN_FLIGHT
                                ? ShiftPolicy.WaitReason.STALE_DECISION.label()
                                : none.reason().label();
            case ShiftPolicy.WaitBudget ignored -> "director budget spent";
            default -> "";
        };
        if (waitReason.isEmpty()) {
            releaseWait(owner, bodyId, companion, state, decisionRelease(decision), nowMillis);
        } else {
            noteWait(owner, bodyId, companion, state, waitReason, nowMillis);
        }
    }

    private static String decisionRelease(ShiftPolicy.Decision decision) {
        return switch (decision) {
            case ShiftPolicy.Reflex reflex ->
                "reflex " + reflex.need().kind().name().toLowerCase(java.util.Locale.ROOT);
            case ShiftPolicy.Fallback fallback ->
                "fallback " + fallback.need().kind().name().toLowerCase(java.util.Locale.ROOT);
            case ShiftPolicy.Director ignored -> "asking the director";
            case ShiftPolicy.CloseStale ignored -> "stale plan closed";
            case ShiftPolicy.Expired ignored -> "shift expired";
            default -> "work resumed";
        };
    }

    private IdleWatchdog.Choice choiceState(
            UUID owner, CompanionId companion, FreeTime state, boolean brainThinking, long now) {
        return IdleWatchdog.choice(
                state.awaitingChoice(),
                brainThinking,
                awaitingSince.getOrDefault(new BodyKey(owner, companion), 0L),
                now,
                settings.get().tasks().freeTimeWatchdogSec(),
                CHOICE_GRACE_MILLIS);
    }

    private void coolDownNeed(UUID owner, CompanionId companion, NeedKind need, AutonomyFacts facts, long until) {
        service().cooldown(owner, companion, need, until);
        if (need == NeedKind.HUNGER && facts.foodPoints() == 0) {
            hungerBlockedWithoutFood.put(new BodyKey(owner, companion), until);
        }
    }

    private boolean wasOnlineThisRun(UUID owner, boolean online) {
        if (online) {
            seenOnline.add(owner);
        }
        return seenOnline.contains(owner);
    }

    /** What a director turn may call: the choice itself and read-only looks around. */
    static final Set<String> CHOICE_TOOLS = Set.of(
            "choose_activity",
            "end_free_time",
            "look_around",
            "get_inventory",
            "show_inventory",
            "find_place",
            "recall",
            "find_trees",
            "find_blocks",
            "describe_block",
            "survey_area",
            "queue_show",
            "known_resources",
            "plan_obtain",
            "get_recipe",
            "request_tools");

    /**
     * Why a movement order is refused while free time works, or empty when it may run. Proximity is never needed to
     * speak: walking to the owner cancels the running task and drops its queue, so the companion says its line from
     * where it stands.
     */
    public Optional<String> refusalDuringShift(UUID owner, CompanionEntity companion, String tool) {
        FreeTime state = service().state(owner);
        if (!"approach".equals(tool)
                || !state.on()
                || state.shiftFor(companion.companionId().orElse(null)) == null
                || !drives(owner, companion, now())) {
            return Optional.empty();
        }
        return Optional.of("free time is running: stay where you are and let the work continue. You do not need "
                + "to walk to the owner to talk; say your line from here.");
    }

    /** Why a tool call in a director turn is refused, or empty when it may run. Free time works only through plans,
     * where the deny list and the place guard apply; a director turn may not act directly.
     */
    public Optional<String> refusalDuringChoice(UUID owner, CompanionEntity companion, String tool) {
        if (CHOICE_TOOLS.contains(tool)
                || !service()
                        .state(owner)
                        .awaitingChoiceFor(companion.companionId().orElse(null))
                || !drives(owner, companion, now())
                || ownerWorkActive(companion)) {
            return Optional.empty();
        }
        return Optional.of(
                "in free time, choose the activity with choose_activity; " + tool + " runs only as part of its plan");
    }

    /** Whether the companion's own owner work is queued or running, which outranks a pending free-time choice. */
    private boolean ownerWorkActive(CompanionEntity companion) {
        var runner = companion.executionCoordinator();
        return liveOwnerGoal(companion) || runner.busyWithOther() || runner.ownerWorkQueued();
    }

    /** A planner request for any of this owner's companions has not answered yet. */
    boolean planningInFlight(UUID owner) {
        return planRequests.keySet().stream().anyMatch(key -> key.owner().equals(owner));
    }

    /** A planner request for this companion's shift has not answered yet. */
    boolean planningInFlight(UUID owner, CompanionId companion) {
        return planRequests.containsKey(new BodyKey(owner, companion));
    }

    /**
     * Why free time must not start this work now, or empty when it may. The owner's own work comes first, and work
     * the queue already holds would only be repeated; a refusal is recorded so the status line can say why.
     */
    public Optional<String> refusalToStart(CompanionEntity companion, boolean ownerGoalActive, List<ReflexStep> steps) {
        UUID owner = companion.ownerUuid();
        var runner = companion.executionCoordinator();
        boolean ownerWork = ownerGoalActive || liveOwnerGoal(companion);
        String reason;
        if (runner.manualPause()) {
            reason = "the owner paused the work";
        } else if (runner.stoppedByOrder()) {
            reason = "the owner stopped the work";
        } else if (ownerWork || runner.busyWithOther() || runner.ownerWorkQueued()) {
            reason = "the owner's work comes first";
        } else {
            // Every name is read through its own owner's book: one owner's "home" and another's are compared by
            // block, never by the word.
            PlaceSiteLookup ownSites = new PlaceSiteLookup(placeService, companion);
            List<WorkConflict.OtherQueue> others = new ArrayList<>();
            for (CompanionEntity other : CompanionManager.get(server).all()) {
                if (other != companion) {
                    others.add(new WorkConflict.OtherQueue(
                            other.executionCoordinator().queue().jobs(), new PlaceSiteLookup(placeService, other)));
                }
            }
            Optional<String> held = WorkConflict.duplicateAcross(runner.queue().jobs(), others, ownSites, steps);
            if (held.isPresent()) {
                runner.loopMetrics().duplicateWorkRefused();
                reason = "the queue already holds " + held.get();
            } else {
                reason = null;
            }
        }
        if (reason == null) {
            return Optional.empty();
        }
        lastDecision.put(owner, "held: " + reason);
        FriendaiMod.LOGGER.debug("Free time held for {}: {}", owner, reason);
        return Optional.of(reason);
    }

    /** Whether the owner's current goal is actively running on this body right now. */
    private boolean liveOwnerGoal(CompanionEntity companion) {
        UUID owner = companion.ownerUuid();
        if (owner == null) return false;
        Goal primary = goals.board(owner).primary().orElse(null);
        if (primary == null || primary.status() != GoalStatus.ACTIVE || primary.planId() <= 0) {
            return false;
        }
        CompanionId body = companion.companionId().orElse(null);
        if (primary.planOwner() != null && !primary.planOwner().equals(body)) {
            return false;
        }
        var queue = companion.executionCoordinator().queue();
        if (queue.plan(primary.planId()).isEmpty()) {
            return false;
        }
        PlanStatus status = queue.planStatus(primary.planId());
        return status == PlanStatus.ACTIVE || status == PlanStatus.NEEDS_DECISION;
    }

    /** Resolves this companion's durable development milestone from live facilities and sibling claims. */
    private DevelopmentPlan.Resolution resolveDevelopment(
            CompanionEntity companion,
            UUID owner,
            CompanionId bodyId,
            FreeTime state,
            AutonomyFacts f,
            FreeTimeSettings s,
            long nowMillis) {
        DevelopmentPlan.Facts devFacts =
                DevelopmentFactsBuilder.build(crewFacts(companion, owner, nowMillis), f, s, state.priority());
        Set<String> claimed = new java.util.LinkedHashSet<>();
        for (CompanionEntity other : CompanionManager.get(server).loadedForOwner(owner)) {
            if (other == companion) continue;
            CompanionId otherId = other.companionId().orElse(null);
            if (otherId == null) continue;
            DevelopmentPlan.State otherState = state.developmentFor(otherId);
            if (otherState != null && otherState.active()) claimed.add(otherState.milestoneId());
        }
        BodyKey key = new BodyKey(owner, bodyId);
        Map<String, String> parked = developmentBlockers.get(key);
        Set<String> unavailable = new java.util.LinkedHashSet<>();
        if (parked != null) {
            parked.entrySet()
                    .removeIf(entry ->
                            !entry.getValue().equals(DevelopmentPlan.relevantEvidence(entry.getKey(), devFacts)));
            if (parked.isEmpty()) developmentBlockers.remove(key);
            else unavailable.addAll(parked.keySet());
        }
        return DevelopmentPlan.resolve(devFacts, state.developmentFor(bodyId), claimed, unavailable);
    }

    /**
     * Records a failed development shift as a parked milestone, or clears the parked entry once a milestone succeeds.
     * The parked note carries the facts relevant to that milestone so a later change (a placed station, granted
     * permission or changed gear) wakes it again while unrelated progress leaves it parked.
     */
    private void invalidateOwnerFacts(UUID owner) {
        facts.invalidate(owner);
        crewFacts.remove(owner);
    }

    private DevelopmentFactsBuilder.CrewFacts crewFacts(CompanionEntity companion, UUID owner, long nowMillis) {
        CachedCrewFacts cached = crewFacts.get(owner);
        if (cached != null && cached.atMillis() == nowMillis) return cached.facts();
        DevelopmentFactsBuilder.CrewFacts probed = DevelopmentFactsBuilder.probeCrew(server, placeService, companion);
        crewFacts.put(owner, new CachedCrewFacts(probed, nowMillis));
        return probed;
    }

    private void updateDevelopmentBlocker(
            UUID owner, CompanionEntity companion, boolean success, Shift shift, AutonomyFacts settledFacts) {
        if (owner == null || companion == null) return;
        CompanionId body = companion.companionId().orElse(null);
        if (body == null) return;
        FreeTime state = service().state(owner);
        DevelopmentPlan.State development = state.developmentFor(body);
        if (development == null || !development.active()) return;
        BodyKey key = new BodyKey(owner, body);
        if (success) {
            Map<String, String> parked = developmentBlockers.get(key);
            if (parked != null) {
                parked.remove(development.milestoneId());
                if (parked.isEmpty()) developmentBlockers.remove(key);
            }
            return;
        }
        DevelopmentPlan.Facts devFacts = DevelopmentFactsBuilder.build(
                crewFacts(companion, owner, settledFacts.nowMillis()),
                settledFacts,
                config.get().freeTime.toSettings(),
                state.priority());
        DevelopmentPlan.Milestone milestone = DevelopmentPlan.milestone(development.milestoneId(), devFacts);
        if (shift == null || milestone == null || shift.need() != milestone.need()) return;
        developmentBlockers
                .computeIfAbsent(key, ignored -> new HashMap<>())
                .put(development.milestoneId(), DevelopmentPlan.relevantEvidence(development.milestoneId(), devFacts));
    }

    /**
     * Lets two free siblings advance one shared development milestone as a chain of existing mechanisms: a named
     * supplier obtains the real material quantity, a verified physical handover delivers it to a distinct named
     * builder, and the builder places it at explicit approved cells near the remembered base. Progress is read back
     * from resulting facility blocks, and only the remaining deficit is retried under a bounded attempt count.
     */
    private void coordinateDevelopmentObjective(
            UUID owner,
            CompanionEntity companion,
            DevelopmentPlan.State state,
            DevelopmentPlan.Resolution development) {
        if (state == null
                || !state.active()
                || development == null
                || development.milestone() == null
                || !development.milestone().sharedFacility()
                || !development.milestone().building()
                || development.milestone().targetItem().isBlank()
                || development.milestone().targetCount() <= 0) {
            return;
        }
        String milestoneId = development.milestone().id();
        if (!milestoneId.equals("LIGHTING") && !milestoneId.equals("WORKSHOP") && !milestoneId.equals("STORAGE")) {
            return;
        }
        var runtime = ServerRuntimeRegistry.find(server).orElse(null);
        if (runtime == null) return;
        List<CompanionEntity> crew = runtime.companions().loadedForOwner(owner);
        if (crew.size() < 2) return;
        if (runtime.coordination().hasRunningSharedObjective(owner)) return;
        List<BlockPos> spots = developmentPlacementSpots(
                companion,
                development.milestone(),
                Math.min(MAX_DEVELOPMENT_PLACEMENTS, development.milestone().targetCount()));
        if (spots.isEmpty()) return;
        int wanted = spots.size();
        String key = milestoneId + ":" + development.milestone().targetItem() + ":" + wanted;
        var attemptHistory = developmentObjectiveAttempts.get(owner);
        int attempts = attemptHistory != null && attemptHistory.key().equals(key) ? attemptHistory.attempts() : 0;
        if (attempts >= MAX_DEVELOPMENT_ATTEMPTS) return;
        List<CompanionEntity> free = new ArrayList<>();
        for (CompanionEntity body : crew) {
            if (freeForObjective(body)) free.add(body);
        }
        if (free.isEmpty()) return;
        String itemMatcherLabel = dev.friendai.task.inventory.ItemMatcher.parse(
                        development.milestone().targetItem())
                .map(dev.friendai.task.inventory.ItemMatcher::label)
                .orElse(development.milestone().targetItem());
        CompanionEntity supplier = null;
        int bestCarried = -1;
        for (CompanionEntity body : free) {
            int carried = 0;
            for (int slot = 0; slot < body.inventory().getContainerSize(); slot++) {
                ItemStack stack = body.inventory().getItem(slot);
                if (!stack.isEmpty()
                        && BuiltInRegistries.ITEM
                                .getKey(stack.getItem())
                                .toString()
                                .equals(itemMatcherLabel)) {
                    carried += stack.getCount();
                }
            }
            if (carried > bestCarried) {
                bestCarried = carried;
                supplier = body;
            }
        }
        if (supplier == null) supplier = free.getFirst();
        CompanionEntity builder = null;
        for (CompanionEntity body : free) {
            if (body != supplier) {
                builder = body;
                break;
            }
        }
        if (builder == null) {
            for (CompanionEntity body : crew) {
                if (body != supplier) {
                    builder = body;
                    break;
                }
            }
        }
        if (builder == null) return;
        String supplierName = supplier.getName().getString();
        String builderName = builder.getName().getString();
        var craftArgs = new JsonObject();
        craftArgs.addProperty("item", development.milestone().targetItem());
        craftArgs.addProperty("count", wanted);
        var handoverArgs = new JsonObject();
        handoverArgs.addProperty("name", builderName);
        handoverArgs.addProperty("item", development.milestone().targetItem());
        handoverArgs.addProperty("count", wanted);
        List<dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch> branches = new ArrayList<>();
        branches.add(new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                dev.friendai.agent.coordination.TeamObjective.Role.CRAFT,
                "obtain " + wanted + " " + development.milestone().targetItem() + " for " + milestoneId,
                supplierName,
                "obtain_item",
                craftArgs,
                -1,
                wanted,
                List.of()));
        branches.add(new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                dev.friendai.agent.coordination.TeamObjective.Role.DELIVER,
                "hand " + wanted + " " + development.milestone().targetItem() + " from " + supplierName + " to "
                        + builderName + " for " + milestoneId,
                supplierName,
                "share_items",
                handoverArgs,
                0,
                0,
                List.of()));
        for (int i = 0; i < spots.size(); i++) {
            BlockPos spot = spots.get(i);
            var placeArgs = new JsonObject();
            placeArgs.addProperty("block", development.milestone().targetItem());
            placeArgs.addProperty("x", spot.getX());
            placeArgs.addProperty("y", spot.getY());
            placeArgs.addProperty("z", spot.getZ());
            branches.add(new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                    dev.friendai.agent.coordination.TeamObjective.Role.BUILD,
                    "place " + development.milestone().targetItem() + " at " + spot.getX() + " " + spot.getY() + " "
                            + spot.getZ() + " for " + milestoneId,
                    builderName,
                    "place_block",
                    placeArgs,
                    1,
                    0,
                    List.of()));
        }
        if (branches.size() > 8) return;
        ToolResult started = runtime.coordination()
                .startAutonomousObjective(
                        owner,
                        "development milestone: " + development.milestone().goal(),
                        branches);
        if (!started.error()) {
            developmentObjectiveAttempts.put(owner, new DevelopmentObjectiveAttempt(key, attempts + 1));
        }
    }

    /**
     * Lets the owner's leader keep idle crew busy while the leader works on a development milestone: each free
     * same-dimension sibling resolves its own unclaimed milestone and receives a normal free-time shift and planner
     * request at once, so the crew advances different parts of the base in parallel instead of the leader acting alone.
     * Paused, stopped, busy, cooling or already-shifting bodies are skipped, and only the leader may enlist the crew.
     */
    private void coordinateCrewDevelopment(
            UUID owner,
            CompanionEntity leader,
            CompanionId leaderId,
            DevelopmentPlan.Resolution development,
            FreeTimeSettings settings,
            long nowMillis) {
        if (leaderId == null
                || development == null
                || development.milestone() == null
                || disabled()
                || !settings.enabled()
                || Initiative.parse(config.get().agent.initiative) == Initiative.PASSIVE) {
            return;
        }
        var manager = CompanionManager.get(server);
        if (!leaderId.equals(manager.roster().roster().primaryId(owner).orElse(null))) return;
        FreeTime fresh = service().state(owner);
        if (!fresh.on()) return;
        Shift leaderShift = fresh.shiftFor(leaderId);
        if (leaderShift == null || ShiftPolicy.cancelsRunningShift(leaderShift.need())) return;
        List<CompanionEntity> crew = manager.loadedForOwner(owner);
        if (crew.size() < 2) return;
        if (!leader.owner().isPresent() && !settings.whileOffline()) return;
        int minutes = settings.shiftMinutes();
        for (CompanionEntity other : crew) {
            if (other == leader) continue;
            CompanionId otherId = other.companionId().orElse(null);
            if (otherId == null
                    || !other.isAlive()
                    || other.isRemoved()
                    || other.level() != leader.level()
                    || other.getTarget() != null) {
                continue;
            }
            var runner = other.executionCoordinator();
            if (runner.paused()
                    || runner.suspended()
                    || runner.stoppedByOrder()
                    || !runner.holdReason().isEmpty()
                    || runner.hasWork()
                    || !runner.queue().jobs().isEmpty()
                    || !runner.queue().plans().isEmpty()
                    || fresh.shiftFor(otherId) != null
                    || fresh.awaitingChoiceFor(otherId)
                    || planningInFlight(owner, otherId)
                    || liveOwnerGoal(other)) {
                continue;
            }
            if (PlanAdmission.admit(
                            fresh.forCompanion(otherId),
                            settings,
                            Initiative.parse(config.get().agent.initiative),
                            other.owner().isPresent())
                    instanceof PlanAdmission.Refused) {
                continue;
            }
            AutonomyFacts otherFacts = facts.build(other, owner, nowMillis, placeService);
            DevelopmentPlan.Resolution otherDevelopment =
                    resolveDevelopment(other, owner, otherId, fresh, otherFacts, settings, nowMillis);
            if (otherDevelopment == null || otherDevelopment.milestone() == null) continue;
            Long until =
                    fresh.cooldownFor(otherId).get(otherDevelopment.milestone().need());
            if (until != null && until > nowMillis) continue;
            DevelopmentPlan.State previous = fresh.developmentFor(otherId);
            if (!java.util.Objects.equals(previous, otherDevelopment.state())) {
                fresh = service().setDevelopment(owner, otherId, otherDevelopment.state());
                brains.logFreeTime(FreeTimeLogEvents.development(
                        owner,
                        other.getUUID(),
                        brains.logSession(other),
                        0L,
                        DevelopmentPlan.goal(otherDevelopment.milestone().id()),
                        otherDevelopment.nextStep(),
                        otherDevelopment.blocker(),
                        otherDevelopment.completed()));
            }
            Shift created = service()
                    .beginShift(
                            owner,
                            otherId,
                            DevelopmentPlan.goal(otherDevelopment.milestone().id()),
                            otherDevelopment.milestone().criteria(),
                            "crew development with " + leader.getName().getString() + ": "
                                    + DevelopmentPlan.goal(
                                            development.milestone().id()),
                            otherDevelopment.milestone().need(),
                            false,
                            nowMillis,
                            nowMillis + minutes * 60_000L)
                    .shiftFor(otherId);
            if (created == null) continue;
            brains.ensureBrain(other);
            requestPlan(owner, other, created.id(), minutes, false);
        }
    }

    /** Whether a companion is free to receive a new autonomous objective branch right now. */
    private static boolean freeForObjective(CompanionEntity body) {
        if (body == null || !body.isAlive() || body.isRemoved() || body.getTarget() != null) return false;
        var runner = body.executionCoordinator();
        return !runner.paused()
                && !runner.suspended()
                && !runner.stoppedByOrder()
                && runner.holdReason().isEmpty()
                && !runner.hasWork()
                && runner.queue().jobs().isEmpty()
                && runner.queue().plans().isEmpty();
    }

    /**
     * Deterministic free, supported, usable cells near the remembered base for one milestone's target block. Cells
     * inside owner places are skipped unless the owner approved that place for autonomous construction, and every
     * candidate respects the live free-time travel and approved-place bounds before the objective is generated.
     */
    private List<BlockPos> developmentPlacementSpots(
            CompanionEntity companion, DevelopmentPlan.Milestone milestone, int wanted) {
        if (wanted <= 0 || !(companion.level() instanceof ServerLevel level)) return List.of();
        UUID owner = companion.ownerUuid();
        if (owner == null) return List.of();
        List<Place> places = placeService.book(companion).all();
        String dimension = level.dimension().identifier().toString();
        Place base = null;
        for (Place place : places) {
            if (place.dimension().equals(dimension) && place.kind() == PlaceKind.HOUSE) {
                base = place;
                break;
            }
        }
        if (base == null) return List.of();
        BlockPos anchor =
                new BlockPos(base.anchor().x(), base.anchor().y(), base.anchor().z());
        Identifier blockId = Identifier.tryParse(milestone.targetItem());
        if (blockId == null || !BuiltInRegistries.BLOCK.containsKey(blockId)) return List.of();
        Block block = BuiltInRegistries.BLOCK.getValue(blockId);
        boolean station = block == Blocks.CRAFTING_TABLE
                || block == Blocks.FURNACE
                || block == Blocks.SMOKER
                || block == Blocks.BLAST_FURNACE
                || block == Blocks.STONECUTTER;
        boolean storage = block == Blocks.CHEST || block == Blocks.TRAPPED_CHEST || block == Blocks.BARREL;
        var policy = AutonomyBounds.Policy.from(config.get().freeTime.toSettings());
        var player = server.getPlayerList().getPlayer(owner);
        List<BlockPos> candidates = new ArrayList<>();
        for (int dx = -6; dx <= 6; dx++) {
            for (int dz = -6; dz <= 6; dz++) {
                int horizontal = dx * dx + dz * dz;
                if (horizontal == 0 || horizontal > 36) continue;
                for (int dy = 0; dy <= 3; dy++) {
                    BlockPos pos = anchor.offset(dx, dy, dz);
                    candidates.add(pos);
                }
            }
        }
        candidates.sort(java.util.Comparator.<BlockPos>comparingInt(pos -> {
                    int dx = pos.getX() - anchor.getX();
                    int dz = pos.getZ() - anchor.getZ();
                    return dx * dx + dz * dz;
                })
                .thenComparingInt(pos -> pos.getY() - anchor.getY())
                .thenComparingInt(BlockPos::getX)
                .thenComparingInt(BlockPos::getZ));
        List<BlockPos> spots = new ArrayList<>();
        for (BlockPos pos : candidates) {
            if (spots.size() >= wanted) break;
            if (!level.hasChunkAt(pos)) continue;
            if (dev.friendai.task.interact.PlaceSpot.problem(level, pos, companion)
                    .isPresent()) continue;
            BlockPos below = pos.below();
            if (!level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)) continue;
            if (dev.friendai.task.interact.PlaceSpot.spotAt(level, pos).isEmpty()) continue;
            if (player != null && !level.mayInteract(player, pos)) continue;
            var point = new Pos(pos.getX(), pos.getY(), pos.getZ());
            if (AutonomyBounds.refusal(policy, places, dimension, point, "place_block") != null) continue;
            Place blocker = PlaceProtection.blocker(places, dimension, point, "place_block", true)
                    .orElse(null);
            if (blocker != null && !namedPlace(policy.buildPlaces(), blocker)) continue;
            if (station && !hasUsableStance(level, pos)) continue;
            if (storage && !passable(level, pos.above())) continue;
            spots.add(pos.immutable());
        }
        return List.copyOf(spots);
    }

    private static boolean namedPlace(List<String> names, Place place) {
        if (names == null || names.isEmpty() || place == null) return false;
        if (names.contains(place.name().strip().toLowerCase(java.util.Locale.ROOT))) return true;
        for (String alias : place.aliases()) {
            if (alias != null && names.contains(alias.strip().toLowerCase(java.util.Locale.ROOT))) return true;
        }
        return false;
    }

    private static boolean hasUsableStance(ServerLevel level, BlockPos station) {
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            BlockPos side = station.relative(direction);
            if (passable(level, side) && passable(level, side.above()) && solid(level, side.below())) {
                return true;
            }
        }
        return false;
    }

    private static boolean passable(ServerLevel level, BlockPos pos) {
        return level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
    }

    private static boolean solid(ServerLevel level, BlockPos pos) {
        var state = level.getBlockState(pos);
        return !state.isAir() && !state.getCollisionShape(level, pos).isEmpty();
    }

    private record VerifiedTemplate(Need need, List<ReflexStep> steps) {}

    /**
     * One unambiguous routine step that can run from verified facts without a model request: crafting the active
     * development milestone's missing item when every ingredient is in hand, or smelting carried raw ore at a nearby
     * furnace with usable fuel. Unsafe, ambiguous or blocked cases return empty and keep the normal planner path.
     */
    private Optional<VerifiedTemplate> verifiedTemplate(
            CompanionEntity companion,
            FreeTime state,
            AutonomyFacts f,
            FreeTimeSettings s,
            DevelopmentPlan.Resolution development) {
        if (!state.wish().isBlank()) return Optional.empty();
        if (!(companion.level() instanceof net.minecraft.server.level.ServerLevel level)) return Optional.empty();
        List<Need> assessed = NeedsAssessor.assess(f, state, s);
        if (assessed.isEmpty() || assessed.getFirst().executor() != Executor.DIRECTOR) return Optional.empty();
        NeedKind first = assessed.getFirst().kind();
        Map<String, Integer> inventory = usableInventory(companion, s);
        if (development != null
                && development.milestone() != null
                && development.milestone().need() == first
                && !development.milestone().targetItem().isBlank()
                && development.milestone().targetCount() > 0) {
            String target = development.milestone().targetItem();
            var matcher = dev.friendai.task.inventory.ItemMatcher.parse(target).orElse(null);
            if (matcher != null && !matcher.label().startsWith("#")) {
                int carried = inventory.getOrDefault(matcher.label(), 0);
                int want = Math.min(64, development.milestone().targetCount());
                if (carried < development.milestone().targetCount()) {
                    int missing =
                            Math.max(1, Math.min(64, development.milestone().targetCount() - carried));
                    try {
                        CraftPlan plan = CraftPlanner.planNew(
                                target,
                                missing,
                                inventory,
                                RecipeIndex.of(level),
                                Stations.available(level, companion));
                        if (plan.ok() && !plan.steps().isEmpty()) {
                            JsonObject args = new JsonObject();
                            args.addProperty("item", target);
                            args.addProperty("count", missing);
                            var step = new ReflexStep("craft_item", args);
                            Need need = new Need(
                                    first,
                                    52,
                                    Executor.DIRECTOR,
                                    "craft " + missing + " " + target + " for "
                                            + development.milestone().goal());
                            List<ReflexStep> steps = List.of(step);
                            if (FreeTimePlanGate.reviewSteps(config.get(), companion, first, steps)
                                    .allowed()) {
                                return Optional.of(new VerifiedTemplate(need, steps));
                            }
                        }
                    } catch (RuntimeException unavailableRecipes) {
                        // A recipe index that cannot be read keeps the normal planning path.
                    }
                }
            }
        }
        if (first == NeedKind.PROCESS
                && Stations.available(level, companion).contains(Station.FURNACE)
                && hasUsableFuel(companion, inventory, s)) {
            String raw = null;
            int rawCount = 0;
            for (String id : List.of("minecraft:raw_iron", "minecraft:raw_gold", "minecraft:raw_copper")) {
                int count = inventory.getOrDefault(id, 0);
                if (count > rawCount) {
                    raw = id;
                    rawCount = count;
                }
            }
            if (raw != null && rawCount > 0) {
                int count = Math.min(4, rawCount);
                JsonObject args = new JsonObject();
                args.addProperty("item", raw);
                args.addProperty("count", count);
                args.addProperty("station", "furnace");
                args.addProperty("wait", true);
                var step = new ReflexStep("smelt_items", args);
                Need need = new Need(
                        NeedKind.PROCESS,
                        52,
                        Executor.DIRECTOR,
                        "smelt " + count + " " + raw + " in the nearby furnace");
                List<ReflexStep> steps = List.of(step);
                if (FreeTimePlanGate.reviewSteps(config.get(), companion, NeedKind.PROCESS, steps)
                        .allowed()) {
                    return Optional.of(new VerifiedTemplate(need, steps));
                }
            }
        }
        return Optional.empty();
    }

    private static Map<String, Integer> usableInventory(CompanionEntity companion, FreeTimeSettings s) {
        Map<String, Integer> held = new LinkedHashMap<>();
        var inv = companion.inventory();
        for (int slot = 0; slot < inv.getContainerSize(); slot++) {
            ItemStack stack = inv.getItem(slot);
            if (stack.isEmpty()) continue;
            held.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), Integer::sum);
        }
        ItemStack hand = companion.getMainHandItem();
        if (!hand.isEmpty()) {
            held.merge(BuiltInRegistries.ITEM.getKey(hand.getItem()).toString(), hand.getCount(), Integer::sum);
        }
        return SpendingFloors.usableInventory(held, companion.materialReserve().asMap(), SpendingFloors.of(s));
    }

    private static boolean hasUsableFuel(
            CompanionEntity companion, Map<String, Integer> inventory, FreeTimeSettings s) {
        var inv = companion.inventory();
        for (int slot = 0; slot < inv.getContainerSize(); slot++) {
            ItemStack stack = inv.getItem(slot);
            if (stack.isEmpty() || !FuelPolicy.isFuel(stack)) continue;
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            if (inventory.getOrDefault(id, 0) > 0) return true;
        }
        return false;
    }

    /** Asks the director, through one brain event, to choose the next activity. */
    void askDirector(UUID owner, CompanionEntity companion, AutonomyFacts f, long nowMillis) {
        CompanionId companionId = companion.companionId().orElseThrow();
        FreeTime state = service().state(owner).forCompanion(companionId);
        FreeTimeSettings s = config.get().freeTime.toSettings();
        List<String> agenda = FreeTimePriority.orderNeeds(NeedsAssessor.assess(f, state, s), state.priority()).stream()
                .map(need -> "- " + need.kind().name() + ": " + need.text() + " (urgency " + need.urgency() + ")")
                .toList();
        service().awaitChoice(owner, companionId);
        awaitingSince.put(new BodyKey(owner, companionId), nowMillis);
        budget(owner, companionId).record(nowMillis);
        DevelopmentPlan.State development = state.developmentFor(companionId);
        String developmentLine = DevelopmentPlan.promptLine(development);
        if (development != null && development.active()) {
            try {
                DevelopmentPlan.Facts devFacts =
                        DevelopmentFactsBuilder.build(crewFacts(companion, owner, nowMillis), f, s, state.priority());
                String roadmap = DevelopmentPlan.roadmapLine(devFacts, development);
                if (!roadmap.isEmpty()) {
                    developmentLine = developmentLine.isBlank() ? roadmap : developmentLine + "\n" + roadmap;
                }
            } catch (RuntimeException unavailable) {
                // A missing facility probe leaves the single active milestone line instead of failing the turn.
            }
        }
        brains.post(
                owner,
                companion.companionId().orElseThrow(),
                new dev.friendai.agent.turn.BrainEvent.FreeTimeShift(
                        agenda,
                        ProgressionLadder.evaluate(f).line(),
                        FreeTimeText.recent(state),
                        state.lessons(),
                        state.wish(),
                        developmentLine,
                        state.priority().active() ? state.priority().label() : ""));
    }

    /**
     * The director's {@code choose_activity}: begins the shift and asks the planner for its plan.
     *
     * @param needName the agenda need the activity serves; empty or unknown falls back to the most urgent one
     */
    public ToolResult choose(
            CompanionEntity companion, String goal, List<String> criteria, String why, int minutes, String needName) {
        return chooseAt(companion, goal, criteria, why, minutes, needName, now());
    }

    ToolResult chooseAt(
            CompanionEntity companion,
            String goal,
            List<String> criteria,
            String why,
            int minutes,
            String needName,
            long now) {
        UUID owner = companion.ownerUuid();
        FreeTime state = service().state(owner);
        if (!state.on()) {
            return ToolResult.error("free time is off; there is nothing to choose");
        }
        CompanionId requester = companion.companionId().orElse(null);
        if (!state.awaitingChoiceFor(requester)) {
            return ToolResult.error(
                    state.shiftFor(requester) != null
                            ? "the free-time activity was already chosen and the shift is running; nothing to choose"
                            : "no free-time activity is waiting to be chosen");
        }
        if (!drives(owner, companion, now)) {
            return ToolResult.error("this companion has no free-time activity waiting for a choice");
        }
        FreeTime bodyState = state.forCompanion(requester);
        if (choiceState(owner, requester, bodyState, true, now) == IdleWatchdog.Choice.STALE_IN_FLIGHT) {
            return ToolResult.error("that free-time choice has expired");
        }
        Optional<String> refused = refusalToStart(companion, false, List.of());
        if (refused.isPresent()) {
            if ("the owner's work comes first".equals(refused.get())
                    || "the owner paused the work".equals(refused.get())
                    || "the owner stopped the work".equals(refused.get())) {
                clearPendingChoice(owner, requester);
            }
            return ToolResult.error(refused.get());
        }
        FreeTimeSettings s = config.get().freeTime.toSettings();
        int length = Math.max(3, Math.min(minutes, s.shiftMinutes()));
        AutonomyFacts f = facts.build(companion, owner, now, placeService);
        List<Need> agenda = NeedsAssessor.assess(f, bodyState, s);
        NeedKind need = NeedsAssessor.kindNamed(needName, agenda);
        if (NeedsAssessor.isBlocked(f, bodyState, need)) {
            return ToolResult.error("that need is cooling down after a recent failure; choose from the current agenda");
        }
        Shift shift = service()
                .beginShift(
                        owner,
                        companion.companionId().orElseThrow(),
                        goal,
                        criteria,
                        why,
                        need,
                        false,
                        now,
                        now + length * 60_000L)
                .shiftFor(requester);
        if (requester != null) {
            awaitingSince.remove(new BodyKey(owner, requester));
            service().clearChoice(owner, requester);
        } else {
            awaitingSince.keySet().removeIf(key -> key.owner().equals(owner));
            service().clearChoice(owner);
        }
        requestPlan(owner, companion, shift.id(), length, false);
        return ToolResult.ok("activity chosen; planning a plan for \"" + goal + "\"");
    }

    /** Asks for the shift's plan; {@code ownerWish} marks a shift that is the owner's own words rather than a need. */
    private void requestPlan(UUID owner, CompanionEntity companion, long shiftId, int minutes, boolean ownerWish) {
        planRequester.request(owner, companion, shiftId, minutes, ownerWish);
    }

    /**
     * The deterministic plan for a shift that is the owner's own wish, or empty when the wish names no work of its own
     * or nothing fixed can carry it out. The shift's need is the general agenda's, so its template would answer a
     * different request; the owner hears why instead of watching unrelated work.
     */
    private Optional<List<ReflexStep>> wishPlan(Shift shift, AutonomyFacts f) {
        // A free-form wish is interpreted by the model through the planner. Guessing a template from words here
        // made a paraphrase pick work the owner never asked for; when no planner answer exists, the shift ends
        // with the honest refusal instead. Deterministic offline activities stay available through the structured
        // director choice.
        return Optional.empty();
    }

    /** The structured fact for the model when the owner's wish could not be turned into a plan at all. */
    private String wishRefusal(Shift shift) {
        return WishPlans.refusal(shift == null ? "" : shift.goal());
    }

    private void interrupt(UUID owner, CompanionEntity companion, Shift shift, Need need, long nowMillis) {
        String reason = "interrupted by " + need.kind().name().toLowerCase(java.util.Locale.ROOT);
        finishShift(owner, companion, shift, false, reason, ShiftStopWhen.WORK_CONFLICTS, nowMillis, true);
        release(companion, shift, "interrupted by free time");
    }

    boolean queueTemplate(
            UUID owner,
            CompanionEntity companion,
            Need need,
            Optional<List<ReflexStep>> steps,
            FreeTimeSettings s,
            long nowMillis,
            boolean ownerGoalActive) {
        return reflexQueue.template(owner, companion, need, steps, s, nowMillis, ownerGoalActive);
    }

    /**
     * Offers an existing deterministic template when planning did not produce a runnable shift.
     */
    private boolean queueFirstTemplate(
            UUID owner,
            CompanionEntity companion,
            AutonomyFacts f,
            FreeTimeSettings s,
            long nowMillis,
            boolean ownerGoalActive) {
        return reflexQueue.firstTemplate(owner, companion, f, s, nowMillis, ownerGoalActive);
    }

    /** Queues a free-time plan with the owner's authority; carries the refusal text when the plan was refused. */
    FreeTimeQueueResult queue(
            UUID owner,
            CompanionEntity companion,
            String goal,
            List<ReflexStep> steps,
            int minutes,
            Map<String, TaskToolDefinition> tools,
            Runnable recordStart) {
        JsonArray array = new JsonArray();
        for (ReflexStep step : steps) {
            JsonObject o = new JsonObject();
            o.addProperty("tool", step.tool());
            o.addProperty("args", step.args().toString());
            array.add(o);
        }
        return queue(owner, companion, goal, array, minutes, tools, recordStart);
    }

    /** As above, with the full normalized plan tree in the {@code queue_add} wire shape. */
    FreeTimeQueueResult queue(
            UUID owner,
            CompanionEntity companion,
            String goal,
            JsonArray steps,
            int minutes,
            Map<String, TaskToolDefinition> tools,
            Runnable recordStart) {
        JsonObject args = new JsonObject();
        args.addProperty("goal", planGoal(goal));
        args.add("steps", steps);
        args.addProperty("priority", -10);
        args.addProperty("on_failure", "stop_plan");
        args.addProperty("time_limit_min", minutes);
        // The shift and the free-time mark are recorded inside the enqueue, before its first job can start: a first
        // step whose factory refuses synchronously then settles this shift instead of reaching the owner as a plan
        // nobody owns, which would trigger a recovery turn and leave the shift reporting a vanished plan.
        ToolResult result = QueueTools.addPlan(
                brains,
                companion,
                ownerCaller(owner),
                args,
                tools,
                false,
                deniedForFreeTime(tools),
                recordStart,
                null,
                planId -> {
                    // The plan exists but its first job has not started, so only a shift that is still waiting for
                    // one may adopt it: a late answer must not re-link a shift that already settled or moved on.
                    FreeTime state = freeTimeService.state(owner);
                    CompanionId body = companion.companionId().orElseThrow();
                    Shift active = state.shiftFor(body);
                    if (active == null || active.planId() != 0 || !body.equals(active.companion())) return;
                    companion.executionCoordinator().markAutonomousPlan(planId);
                    freeTimeService.linkPlan(owner, body, planId);
                },
                // Free time is the companion's own work: it never releases the owner's stop.
                false);
        Matcher matcher = PLAN_ID.matcher(result.content());
        if (result.error() || !matcher.find()) {
            String refusal = result.content() == null ? "" : result.content();
            FriendaiMod.LOGGER.debug("Free-time plan refused: {}", refusal);
            return FreeTimeQueueResult.refused(refusal);
        }
        return FreeTimeQueueResult.queued(Long.parseLong(matcher.group(1)));
    }

    private static String planGoal(String goal) {
        String marked = goal.startsWith(PLAN_PREFIX) ? goal : PLAN_PREFIX + goal;
        return marked.length() > 200 ? marked.substring(0, 200) : marked;
    }

    static Caller ownerCaller(UUID owner) {
        return new Caller(owner, "", AccessLevel.OWNER);
    }

    /**
     * The tools this free-time enqueue must refuse. The permanent rails always apply; while
     * {@code freeTime.allowBuilding} is off every building tool joins them, read at enqueue time so a proposal drafted
     * before the setting changed is refused here rather than run.
     */
    private java.util.Set<String> deniedForFreeTime(Map<String, TaskToolDefinition> tools) {
        Map<String, ToolGroup> groups = new LinkedHashMap<>();
        java.util.Set<String> building = new java.util.HashSet<>();
        tools.forEach((name, definition) -> {
            groups.put(name, definition.catalogMeta().group());
            if (definition.queueTraits().builds()) building.add(name);
        });
        return AutonomousWork.denied(
                DENIED, PlannerScope.buildingTools(groups, building), config.get().freeTime.allowBuilding);
    }

    void onOwnerLeft(UUID owner) {
        wasOnline.put(owner, false);
    }

    /** The owner joined the game: a genuine offline-to-online edge handles every loaded body once. */
    void onOwnerJoined(UUID owner) {
        Boolean before = wasOnline.put(owner, true);
        if (!Boolean.TRUE.equals(before)) {
            onOwnerReturned(owner);
        }
    }

    /**
     * The owner came back online: end every loaded body's running shift (not only the first one visited), start the
     * owner-wide quiet spell once and deliver the away summary once.
     */
    private void onOwnerReturned(UUID owner) {
        long now = now();
        ownerWideActivity.put(owner, now);
        seenOnline.add(owner);
        List<CompanionEntity> bodies = CompanionManager.get(server).loadedForOwner(owner);
        for (CompanionEntity body : bodies) {
            endShift(owner, body, "the owner came back", ShiftStopWhen.OWNER_BACK);
        }
        CompanionEntity speaker = bodies.isEmpty() ? null : bodies.getFirst();
        if (speaker == null) return;
        var player = speaker.owner();
        if (player.isEmpty()) {
            return;
        }
        AwaySummary.Taken taken = AwaySummary.take(service().state(owner));
        if (taken.lines().isEmpty()) {
            return;
        }
        service().update(owner, s -> taken.state());
        List<String> facts = taken.lines().stream()
                .map(FreeTimeText::awayFact)
                .flatMap(Optional::stream)
                .toList();
        if (facts.isEmpty()) return;
        // The facts stay in the log even when no model answer is possible; the model phrases any spoken summary.
        brains.logFreeTime(FreeTimeLogEvents.report(
                owner, speaker.getUUID(), brains.logSession(speaker), 0L, "friendai.freetime.away"));
        brains.post(owner, speaker.companionId().orElse(null), new BrainEvent.AwayReport(facts));
    }

    /** A conversational notice for the brain when the owner is present, else a structured fact for their return. */
    void notice(UUID owner, CompanionEntity companion, BrainEvent event, String awayFact) {
        reporter.notice(owner, companion, event, awayFact);
    }

    /** Facts for one body from the driver's shared cache, for the lookahead adapter. */
    AutonomyFacts factsFor(CompanionEntity companion, UUID owner, long nowMillis) {
        return facts.build(companion, owner, nowMillis, placeService);
    }

    /** One body's view of the owner's free-time state. */
    FreeTime stateFor(UUID owner, CompanionEntity companion) {
        return service().state(owner).forCompanion(companion.companionId().orElse(null));
    }

    /** Whether the owner's quiet spell before a new shift has passed for this body. */
    boolean quietAllows(UUID owner, CompanionEntity companion, long nowMillis) {
        BodyKey key = new BodyKey(owner, companion.companionId().orElse(null));
        return nowMillis - lastOwnerActivity(owner, key, nowMillis)
                >= config.get().freeTime.toSettings().resumeAfterSec() * 1000L;
    }

    /**
     * Milliseconds until this body's idle spell expires, or -1 when free time is already on or the idle conditions do
     * not hold now. A spell already due reports zero, so the same tick's idle start can consume a prepared template.
     */
    long idleSpellRemainingMillis(
            UUID owner,
            CompanionEntity companion,
            boolean ownerGoalActive,
            boolean combat,
            boolean online,
            long nowMillis) {
        FreeTime state = service().state(owner);
        FreeTimeSettings s = config.get().freeTime.toSettings();
        var runner = companion.executionCoordinator();
        if (state.on()
                || !s.enabled()
                || !s.idleStart()
                || Initiative.parse(config.get().agent.initiative) == Initiative.PASSIVE) {
            return -1;
        }
        if (ownerGoalActive
                || runner.hasWork()
                || combat
                || (!online && !s.whileOffline())
                || runner.stoppedByOrder()
                || !wasOnlineThisRun(owner, online)) {
            return -1;
        }
        BodyKey key = new BodyKey(owner, companion.companionId().orElse(null));
        long quietSince =
                Math.max(lastOwnerActivity(owner, key, nowMillis), service().lastEndMillis(owner));
        long dueAt = quietSince + s.idleMinutes() * 60_000L;
        return Math.max(0L, dueAt - nowMillis);
    }

    /**
     * Admits one deterministic template at an idle-start or shift boundary through the existing template queue path,
     * rechecking the live settings, the agenda and the fresh template first. Never speaks.
     */
    boolean admitTemplate(
            CompanionEntity companion, NeedKind kind, Executor executor, long nowMillis, boolean ownerGoalActive) {
        UUID owner = companion.ownerUuid();
        if (owner == null) return false;
        FreeTime current = service().state(owner);
        CompanionId body = companion.companionId().orElse(null);
        if (!current.on() || current.shiftFor(body) != null) return false;
        FreeTimeSettings s = config.get().freeTime.toSettings();
        Initiative ceiling = Initiative.parse(config.get().agent.initiative);
        if (PlanAdmission.admit(current, s, ceiling, companion.owner().isPresent()) instanceof PlanAdmission.Refused) {
            return false;
        }
        AutonomyFacts f = facts.build(companion, owner, nowMillis, placeService);
        List<Need> agenda = NeedsAssessor.assess(f, current.forCompanion(body), s);
        Need need = agenda.stream()
                .filter(candidate -> candidate.kind() == kind && candidate.executor() == executor)
                .findFirst()
                .orElse(null);
        if (need == null) return false;
        Optional<List<ReflexStep>> steps =
                executor == Executor.REFLEX ? ReflexPlans.plan(need, f, s) : ReflexPlans.fallback(need, f);
        if (steps.isEmpty()) return false;
        return reflexQueue.template(owner, companion, need, steps, s, nowMillis, ownerGoalActive);
    }

    /** Wall-clock time: cooldowns and the idle spell are saved and must mean the same after a restart. */
    static long now() {
        return System.currentTimeMillis();
    }
}
