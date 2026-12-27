package dev.friendai.features.acquisition.minecraft.task;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.debug.WorkSet;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.acquisition.minecraft.kit.ExpeditionKit;
import dev.friendai.features.acquisition.minecraft.search.SearchTargets;
import dev.friendai.features.knowledge.search.AbandonPolicy;
import dev.friendai.features.knowledge.search.EscortPolicy;
import dev.friendai.features.knowledge.search.ExpeditionKitPolicy;
import dev.friendai.features.knowledge.search.ExpeditionKitPolicy.Facts;
import dev.friendai.features.knowledge.search.ResourceSearchProfile;
import dev.friendai.features.knowledge.search.SearchHint;
import dev.friendai.features.knowledge.search.SearchLedger;
import dev.friendai.features.knowledge.search.SearchPlanner;
import dev.friendai.features.knowledge.search.SearchSession;
import dev.friendai.features.knowledge.search.StructurePolicy;
import dev.friendai.features.knowledge.search.TargetKind;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.perception.resource.CaveEntranceObservation;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.equipment.Equipment;
import dev.friendai.world.food.Food;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.StructureTags;
import org.jetbrains.annotations.Nullable;

/** Caller-scoped search for one target kind; the engine is shared, only the target data differs. */
public final class SearchResourceTask implements Task {
    public static final String TYPE = "search_resource";
    /** The search work budget can expire away from home; retain a bounded window for the return and cleanup. */
    private static final int RETURN_WAIT_TICKS = 1_200;

    private final TargetKind fixedTarget;
    private final String resource;
    private final String requestedStrategy;
    private final String scope;
    private final String heading;
    private final Caller caller;
    private final ExploreTaskFactory exploreTaskFactory;
    /** The session a checkpoint named; null for a fresh request. */
    private final UUID restoreSessionId;
    /** The cave entrance a checkpoint carried; evidence itself is transient and gone after a reload. */
    private final @Nullable CaveEntranceObservation restoredCaveEntrance;
    /** The entrance this search actually uses, kept so the checkpoint can carry it forward. */
    private @Nullable CaveEntranceObservation caveEntranceUsed;

    private Task driver;
    /** A meal the search is taking before it gives up for hunger; null when it is not eating. */
    private Task eating;

    private SearchSession session;
    private int activeWaitTicks;
    private int admittedWaitLimit;
    private TargetKind target;
    private SearchHint hint;
    private EscortPolicy escort;
    private String summary = "search has not started";
    /**
     * What the source resolution could not cover, kept so a failed result says the list may be incomplete rather than
     * reading as an exhaustive "not here".
     */
    private String coverageNote = "";

    private UUID ownerId;
    private int radius;
    /** The radius the order wanted before any owner-escort cap, so a capped failure can name what was actually searched. */
    private int wantedRadius;
    /** True when the owner-escort rule shrank the radius below what the order asked for. */
    private boolean escortCapped;

    private boolean ownerWasNear;
    private boolean rememberedStructure;
    /** Effect supplies the departure counted; they stay reserved while the stage runs, and stop with it. */
    private Map<String, Integer> kitSupplies = Map.of();

    public SearchResourceTask(String resource, String requestedStrategy, String scope, String heading, Caller caller) {
        this(null, resource, requestedStrategy, scope, heading, caller, ExploreTaskFactory.UNAVAILABLE, null, null);
    }

    public SearchResourceTask(
            String resource,
            String requestedStrategy,
            String scope,
            String heading,
            Caller caller,
            ExploreTaskFactory exploreTaskFactory) {
        this(null, resource, requestedStrategy, scope, heading, caller, exploreTaskFactory, null, null);
    }

    public SearchResourceTask(
            TargetKind target, String requestedStrategy, String scope, String heading, Caller caller) {
        this(target, null, requestedStrategy, scope, heading, caller, ExploreTaskFactory.UNAVAILABLE, null, null);
    }

    public SearchResourceTask(
            TargetKind target,
            String requestedStrategy,
            String scope,
            String heading,
            Caller caller,
            ExploreTaskFactory exploreTaskFactory) {
        this(target, null, requestedStrategy, scope, heading, caller, exploreTaskFactory, null, null);
    }

    /** Rebuilds a checkpointed search that resumes the named session with its remaining budget. */
    public SearchResourceTask(
            TargetKind target,
            String requestedStrategy,
            String scope,
            String heading,
            Caller caller,
            ExploreTaskFactory exploreTaskFactory,
            UUID restoreSessionId) {
        this(target, null, requestedStrategy, scope, heading, caller, exploreTaskFactory, restoreSessionId, null);
    }

    /** Rebuilds a checkpointed search, including the cave entrance the checkpoint carried. */
    public SearchResourceTask(
            TargetKind target,
            String requestedStrategy,
            String scope,
            String heading,
            Caller caller,
            ExploreTaskFactory exploreTaskFactory,
            UUID restoreSessionId,
            @Nullable CaveEntranceObservation restoredCaveEntrance) {
        this(
                target,
                null,
                requestedStrategy,
                scope,
                heading,
                caller,
                exploreTaskFactory,
                restoreSessionId,
                restoredCaveEntrance);
    }

    private SearchResourceTask(
            TargetKind target,
            String resource,
            String requestedStrategy,
            String scope,
            String heading,
            Caller caller,
            ExploreTaskFactory exploreTaskFactory,
            UUID restoreSessionId,
            @Nullable CaveEntranceObservation restoredCaveEntrance) {
        this.fixedTarget = target;
        this.resource = resource;
        this.requestedStrategy = requestedStrategy == null ? "auto" : requestedStrategy;
        this.scope = scope == null ? "local" : scope;
        this.heading = heading;
        this.caller = caller;
        this.exploreTaskFactory = exploreTaskFactory;
        this.restoreSessionId = restoreSessionId;
        this.restoredCaveEntrance = restoredCaveEntrance;
    }

    /**
     * One side-effect-free kit preflight for a planned resource search: the same target resolution, strategy choice,
     * stage and policy check the task's own start will make, so plan admission can prepare supplies or refuse before
     * queueing a trip that would fail on its first tick. {@code blocker} names a search-level refusal (unknown target,
     * unsupported strategy, no cave entrance); {@code problems} carries the departure kit gaps.
     */
    public record KitPreflight(
            ExpeditionKitPolicy.Stage stage,
            boolean expedition,
            Set<String> targetBlocks,
            List<String> problems,
            ExpeditionKitPolicy.PickaxeShortfall pickaxe,
            String blocker) {
        public KitPreflight {
            targetBlocks = Set.copyOf(targetBlocks == null ? Set.of() : targetBlocks);
            problems = List.copyOf(problems == null ? List.of() : problems);
            blocker = blocker == null ? "" : blocker;
        }

        public boolean hasBlocker() {
            return !blocker.isBlank();
        }

        public boolean ready() {
            return blocker.isBlank() && problems.isEmpty();
        }
    }

    /** The kit needs of one planned resource search, computed without equipping, reserving, spending or moving. */
    public static KitPreflight preflightKit(
            TaskContext context, String resource, String requestedStrategy, String scope) {
        String scopeName = scope == null || scope.isBlank() ? "local" : scope.strip();
        if (!scopeName.equals("local") && !scopeName.equals("expedition")) {
            return new KitPreflight(null, false, Set.of(), List.of(), null, "scope must be local or expedition");
        }
        boolean expedition = scopeName.equals("expedition");
        SearchTargets.Resolution resolved = SearchTargets.resolve(context, "resource", resource);
        if (!resolved.ok()) {
            return new KitPreflight(null, expedition, Set.of(), List.of(), null, resolved.error());
        }
        TargetKind target = resolved.kind();
        String dimension = context.level().dimension().identifier().toString();
        ResourceSearchProfile profile = profile(target, dimension);
        if (profile.strategies().isEmpty()) {
            return new KitPreflight(
                    null,
                    expedition,
                    Set.of(),
                    List.of(),
                    null,
                    "no search strategy for " + target.label() + " in " + dimension);
        }
        boolean shallow = profile.shallowStone();
        String strategyName = requestedStrategy == null || requestedStrategy.isBlank() ? "auto" : requestedStrategy;
        boolean automatic = strategyName.equalsIgnoreCase("auto");
        ResourceSearchProfile.Strategy strategy;
        if (target instanceof TargetKind.BlockFamily && automatic) {
            strategy = automaticStrategy(context, profile);
        } else if (target instanceof TargetKind.BlockFamily) {
            try {
                strategy = ResourceSearchProfile.Strategy.valueOf(strategyName.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException invalid) {
                return new KitPreflight(
                        null, expedition, Set.of(), List.of(), null, "unknown search strategy: " + strategyName);
            }
        } else {
            strategy = ResourceSearchProfile.Strategy.SURFACE;
        }
        if (!profile.allows(dimension, strategy)) {
            return new KitPreflight(
                    null,
                    expedition,
                    Set.of(),
                    List.of(),
                    null,
                    "unsupported search strategy " + strategy.name().toLowerCase(Locale.ROOT) + " for "
                            + target.label());
        }
        Set<String> targetBlocks = target instanceof TargetKind.BlockFamily family ? family.blockIds() : Set.of();
        ExpeditionKit kit = new ExpeditionKit(context.companion(), targetBlocks);
        CaveEntranceObservation caveEntrance = null;
        if (automatic && strategy == ResourceSearchProfile.Strategy.MINE) {
            boolean suitable =
                    ExpeditionKitPolicy.hasPickaxe(kitStage(context, target, strategy, shallow), kit.facts(expedition));
            if (!suitable && profile.allows(dimension, ResourceSearchProfile.Strategy.CAVE)) {
                caveEntrance = context.resources().observedCaveEntrances(context.companion()).stream()
                        .findFirst()
                        .orElse(null);
            }
            strategy = profile.whenPickaxeMissing(strategy, suitable, caveEntrance != null);
        }
        if (strategy == ResourceSearchProfile.Strategy.CAVE && caveEntrance == null) {
            caveEntrance = context.resources().observedCaveEntrances(context.companion()).stream()
                    .findFirst()
                    .orElse(null);
            if (caveEntrance == null) {
                return new KitPreflight(
                        null,
                        expedition,
                        targetBlocks,
                        List.of(),
                        null,
                        "no directly observed cave entrance is available for this search");
            }
        }
        ExpeditionKitPolicy.Stage stage = kitStage(context, target, strategy, shallow);
        Facts facts = kit.facts(expedition);
        List<String> problems = kit.problems(stage, expedition);
        ExpeditionKitPolicy.PickaxeShortfall pickaxe = ExpeditionKitPolicy.pickaxeShortfall(stage, facts);
        return new KitPreflight(stage, expedition, targetBlocks, problems, pickaxe, "");
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public boolean hasTimeout() {
        return false;
    }

    @Override
    public void start(TaskContext context) {
        var owner = context.companion().ownerUuid();
        if (owner == null || caller == null || caller.access().ordinal() < AccessLevel.TRUSTED.ordinal())
            throw new IllegalArgumentException("resource search is unavailable to this caller");
        // The eye of ender is spent only after every gate below accepts the search and the ledger has decided that
        // this is a new session: a refused order must not cost the clue, and a resumed one must not spend a second.
        var policy = context.resourceSearchSettings();
        var ledger = context.ownerKnowledge().searchLedger();
        if (!scope.equals("local") && !scope.equals("expedition"))
            throw new IllegalArgumentException("scope must be local or expedition");
        boolean expedition = scope.equals("expedition");
        if (expedition && (caller == null || caller.access() != AccessLevel.OWNER || !policy.allowExpeditions())) {
            throw new IllegalArgumentException("expeditions are disabled or owner-only");
        }
        if (expedition && !policy.chunkLoadingEnabled())
            throw new IllegalArgumentException("expeditions require companion chunk loading to be enabled");
        if (fixedTarget != null) {
            target = fixedTarget;
        } else {
            SearchTargets.Resolution resolved = SearchTargets.resolve(context, "resource", resource);
            if (!resolved.ok()) {
                summary = resolved.error();
                return;
            }
            target = resolved.kind();
            coverageNote = resolved.note();
        }
        String dimension = context.level().dimension().identifier().toString();
        ResourceSearchProfile profile = profile(target, dimension);
        if (profile.strategies().isEmpty()) {
            summary = "no search strategy for " + target.label() + " in " + dimension;
            return;
        }
        boolean shallow = profile.shallowStone();
        ResourceSearchProfile.Strategy strategy = target instanceof TargetKind.BlockFamily
                ? chooseStrategy(context, profile)
                : ResourceSearchProfile.Strategy.SURFACE;
        if (!profile.allows(dimension, strategy)) {
            summary = "unsupported search strategy " + strategy.name().toLowerCase(Locale.ROOT) + " for "
                    + target.label();
            return;
        }
        Set<String> targetBlocks = target instanceof TargetKind.BlockFamily family ? family.blockIds() : Set.of();
        ExpeditionKit kit = new ExpeditionKit(context.companion(), targetBlocks);
        CaveEntranceObservation caveEntrance = null;
        boolean automatic = requestedStrategy.equalsIgnoreCase("auto");
        if (automatic && strategy == ResourceSearchProfile.Strategy.MINE) {
            // A mine the carried pickaxe cannot finish is not the only route: a known cave reaches the same depth
            // with a stone tool, and that is what a player would take. Without one the mine stays and the kit gate
            // names the missing pickaxe.
            boolean suitable =
                    ExpeditionKitPolicy.hasPickaxe(kitStage(context, target, strategy, shallow), kit.facts(expedition));
            if (!suitable && profile.allows(dimension, ResourceSearchProfile.Strategy.CAVE)) {
                caveEntrance = context.resources().observedCaveEntrances(context.companion()).stream()
                        .findFirst()
                        .orElse(null);
            }
            strategy = profile.whenPickaxeMissing(strategy, suitable, caveEntrance != null);
        }
        if (strategy == ResourceSearchProfile.Strategy.CAVE && caveEntrance == null) {
            caveEntrance = context.resources().observedCaveEntrances(context.companion()).stream()
                    .findFirst()
                    .orElse(null);
            // Entrance evidence is transient and gone after a reload; the checkpoint carries the one the search
            // already accepted, so a restored cave search resumes instead of failing on its first tick.
            if (caveEntrance == null) caveEntrance = restoredCaveEntrance;
            if (caveEntrance == null) {
                summary = "no directly observed cave entrance is available for this search";
                return;
            }
        }
        ExpeditionKitPolicy.Stage kitStage = kitStage(context, target, strategy, shallow);
        if (kit.wouldWearBetter(kitStage)) {
            // The bag holds armor the stage would wear: put it on before judging the kit, the way a player would.
            Equipment.equipBestArmor(context.companion(), ExpeditionKitPolicy.relevantEnchantments(kitStage));
        }
        List<String> kitProblems = kit.problems(kitStage, expedition);
        if (!kitProblems.isEmpty()) {
            summary = "not ready for resource search: " + ExpeditionKitPolicy.refusal(kitProblems);
            return;
        }
        if (strategy == ResourceSearchProfile.Strategy.CAVE && target instanceof TargetKind.BlockFamily family) {
            // A cave scan is only useful when its unsuccessful end can hand over to mining; otherwise it would spend
            // a session and finish with no usable outcome, so refuse the leg before a session is acquired.
            String fallbackRefusal = caveFallbackRefusal(profile, dimension, family, kit, expedition, shallow);
            if (!fallbackRefusal.isEmpty()) {
                summary = "not ready for resource search: cave search for " + target.label()
                        + " has no mining fallback: " + fallbackRefusal;
                return;
            }
        }
        kitSupplies = kit.suppliesToKeep(kitStage);
        radius = expedition ? policy.expeditionRadius() : policy.localRadius();
        int ticks = expedition ? policy.expeditionTicks() : policy.localTicks();
        int excavationLimit = shallow ? 24 : 128;
        SearchSession.Limits requested = new SearchSession.Limits(radius, radius * 4.0, ticks, excavationLimit);
        Pos here = position(context);
        long now = context.level().getServer().overworld().getGameTime();
        SearchSession resumed = restoreSessionId == null
                ? null
                : ledger.resume(restoreSessionId, owner, dimension, target.identity(), now);
        String recoveryNote;
        if (resumed != null) {
            session = resumed;
            session.clampLimits(requested);
            recoveryNote = "resumed after restart with its spent budget";
        } else {
            SearchLedger.Admission admission =
                    ledger.acquire(owner, dimension, target.identity(), now, requested, here);
            session = admission.session();
            session.clampLimits(requested);
            boolean fresh = !admission.resumed();
            recoveryNote = restoreSessionId != null
                    ? "the interrupted search could not be resumed exactly; continuing under the ordinary budget"
                    : admission.resumed() ? "continuing the interrupted trip with its spent budget" : "";
            // Only a genuinely new session spends the clue: an admitted resume already has the hint it stored.
            if (fresh) useStrongholdClue(context, owner);
        }
        // A resumed trip returns to the base it started from, not to wherever the restart put the companion.
        Pos base = resumed == null ? null : session.snapshot().origin();
        boolean resumeReturn = resumed != null && session.snapshot().phase() == SearchSession.Phase.RETURN;
        radius = Math.min(radius, session.snapshot().limits().radius());
        wantedRadius = radius;
        hint = context.searchHints().get(owner, now).orElse(null);
        escort = new EscortPolicy(policy.escort());
        // Apply the owner-escort cap before the first leg is chosen: otherwise a CAVE/MINE child is created at the
        // full local radius, and the per-tick clamp shrinks only the session, leaving the running leg unsynchronized.
        if (!expedition) {
            int capped = initialEscortRadius(context, radius);
            escortCapped = capped < radius;
            radius = capped;
        }
        caveEntranceUsed = caveEntrance;
        SearchSession.Snapshot admitted = session.snapshot();
        int remainingWork = Math.toIntExact(Math.max(0, admitted.limits().ticks() - admitted.spentTicks()));
        admittedWaitLimit = remainingWork + RETURN_WAIT_TICKS;
        activeWaitTicks = 0;
        driver = new ResourceSearchDriver(
                session,
                target,
                profile,
                radius,
                expedition,
                strategy,
                heading,
                caveEntrance,
                hint,
                false,
                exploreTaskFactory,
                base,
                resumeReturn,
                recoveryNote);
        ownerId = owner;
        driver.start(context);
    }

    /**
     * The radius the first leg may use under the owner escort. A nearby owner caps it to the sight radius; a distant
     * owner and an autonomous body keep the wanted radius. The per-tick {@link EscortPolicy} still refines later.
     */
    private int initialEscortRadius(TaskContext context, int wanted) {
        ServerPlayer owner = context.level().getServer().getPlayerList().getPlayer(ownerId);
        boolean ownerOnline = owner != null;
        boolean autonomous = context.autonomous();
        if (!ownerOnline || autonomous) return wanted;
        boolean sameDimension = owner.level()
                .dimension()
                .identifier()
                .equals(context.level().dimension().identifier());
        if (!sameDimension) return wanted;
        double distance = owner.position().distanceTo(context.companion().position());
        EscortPolicy.Decision decision =
                escort.decide(new EscortPolicy.Input(true, false, true, distance, false, false, wanted, false));
        return decision.radiusCap() > 0 ? Math.min(wanted, decision.radiusCap()) : wanted;
    }

    @Override
    public TaskStatus tick(TaskContext context) {
        if (driver == null || session == null) return TaskStatus.FAILED;
        activeWaitTicks++;
        ServerPlayer owner = context.level().getServer().getPlayerList().getPlayer(ownerId);
        boolean ownerOnline = owner != null;
        boolean autonomous = context.autonomous();
        if (!ownerId.equals(context.companion().ownerUuid()) || (!ownerOnline && !autonomous)) {
            stop(context);
            session.interrupt();
            summary = "search interrupted because the owner is unavailable";
            return TaskStatus.FAILED;
        }
        boolean sameDimension = ownerOnline
                && owner.level()
                        .dimension()
                        .identifier()
                        .equals(context.level().dimension().identifier());
        boolean ownerInCurrentDimension = !ownerOnline || sameDimension;
        // Night is a risk the companion takes on its own time. An owner-ordered trip keeps going: a player does not
        // cancel a search because the sun went down, and an autonomous body still needs the shelter rule.
        boolean nightRisk = context.level().isDarkOutside() && autonomous;
        var abandon = AbandonPolicy.check(new AbandonPolicy.Facts(
                context.companion().getHealth(),
                context.companion().getMaxHealth(),
                context.foodLevel(),
                nightRisk,
                !context.level().canSeeSky(context.companion().blockPosition()),
                ownerOnline || autonomous,
                ownerInCurrentDimension));
        if (abandon.isPresent()) {
            // Hunger is not a reason to give up while the bag has food: a player eats and carries on.
            if (abandon.get() == AbandonPolicy.Reason.HUNGER && eatForHunger(context)) {
                return TaskStatus.RUNNING;
            }
            stop(context);
            session.interrupt();
            summary = abandon.get().text();
            return TaskStatus.FAILED;
        }
        double ownerDistance =
                ownerOnline ? owner.position().distanceTo(context.companion().position()) : Double.MAX_VALUE;
        String dimension = context.level().dimension().identifier().toString();
        var ledger = context.ownerKnowledge().searchLedger();
        boolean asked = ledger.asked(ownerId, dimension, target.identity());
        if (!ownerOnline && autonomous && !asked) {
            noteAutonomous(context, "free time: searching for " + target.label() + " on its own", dimension);
        }
        boolean holding = driver instanceof ResourceSearchDriver search && search.holding();
        EscortPolicy.Decision decision = scope.equals("expedition")
                ? new EscortPolicy.Decision(EscortPolicy.Action.NONE, radius, "")
                : escort.decide(new EscortPolicy.Input(
                        ownerOnline,
                        autonomous,
                        sameDimension,
                        ownerDistance,
                        ownerWasNear,
                        holding,
                        radius,
                        asked,
                        // An owner's own order is explicit: when the escort would shrink it, ask once instead of a
                        // silent cap. A guest's or a sibling's request keeps the quiet cap.
                        caller != null && caller.access() == AccessLevel.OWNER));
        switch (decision.action()) {
            case WAIT -> {
                if (!(driver instanceof ResourceSearchDriver search)) return TaskStatus.FAILED;
                if (!search.holding()) {
                    search.holdForOwner(context, decision.message());
                    context.companion().facing().lookAt(owner, 2);
                }
                summary = search.resultSummary();
                return TaskStatus.RUNNING;
            }
            case CAP_RADIUS -> {
                resume();
                clampRadius(decision.radiusCap());
            }
            case ASK_ONCE -> {
                resume();
                clampRadius(decision.radiusCap());
                askOnce(context, decision.message(), dimension);
            }
            case AUTONOMOUS -> {
                resume();
                noteAutonomous(context, decision.message(), dimension);
            }
            case NONE -> resume();
        }
        ownerWasNear = decision.action() == EscortPolicy.Action.WAIT
                || (ownerOnline && ownerDistance <= escort.config().sightRadius());
        TaskStatus status = driver.tick(context);
        summary = driver.resultSummary();
        if (status == TaskStatus.FAILED && !coverageNote.isEmpty()) {
            summary = summary + " (" + coverageNote + ")";
        }
        if (status == TaskStatus.FAILED) {
            String capped = escortCapNote(escortCapped, radius, wantedRadius);
            if (!capped.isEmpty()) summary = summary + " (" + capped + ")";
            // A wood search that saw leaves but no trunk: name the near tree as approach evidence, never as a find.
            var seen = context.resources() == null
                    ? java.util.Map.<net.minecraft.core.BlockPos, String>of()
                    : context.resources().confirmedRecentBlockIds(context.companion(), radius);
            dev.friendai.features.knowledge.search.CanopyEvidence.approachNote(target.coverageKey(), seen)
                    .ifPresent(note -> {
                        if (!summary.contains(note)) summary = summary + " (" + note + ")";
                    });
        }
        if (status == TaskStatus.SUCCESS && target instanceof TargetKind.Structure structure && !rememberedStructure) {
            rememberedStructure = true;
            remember(structure, context);
        }
        return status;
    }

    @Override
    public int waitingTicks() {
        return admittedWaitLimit > 0 ? activeWaitTicks : -1;
    }

    @Override
    public int waitingLimitTicks() {
        return admittedWaitLimit;
    }

    @Override
    public java.util.List<WorkSet> debugWorkSets() {
        return driver == null ? java.util.List.of() : driver.debugWorkSets();
    }

    /**
     * The effect supply this departure asked the owner to bring stays reserved while the stage is claimed: a milk
     * bucket or a potion the checklist counted is not drunk for a lesser reason by a routine job. The reserve
     * releases itself when this task stops.
     */
    @Override
    public Map<String, Integer> materialNeeds(TaskContext context) {
        return kitSupplies;
    }

    @Override
    public java.util.Map<String, Integer> travelMaterialNeeds(TaskContext context) {
        return driver == null ? java.util.Map.of() : driver.travelMaterialNeeds(context);
    }

    @Override
    public dev.friendai.task.Task cleanupAfterCancel(TaskContext context) {
        return driver == null ? null : driver.cleanupAfterCancel(context);
    }

    /** A structure seen by its markers becomes one landmark place, so a later search can travel to it. */
    private void remember(TargetKind.Structure structure, TaskContext context) {
        if (caller == null || context.companion().ownerUuid() == null) return;
        String dimension = context.level().dimension().identifier().toString();
        String shortId = structure.id().substring(structure.id().indexOf(':') + 1);
        String name = "structure " + shortId;
        try {
            var book = context.placeService().book(context.companion());
            if (book.find(name, dimension).isPresent()) return;
            var at = context.companion().blockPosition();
            context.placeService()
                    .remember(
                            context.companion(),
                            caller,
                            new dev.friendai.foundation.places.PlaceValues(
                                    name,
                                    dev.friendai.foundation.places.PlaceKind.LANDMARK,
                                    "",
                                    dimension,
                                    new dev.friendai.foundation.spatial.Pos(at.getX(), at.getY(), at.getZ()),
                                    64,
                                    java.util.Set.of(),
                                    dev.friendai.foundation.places.PlaceSource.STRUCTURE,
                                    caller.uuid(),
                                    "seen by its marker blocks"),
                            context.level().getGameTime());
        } catch (RuntimeException fullOrInvalid) {
            // A full place book must not turn a successful search into a failure.
        }
    }

    /**
     * An eye of ender is a clue, not a find: it is consumed once to steer the search toward the stronghold, and its
     * direction is stored as a short-lived hint. No coordinate is returned or reported as a structure.
     */
    private void useStrongholdClue(TaskContext context, UUID owner) {
        if (!(fixedTarget instanceof TargetKind.Structure structure)
                || !structure.id().equals("minecraft:stronghold")) {
            return;
        }
        var matcher = ItemMatcher.parse("minecraft:ender_eye").orElse(null);
        if (matcher == null || InventoryOps.count(context.companion().inventory(), matcher) < 1) return;
        var level = (net.minecraft.server.level.ServerLevel) context.level();
        var at = context.companion().blockPosition();
        var found = level.findNearestMapStructure(StructureTags.EYE_OF_ENDER_LOCATED, at, 1_000, true);
        if (found == null) {
            // No heading can be derived, so the eye is not spent; the result stays honest about the missing clue.
            context.decision(
                    dev.friendai.foundation.diagnostics.LogEvents.RESOURCE_DECISION,
                    "stronghold_clue_unavailable",
                    Map.of("item", "minecraft:ender_eye"));
            return;
        }
        InventoryOps.remove(context.companion().inventory(), matcher, 1);
        SearchPlanner.Heading direction = dev.friendai.features.knowledge.search.StrongholdClue.heading(
                new dev.friendai.foundation.spatial.Pos(at.getX(), at.getY(), at.getZ()),
                new dev.friendai.foundation.spatial.Pos(found.getX(), found.getY(), found.getZ()));
        context.searchHints()
                .put(
                        owner,
                        SearchHint.create(
                                direction,
                                "",
                                "",
                                null,
                                0,
                                "the eye of ender points this way",
                                context.level().getGameTime()));
    }

    private void resume() {
        if (driver instanceof ResourceSearchDriver search) search.resumeAfterOwner();
    }

    /**
     * The actionable suffix a failed search carries when the owner-escort rule shrank it below what the order asked
     * for: the area actually covered and how to cover the rest, instead of a bare "not found". Empty when the search
     * ran at the requested radius (nothing was withheld) or failed for another reason.
     */
    static String escortCapNote(boolean escortCapped, int searchedRadius, int requestedRadius) {
        if (!escortCapped || searchedRadius >= requestedRadius || searchedRadius < 1) return "";
        return "searched " + searchedRadius + " of the " + requestedRadius
                + " blocks requested, because the owner stays in sight; widen the search or send it out alone to cover"
                + " the rest";
    }

    private void clampRadius(int cap) {
        if (cap <= 0) return;
        var snapshot = session.snapshot();
        if (snapshot.limits().radius() <= cap) return;
        session.clampLimits(new SearchSession.Limits(
                cap,
                Math.min(snapshot.limits().travelBlocks(), cap * 4.0),
                snapshot.limits().ticks(),
                snapshot.limits().excavationBlocks()));
        radius = Math.min(radius, cap);
    }

    private void askOnce(TaskContext context, String message, String dimension) {
        if (message == null || message.isBlank()) return;
        var ledger = context.ownerKnowledge().searchLedger();
        if (ledger.asked(ownerId, dimension, target.identity())) return;
        ledger.markAsked(ownerId, dimension, target.identity());
        context.postWorldNotice(ownerId, message);
    }

    /**
     * Records one routine autonomous status line — free time searching on its own, with nobody to ask — in the task's
     * structured log instead of posting a world notice. The line is context the model does not have to answer; a
     * notice would start a paid turn whose answer can only be silence, and its stale free-time history would invite
     * a second activity choice while one is already running or settled.
     */
    private void noteAutonomous(TaskContext context, String message, String dimension) {
        if (message == null || message.isBlank()) return;
        var ledger = context.ownerKnowledge().searchLedger();
        if (ledger.asked(ownerId, dimension, target.identity())) return;
        ledger.markAsked(ownerId, dimension, target.identity());
        context.decision(
                dev.friendai.foundation.diagnostics.LogEvents.RESOURCE_DECISION,
                "search_autonomous",
                Map.of("message", message, "target", target.identity()));
    }

    @Override
    public void stop(TaskContext context) {
        if (driver != null) driver.stop(context);
        if (eating != null) {
            eating.stop(context);
            eating = null;
        }
        if (session != null && !session.terminal()) session.interrupt();
    }

    /**
     * Whether the search is eating instead of abandoning for hunger. One meal per call, then the next tick rechecks:
     * a small item is followed by another until the body is out of the abandon threshold, and no safe food at all
     * lets the ordinary hunger stop speak.
     */
    private boolean eatForHunger(TaskContext context) {
        if (eating == null) {
            int slot = Food.choose(context.companion(), false).orElse(-1);
            if (slot < 0) {
                return false;
            }
            var stack = context.companion().inventory().getItem(slot);
            if (stack.isEmpty() || stack.get(net.minecraft.core.component.DataComponents.FOOD) == null) {
                return false;
            }
            eating = context.eatTask(stack.getItem());
            eating.start(context);
        }
        TaskStatus status = eating.tick(context);
        if (status == TaskStatus.RUNNING) {
            summary = "eating before continuing the search";
            return true;
        }
        eating = null;
        if (status == TaskStatus.SUCCESS) {
            summary = "ate before continuing the search";
            return true;
        }
        return false;
    }

    @Override
    public String describe() {
        TargetKind effective = target == null ? fixedTarget : target;
        return "searching for " + (effective == null ? resource : effective.label());
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public String saveData() {
        if (driver == null || session == null || target == null || caller == null || caller.uuid() == null) return null;
        SearchSession.Snapshot snapshot = session.snapshot();
        // A live search (and one a reload interrupted) gets a checkpoint; a completed or failed search must not
        // come back from the save with a spent budget, and a deliberate stop has no interrupted leg to resume.
        if (snapshot.phase() == SearchSession.Phase.COMPLETE || snapshot.phase() == SearchSession.Phase.FAILED)
            return null;
        if (snapshot.phase() == SearchSession.Phase.INTERRUPTED && !session.resumable()) return null;
        return new Saved(target, requestedStrategy, scope, heading, caller.uuid(), snapshot.id(), caveEntranceUsed)
                .encode();
    }

    /**
     * The bounded checkpoint a restart resumes: which search, by which actor, and the exact session whose spent
     * budget and origin must continue. Deliberately no access level, no journey and no lease: all three are
     * re-derived from current data before the restored task may act.
     */
    public record Saved(
            TargetKind target,
            String strategy,
            String scope,
            String heading,
            UUID principal,
            UUID session,
            @Nullable CaveEntranceObservation caveEntrance) {
        static final int VERSION = 2;
        static final int MAX_LENGTH = 8_192;

        /** A checkpoint written before the cave entrance was carried. */
        public Saved(TargetKind target, String strategy, String scope, String heading, UUID principal, UUID session) {
            this(target, strategy, scope, heading, principal, session, null);
        }

        String encode() {
            JsonObject json = new JsonObject();
            json.addProperty("v", VERSION);
            json.add("target", target.toJson());
            json.addProperty("strategy", strategy);
            json.addProperty("scope", scope);
            if (heading != null && !heading.isBlank()) json.addProperty("heading", heading);
            json.addProperty("principal", principal.toString());
            json.addProperty("session", session.toString());
            if (caveEntrance != null) {
                JsonObject cave = new JsonObject();
                cave.addProperty("dimension", caveEntrance.dimension());
                cave.add("approach", pos(caveEntrance.approach()));
                cave.add("opening", pos(caveEntrance.opening()));
                cave.add("interior", pos(caveEntrance.interior()));
                cave.addProperty("tick", caveEntrance.observedTick());
                json.add("caveEntrance", cave);
            }
            String encoded = json.toString();
            return encoded.length() <= MAX_LENGTH ? encoded : null;
        }

        private static JsonObject pos(Pos value) {
            JsonObject json = new JsonObject();
            json.addProperty("x", value.x());
            json.addProperty("y", value.y());
            json.addProperty("z", value.z());
            return json;
        }

        private static Pos pos(JsonObject json) {
            return new Pos(
                    json.get("x").getAsInt(),
                    json.get("y").getAsInt(),
                    json.get("z").getAsInt());
        }

        private static CaveEntranceObservation caveEntrance(JsonObject json) {
            if (!json.has("caveEntrance") || !json.get("caveEntrance").isJsonObject()) return null;
            JsonObject cave = json.getAsJsonObject("caveEntrance");
            return new CaveEntranceObservation(
                    cave.get("dimension").getAsString(),
                    pos(cave.getAsJsonObject("approach")),
                    pos(cave.getAsJsonObject("opening")),
                    pos(cave.getAsJsonObject("interior")),
                    cave.get("tick").getAsLong());
        }

        /** Returns empty for malformed, oversized or unknown-version data; the job is then retried from its args. */
        public static java.util.Optional<Saved> decode(String data) {
            if (data == null || data.isBlank() || data.length() > MAX_LENGTH) return java.util.Optional.empty();
            try {
                JsonObject json = JsonParser.parseString(data).getAsJsonObject();
                // Version 1 checkpoints are still readable: they simply carry no cave entrance.
                if (!json.has("v") || json.get("v").getAsInt() > VERSION) return java.util.Optional.empty();
                TargetKind target = TargetKind.parse(json.getAsJsonObject("target"));
                UUID principal = UUID.fromString(json.get("principal").getAsString());
                UUID session = UUID.fromString(json.get("session").getAsString());
                String heading = json.has("heading") && !json.get("heading").isJsonNull()
                        ? json.get("heading").getAsString()
                        : null;
                return java.util.Optional.of(new Saved(
                        target,
                        text(json, "strategy", "auto"),
                        text(json, "scope", "local"),
                        heading,
                        principal,
                        session,
                        caveEntrance(json)));
            } catch (RuntimeException invalid) {
                return java.util.Optional.empty();
            }
        }

        private static String text(JsonObject json, String field, String fallback) {
            return json.has(field) && !json.get(field).isJsonNull()
                    ? json.get(field).getAsString()
                    : fallback;
        }
    }

    private static ResourceSearchProfile profile(TargetKind target, String dimension) {
        if (target instanceof TargetKind.BlockFamily family) return family.profile();
        return new ResourceSearchProfile(
                target.coverageKey(),
                Set.of(dimension),
                OptionalInt.empty(),
                Set.of(ResourceSearchProfile.Strategy.SURFACE));
    }

    private ResourceSearchProfile.Strategy chooseStrategy(TaskContext context, ResourceSearchProfile profile) {
        if (!requestedStrategy.equalsIgnoreCase("auto")) {
            try {
                return ResourceSearchProfile.Strategy.valueOf(requestedStrategy.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("unknown search strategy: " + requestedStrategy);
            }
        }
        return automaticStrategy(context, profile);
    }

    private static ResourceSearchProfile.Strategy automaticStrategy(
            TaskContext context, ResourceSearchProfile profile) {
        var at = context.companion().blockPosition();
        return profile.autoStrategy(at.getY(), !context.level().canSeeSky(at));
    }

    private static Pos position(TaskContext context) {
        var pos = context.companion().blockPosition();
        return new Pos(pos.getX(), pos.getY(), pos.getZ());
    }

    /**
     * The stage the departure is checked for: the strategy's own work plus the dimension's hazards. A Nether
     * expedition also needs fire resistance, an ocean structure water breathing, and a mine its pickaxe and light.
     */
    private static ExpeditionKitPolicy.Stage kitStage(
            TaskContext context, TargetKind target, ResourceSearchProfile.Strategy strategy, boolean shallow) {
        if (strategy == ResourceSearchProfile.Strategy.MINE) {
            return shallow ? ExpeditionKitPolicy.Stage.MINE_SHALLOW : ExpeditionKitPolicy.Stage.MINE_DEEP;
        }
        String dimension = context.level().dimension().identifier().toString();
        if (dimension.equals(StructurePolicy.NETHER)) {
            return ExpeditionKitPolicy.Stage.NETHER;
        }
        if (target instanceof TargetKind.Structure structure && structure.id().equals("minecraft:ocean_monument")) {
            return ExpeditionKitPolicy.Stage.OCEAN;
        }
        return strategy == ResourceSearchProfile.Strategy.CAVE
                ? ExpeditionKitPolicy.Stage.CAVE
                : ExpeditionKitPolicy.Stage.SURFACE;
    }

    /** Why a cave search cannot hand over to mining when its scan finds nothing, or empty when it can. */
    private static String caveFallbackRefusal(
            ResourceSearchProfile profile,
            String dimension,
            TargetKind.BlockFamily family,
            ExpeditionKit kit,
            boolean expedition,
            boolean shallow) {
        if (!profile.allows(dimension, ResourceSearchProfile.Strategy.MINE)) {
            return "mining strategy is not allowed for " + family.label();
        }
        ExpeditionKitPolicy.Stage stage =
                shallow ? ExpeditionKitPolicy.Stage.MINE_SHALLOW : ExpeditionKitPolicy.Stage.MINE_DEEP;
        String problem = ExpeditionKitPolicy.pickaxeProblem(stage, kit.facts(expedition));
        return problem == null ? "" : problem;
    }
}
