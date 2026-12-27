package dev.friendai.features.acquisition.minecraft.task;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.debug.DebugTarget;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.log.TaskLogSpan;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.acquisition.AcquisitionAttempts;
import dev.friendai.features.acquisition.DimensionSources;
import dev.friendai.features.acquisition.ObtainCapacity;
import dev.friendai.features.acquisition.ObtainPlan;
import dev.friendai.features.acquisition.ObtainPlanner;
import dev.friendai.features.acquisition.ObtainStep;
import dev.friendai.features.acquisition.ObtainText;
import dev.friendai.features.acquisition.Source;
import dev.friendai.features.acquisition.StepVerification;
import dev.friendai.features.acquisition.TradingContext;
import dev.friendai.features.acquisition.WorkAllowance;
import dev.friendai.features.acquisition.WorldFacts;
import dev.friendai.features.acquisition.minecraft.ObtainSubtaskFactory;
import dev.friendai.features.acquisition.minecraft.search.DropIndex;
import dev.friendai.features.acquisition.minecraft.search.WorldScan;
import dev.friendai.features.crafting.CraftPlan;
import dev.friendai.features.crafting.CraftPlanner;
import dev.friendai.features.crafting.CraftStep;
import dev.friendai.features.crafting.Ingredient;
import dev.friendai.features.crafting.Station;
import dev.friendai.features.crafting.minecraft.RecipeIndex;
import dev.friendai.features.crafting.minecraft.Stations;
import dev.friendai.features.creative.CreativeAction;
import dev.friendai.features.creative.minecraft.CreativeItemCapability;
import dev.friendai.perception.resource.ResourceCandidates;
import dev.friendai.task.ProgressWatch;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.interact.ContainerAccess;
import dev.friendai.task.interact.ContainerTakeRun;
import dev.friendai.task.interact.ContainerTour;
import dev.friendai.task.interact.MakeRoomTask;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;

/**
 * Gets an item by any means: scans, plans the whole chain, runs the first step with the matching task and
 * re-plans from the new state after each step. Stops on its step and tick limits, or when the same step fails
 * twice in a row.
 */
public final class ObtainTask implements Task {
    public static final String TYPE = "obtain_item";
    public static final int DEFAULT_MAX_STEPS = 40;
    public static final int DEFAULT_MAX_TICKS = 24_000;
    public static final int DEFAULT_EXPLORE_RADIUS = 64;
    public static final int DEFAULT_EXPLORE_BLOCKS = 128;
    public static final int DEFAULT_EXPLORE_TICKS = 6_000;
    /**
     * Extra ticks the parent waits past an explore child's own budget, so the child reaches its own timeout and
     * reports its real reason (for example {@code search-exhausted}) instead of the parent cancelling it with a
     * generic wait-expired message.
     */
    public static final int EXPLORE_WAIT_MARGIN_TICKS = 600;

    private static final int NOTICE_INTERVAL = 600;
    private static final int CONTAINER_RADIUS = 16;
    /** How many room-making trips one acquisition may make, so a bag that keeps refilling cannot walk forever. */
    private static final int MAX_ROOM_RUNS = 8;

    private final String item;
    private final int count;
    private final boolean useContainers;
    private final boolean explore;
    private final int maxSteps;
    private final int maxTicks;
    private final int exploreRadius;
    private final int exploreBlocks;
    private final int exploreTicks;
    /** May widen from local to expedition once a local sweep fails; see {@link dev.friendai.features.acquisition.SearchEscalation}. */
    private String searchScope;

    private final Caller caller;
    private final TradingContext tradingContext;
    private final ObtainSubtaskFactory subtaskFactory;
    /** What this acquisition already tried, so the next plan must offer a different source or route. */
    private final AcquisitionAttempts attempts;

    private final List<String> history = new ArrayList<>();
    private final Set<Long> excludedSiteIds = new LinkedHashSet<>();
    /** Items whose ground pickup failed in this acquisition, so a still-visible drop is not picked again. */
    private final Set<String> excludedPickupItems = new LinkedHashSet<>();
    /** Containers this acquisition found unusable, so a later step does not walk back to them. */
    private final Set<Long> unusableContainers = new LinkedHashSet<>();

    private Task current;
    /**
     * A step child that cancellation already stopped. Its terminal effects are still owed when the runner settles
     * this task after the stop (a plan deadline does stop then release), so the chain is not cut at this level.
     */
    private Task stoppedChild;
    /** The carried bag and sources when the current step began, so its settlement is judged by what the step changed. */
    private StepVerification.Evidence stepStart = StepVerification.Evidence.NONE;
    /** The step whose reported success waits for the replan's scan to confirm it changed something. */
    private ObtainStep settledStep;

    private boolean settledVisitPresent;
    /** Sites a visit already proved present in this acquisition; a repeated visit step is a planner loop. */
    private final java.util.Set<Long> verifiedPresentSites = new java.util.HashSet<>();

    private StepVerification.Evidence settledEvidence = StepVerification.Evidence.NONE;
    /** The last attempt that yielded nothing, so the same unchanged attempt cannot repeat until a limit. */
    private String noYieldKey;

    private StepVerification.Evidence noYieldEvidence = StepVerification.Evidence.NONE;
    /** A look through nearby storage, run once before making or gathering the item. */
    private Task tour;
    /** Frees room through the normal container interaction; ticks between steps like the tour. */
    private Task roomTask;
    /** The container the current room trip is using, so a refusal retires that candidate. */
    private BlockPos roomTarget;
    /** Candidates this acquisition already failed to make room in, so it does not walk back to them. */
    private final Set<Long> roomRefusals = new LinkedHashSet<>();
    /** The last trip's own reason, kept so a final "inventory is full" still says what was tried. */
    private String roomFailure;

    private int roomRuns;

    private boolean touredContainers;
    private TaskContext childContext;
    private TaskLogSpan span;
    private Supplier<ResourceCandidates.Verification> currentVisitVerification;
    private ObtainStep currentStep;
    private boolean creativeCreationStep;
    private ItemStack creativePrototype;
    private long creativeRequested;
    private long creativeDelivered;
    private String summary = "";
    private int ticks;
    private int stepsRun;
    /** The dimension the owner's order started in; a trip out returns here once the item is in the bag. */
    private String originDimension;
    /** A restored mission origin carried through the checkpoint instead of redefining home at the current body. */
    private String restoredOrigin;

    private boolean restoredReturnTried;
    /** The destination dimension and source block of a planned trip, kept to seed the planner on arrival. */
    private String destinationDimension;

    private String destinationSourceBlock;

    private boolean returnTried;
    /** Failed child attempts and unverified no-yield settlements; they share the step budget. */
    private int failedSteps;
    /**
     * Verified effects this acquisition has seen: a carried count that grew, a credited step, or a running child's
     * own verified stamp. Attempts never move it, so a stall report means nothing measurable changed.
     */
    private long verifiedProgress;
    /** The carried count at the last observation, so only a pickup of the wanted item counts as progress. */
    private int lastHave = -1;

    private TaskStatus workStatus = TaskStatus.RUNNING;
    /** The running child's last verified stamp, so its own measured effect advances the parent too. */
    private long lastChildStamp = ProgressWatch.UNKNOWN;
    /** How long the current child has run, so an explore step can declare its own bounded wait. */
    private int childTicks;
    /** What the last planning step cost: the world snapshot, the search itself, and the work it reported. */
    private long lastScanNanos;

    private long lastPlanNanos;
    private ObtainPlan.Work lastPlanWork = ObtainPlan.Work.ZERO;
    /** How many passes were answered from evidence that had not changed, instead of searching again. */
    private int planReuses;
    /** The pass a settling step would repeat when the world around it has not changed. */
    private ReusablePlan reusable;
    /** A plan a caller already computed for this order, used once while the evidence it saw still holds. */
    private ReusablePlan seeded;

    private int lastNoticeTick = -NOTICE_INTERVAL;

    public ObtainTask(String item, int count, boolean useContainers, boolean explore) {
        this(
                item,
                count,
                useContainers,
                explore,
                DEFAULT_MAX_STEPS,
                DEFAULT_MAX_TICKS,
                DEFAULT_EXPLORE_RADIUS,
                DEFAULT_EXPLORE_BLOCKS,
                DEFAULT_EXPLORE_TICKS,
                "local",
                null,
                null,
                ObtainSubtaskFactory.UNAVAILABLE);
    }

    public ObtainTask(
            String item, int count, boolean useContainers, boolean explore, ObtainSubtaskFactory subtaskFactory) {
        this(
                item,
                count,
                useContainers,
                explore,
                DEFAULT_MAX_STEPS,
                DEFAULT_MAX_TICKS,
                DEFAULT_EXPLORE_RADIUS,
                DEFAULT_EXPLORE_BLOCKS,
                DEFAULT_EXPLORE_TICKS,
                "local",
                null,
                null,
                subtaskFactory);
    }
    /** The full constructor, for tests with tighter limits. */
    public ObtainTask(
            String item,
            int count,
            boolean useContainers,
            boolean explore,
            int maxSteps,
            int maxTicks,
            int exploreRadius,
            int exploreBlocks,
            int exploreTicks) {
        this(
                item,
                count,
                useContainers,
                explore,
                maxSteps,
                maxTicks,
                exploreRadius,
                exploreBlocks,
                exploreTicks,
                "local",
                null,
                null,
                ObtainSubtaskFactory.UNAVAILABLE);
    }

    public ObtainTask(
            String item,
            int count,
            boolean useContainers,
            boolean explore,
            int maxSteps,
            int maxTicks,
            int exploreRadius,
            int exploreBlocks,
            int exploreTicks,
            String searchScope,
            Caller caller) {
        this(
                item,
                count,
                useContainers,
                explore,
                maxSteps,
                maxTicks,
                exploreRadius,
                exploreBlocks,
                exploreTicks,
                searchScope,
                caller,
                null,
                ObtainSubtaskFactory.UNAVAILABLE);
    }

    public ObtainTask(
            String item,
            int count,
            boolean useContainers,
            boolean explore,
            int maxSteps,
            int maxTicks,
            int exploreRadius,
            int exploreBlocks,
            int exploreTicks,
            String searchScope,
            Caller caller,
            TradingContext tradingContext,
            ObtainSubtaskFactory subtaskFactory) {
        this(
                item,
                count,
                useContainers,
                explore,
                maxSteps,
                maxTicks,
                exploreRadius,
                exploreBlocks,
                exploreTicks,
                searchScope,
                caller,
                tradingContext,
                subtaskFactory,
                new AcquisitionAttempts());
    }

    /** Shares one attempt ledger with a batch, so a failed source is not retried by the next gather child. */
    ObtainTask(
            String item,
            int count,
            boolean useContainers,
            boolean explore,
            int maxSteps,
            int maxTicks,
            int exploreRadius,
            int exploreBlocks,
            int exploreTicks,
            String searchScope,
            Caller caller,
            TradingContext tradingContext,
            ObtainSubtaskFactory subtaskFactory,
            AcquisitionAttempts attempts) {
        this.item = item;
        this.count = count;
        this.useContainers = useContainers;
        this.explore = explore;
        this.maxSteps = maxSteps;
        this.maxTicks = maxTicks;
        this.exploreRadius = exploreRadius;
        this.exploreBlocks = exploreBlocks;
        this.exploreTicks = exploreTicks;
        this.searchScope = searchScope == null ? "local" : searchScope;
        this.caller = caller;
        this.tradingContext = tradingContext;
        this.subtaskFactory = subtaskFactory == null ? ObtainSubtaskFactory.UNAVAILABLE : subtaskFactory;
        this.attempts = attempts == null ? new AcquisitionAttempts() : attempts;
    }

    @Override
    public String type() {
        return TYPE;
    }

    /** The item this job was sent for is not path material while it is still being gathered. */
    @Override
    public java.util.Map<String, Integer> materialNeeds(TaskContext context) {
        int missing = count - have(context.companion());
        if (missing <= 0) {
            return java.util.Map.of();
        }
        String id = ItemMatcher.parse(item).map(ItemMatcher::label).orElse("");
        return id.isBlank() ? java.util.Map.of() : java.util.Map.of(id, missing);
    }

    @Override
    public java.util.Map<String, Integer> travelMaterialNeeds(TaskContext context) {
        return current == null ? java.util.Map.of() : current.travelMaterialNeeds(context);
    }

    @Override
    public Task cleanupAfterCancel(TaskContext context) {
        return current == null ? null : current.cleanupAfterCancel(context);
    }

    @Override
    public boolean hasTimeout() {
        return false;
    }

    @Override
    public void start(TaskContext c) {
        current = null;
        stoppedChild = null;
        settledStep = null;
        noYieldKey = null;
        stepStart = StepVerification.Evidence.NONE;
        settledEvidence = StepVerification.Evidence.NONE;
        noYieldEvidence = StepVerification.Evidence.NONE;
        currentVisitVerification = null;
        currentStep = null;
        creativeCreationStep = false;
        creativePrototype = null;
        creativeRequested = 0;
        creativeDelivered = 0;
        summary = "";
        ticks = 0;
        stepsRun = 0;
        originDimension = restoredOrigin == null || restoredOrigin.isBlank()
                ? c.level().dimension().identifier().toString()
                : restoredOrigin;
        restoredOrigin = null;
        destinationDimension = null;
        destinationSourceBlock = null;
        returnTried = restoredReturnTried;
        restoredReturnTried = false;
        failedSteps = 0;
        lastNoticeTick = -NOTICE_INTERVAL;
        verifiedProgress = 0L;
        lastHave = have(c.companion());
        workStatus = TaskStatus.RUNNING;
        lastChildStamp = ProgressWatch.UNKNOWN;
        childTicks = 0;
        history.clear();
        excludedSiteIds.clear();
        excludedPickupItems.clear();
        unusableContainers.clear();
        roomRefusals.clear();
        roomTask = null;
        roomTarget = null;
        roomFailure = null;
        roomRuns = 0;
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        TaskStatus status = tickWork(c);
        if (status != TaskStatus.RUNNING) {
            lastHave = have(c.companion());
            workStatus = status;
        }
        return status;
    }

    private TaskStatus tickWork(TaskContext c) {
        if (++ticks > maxTicks) {
            return fail("ran out of time; have " + have(c.companion()) + " of " + count + " " + item);
        }
        observeVerifiedProgress(c.companion());
        if (creativeCreationStep) {
            CreativeItemCapability.Batch batch = CreativeItemCapability.deliverOneBatch(
                    c,
                    creativePrototype,
                    creativeRequested - creativeDelivered,
                    CreativeItemCapability.Destination.COMPANION);
            creativeDelivered += batch.inserted();
            if (!batch.succeeded()) {
                String creationSummary = CreativeItemCapability.resultSummary(
                        creativePrototype,
                        creativeDelivered,
                        creativeRequested,
                        CreativeItemCapability.failureText(
                                batch.failure(), CreativeItemCapability.Destination.COMPANION));
                clearCreativeCreation();
                return fail("couldn't finish creative delivery: " + creationSummary);
            }
            if (creativeDelivered == creativeRequested) {
                clearCreativeCreation();
                return succeed();
            }
            return TaskStatus.RUNNING;
        }
        if (tour != null) {
            TaskStatus status = tour.tick(c);
            if (status == TaskStatus.RUNNING) {
                return TaskStatus.RUNNING;
            }
            String toured = tour.resultSummary();
            safeTerminate(tour, c);
            tour = null;
            if (!toured.isBlank()) history.add(toured);
            // What the chests hold is known now: plan again from it.
            return startNext(c);
        }
        if (roomTask != null) {
            TaskStatus status = roomTask.tick(c);
            if (status == TaskStatus.RUNNING) {
                return TaskStatus.RUNNING;
            }
            String madeRoom = roomTask.resultSummary();
            if (!madeRoom.isBlank()) history.add(madeRoom);
            safeTerminate(roomTask, c);
            roomTask = null;
            if (status != TaskStatus.SUCCESS && roomTarget != null) {
                // This container could not help; another authorized one may, within the run bound.
                roomRefusals.add(roomTarget.asLong());
                roomFailure = madeRoom;
            }
            roomTarget = null;
            // Room may exist now, or the next candidate may be able to make it: plan from the live bag.
            return startNext(c);
        }
        if (current != null) {
            TaskStatus status = current.tick(childContext == null ? c : childContext);
            if (status == TaskStatus.RUNNING) {
                return TaskStatus.RUNNING;
            }
            String subSummary = current.resultSummary();
            ResourceCandidates.Verification visitVerification = currentVisitVerification != null
                    ? currentVisitVerification.get()
                    : dev.friendai.perception.resource.ResourceCandidates.Verification.PENDING;
            Optional<TaskWorkResult> childResult = current.workResult();
            String childKind = current.type();
            safeTerminate(current, childContext == null ? c : childContext);
            if (span != null) {
                java.util.Map<String, String> spanFacts = new java.util.LinkedHashMap<>();
                spanFacts.put("child", childKind == null ? "" : childKind);
                spanFacts.put(
                        "step",
                        currentStep == null
                                ? ""
                                : currentStep.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT));
                spanFacts.put("summary", subSummary == null ? "" : subSummary);
                if (visitVerification != ResourceCandidates.Verification.PENDING) {
                    spanFacts.put("sourceVerification", visitVerification.name().toLowerCase(java.util.Locale.ROOT));
                }
                childResult.ifPresent(result -> {
                    spanFacts.put("work", result.compact());
                    spanFacts.put("workReason", result.reasonCode());
                    if (!result.blocker().isBlank()) spanFacts.put("workBlocker", result.blocker());
                });
                span.finish(
                        status.name().toLowerCase(java.util.Locale.ROOT),
                        status == TaskStatus.SUCCESS ? "child_succeeded" : "child_failed",
                        spanFacts);
                span = null;
            }
            childContext = null;
            ObtainStep step = currentStep;
            current = null;
            currentVisitVerification = null;
            currentStep = null;
            if (status == TaskStatus.SUCCESS) {
                // The step is credited only after the replan's scan shows it changed the bag or the evidence.
                settledStep = step;
                settledVisitPresent =
                        visitVerification == dev.friendai.perception.resource.ResourceCandidates.Verification.PRESENT;
                settledEvidence = stepStart;
            } else {
                if (step instanceof ObtainStep.VisitResource visit
                        && visitVerification
                                != dev.friendai.perception.resource.ResourceCandidates.Verification.PRESENT) {
                    excludedSiteIds.add(visit.siteId());
                }
                if (step instanceof ObtainStep.Pickup pickup) {
                    // The drop this step was planned for yielded nothing; do not plan another pickup of the same item
                    // from the same visible ground while an alternate source can be mined or crafted.
                    excludedPickupItems.add(pickup.item());
                }
                recordFailedSource(step, subSummary);
                failedSteps++;
                escalateIfLocalSearchExhausted(c, step, subSummary);
                String blocker = attempts.repeatedBlocker();
                if (!blocker.isEmpty()) {
                    return fail(blockedText(blocker, subSummary));
                }
                String key = stepKey(step);
                if (attempts.noteFailedStep(key)) {
                    return fail("stuck at " + ObtainText.stepText(step) + ": " + subSummary);
                }
                return TaskStatus.RUNNING;
            }
        }
        return startNext(c);
    }

    private TaskStatus startNext(TaskContext c) {
        CompanionEntity companion = c.companion();
        int have = have(companion);
        if (have >= count) {
            if (settledStep != null) {
                stepsRun++;
                history.add(pastText(settledStep));
                settledStep = null;
            }
            String here = c.level().dimension().identifier().toString();
            if (originDimension != null && !originDimension.equals(here)) {
                // The order was given in another dimension: bring the companion and the item back through a portal
                // instead of leaving it stranded where the material was found. Once a return was attempted and
                // failed, never claim success from the foreign dimension: fail explicitly and keep the collected items.
                if (!returnTried) {
                    returnTried = true;
                    return startReturn(c);
                }
                return fail(
                        "got " + have + " " + item + " but could not return from " + here + " to " + originDimension);
            }
            return succeed();
        }
        if (c.canUseCreativeAction(CreativeAction.CREATE_ITEM)) {
            Identifier id = Identifier.tryParse(item);
            if (id != null && BuiltInRegistries.ITEM.containsKey(id)) {
                ItemStack prototype = new ItemStack(BuiltInRegistries.ITEM.getValue(id));
                if (!prototype.isEmpty()) {
                    creativePrototype = prototype.copyWithCount(1);
                    creativeRequested = (long) count - have;
                    creativeDelivered = 0;
                    currentStep = null;
                    creativeCreationStep = true;
                    return TaskStatus.RUNNING;
                }
            }
        }
        // A settled step counts even before its effect is verified: the limit bounds work done, not work credited.
        if (stepsRun + failedSteps + (settledStep != null ? 1 : 0) >= maxSteps) {
            return fail("gave up after " + maxSteps + " steps; have " + have + " of " + count + " " + item);
        }
        ServerLevel level = c.level();
        // An active acquisition decision can wait for the next tick when concurrent workers have already spent the
        // server-wide planning target; deferral is not a failed order and avoids a fresh scan + solve per worker.
        java.util.Optional<WorkAllowance> sharedAllowance = c.obtainPlanningAllowance();
        if (sharedAllowance.isEmpty()) {
            return TaskStatus.RUNNING;
        }
        // A finished visit's verdict must be part of the refreshed evidence: marking the site only after the scan
        // let the cached plan (whose evidence still lacked the site) repeat the same visit and trip the guard below.
        if (settledStep instanceof ObtainStep.VisitResource visit) {
            if (settledVisitPresent) {
                verifiedPresentSites.add(visit.siteId());
            } else {
                excludedSiteIds.add(visit.siteId());
            }
        }
        long scanStart = System.nanoTime();
        WorldFacts facts = WorldScan.scan(
                        c,
                        WorldScan.acquisitionRadius(c),
                        useContainers,
                        explore,
                        verifiedPresentSites,
                        excludedSiteIds)
                .withAttemptedSources(attempts.sourceFailures());
        if (destinationSourceBlock != null
                && destinationDimension != null
                && destinationDimension.equals(level.dimension().identifier().toString())) {
            facts = facts.withHintedSources(Set.of(destinationSourceBlock));
        }
        if (!excludedPickupItems.isEmpty() && !facts.groundItems().isEmpty()) {
            Map<String, Integer> remaining = new LinkedHashMap<>(facts.groundItems());
            remaining.keySet().removeAll(excludedPickupItems);
            if (remaining.size() != facts.groundItems().size()) {
                facts = facts.withGroundItems(remaining);
            }
        }
        lastScanNanos = System.nanoTime() - scanStart;
        Map<String, Integer> bag = Map.copyOf(AcquiredItems.inventoryMap(companion));
        if (settledStep != null) {
            ObtainStep step = settledStep;
            settledStep = null;
            StepVerification.Evidence now = evidenceOf(level, step, bag, facts);
            boolean progressed = StepVerification.progressed(
                    step, StepVerification.between(settledEvidence, now, settledVisitPresent));
            boolean confirmedUsable = false;
            if (!progressed && step instanceof ObtainStep.Explore explore) {
                // A search that confirmed its target from existing evidence still counts when the refreshed scan can
                // offer that source to the next plan; otherwise it changed nothing the planner can use.
                confirmedUsable = exploreConfirmedUsable(level, explore, facts);
                progressed = confirmedUsable;
            }
            java.util.Map<String, String> verdictFacts = new java.util.LinkedHashMap<>();
            verdictFacts.put("step", step.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT));
            verdictFacts.put("stepNumber", Integer.toString(stepsRun + 1));
            verdictFacts.put("verified", Boolean.toString(progressed));
            verdictFacts.put("have", Integer.toString(have(companion)));
            verdictFacts.put("visitPresent", Boolean.toString(settledVisitPresent));
            if (step instanceof ObtainStep.Explore) {
                verdictFacts.put("confirmedUsable", Boolean.toString(confirmedUsable));
            }
            c.decision(
                    dev.friendai.foundation.diagnostics.LogEvents.OUTCOME_CHECK,
                    progressed ? "child_effect_verified" : "child_effect_unchanged",
                    verdictFacts);
            if (progressed) {
                if (step instanceof ObtainStep.VisitResource visit && settledVisitPresent) {
                    verifiedPresentSites.add(visit.siteId());
                }
                stepsRun++;
                verifiedProgress++;
                history.add(pastText(step));
                noYieldKey = null;
                // A verified effect is the relevant change: a route that failed before is eligible again.
                attempts.clearBlockers();
            } else {
                // The child said it did the action; the world says it changed nothing. Charge the attempt once, so an
                // unchanged route cannot be replayed as progress until something relevant moves.
                String key = stepKey(step);
                if (step instanceof ObtainStep.VisitResource visit && !settledVisitPresent) {
                    excludedSiteIds.add(visit.siteId());
                }
                if (step instanceof ObtainStep.Pickup pickup) {
                    excludedPickupItems.add(pickup.item());
                }
                recordFailedSource(step, "the step reported success but nothing changed");
                failedSteps++;
                boolean repeated =
                        (key.equals(noYieldKey) && !now.betterThan(noYieldEvidence)) || attempts.noteFailedStep(key);
                noYieldKey = key;
                noYieldEvidence = now;
                if (step instanceof ObtainStep.Explore explore) {
                    // A successful search that leaves the planner the same search again would repeat identically
                    // until the step budget is spent; stop once with the concrete blocker instead.
                    return fail("explored for " + explore.block() + " but no usable source was confirmed; have "
                            + have(companion) + " of " + count + " " + item);
                }
                if (repeated && !StepVerification.yieldMayMiss(step)) {
                    return fail("repeat of " + ObtainText.stepText(step) + " changed nothing; have " + have(companion)
                            + " of " + count + " " + item);
                }
            }
        }
        Map<String, Integer> currentBag = AcquiredItems.inventoryMap(companion);
        ReusablePlan offered = seeded;
        seeded = null;
        if (offered == null || offered.excludedSites() != excludedSiteIds.size()) {
            offered = reusable;
        }
        ObtainPlan plan = offered != null
                        && offered.bag().equals(currentBag)
                        && offered.facts().samePlanEvidence(facts)
                        && (offered.plan().supplied() >= count || offered.plan().conditional())
                ? offered.plan()
                : null;
        if (plan != null) {
            planReuses++;
            lastPlanNanos = 0L;
        } else {
            // Own step: a pass that another companion's planning already cut would report a planning limit for an
            // order that is plannable, so a renewed share is claimed from the tick's allowance.
            long planStart = System.nanoTime();
            plan = ObtainPlanner.plan(
                    item,
                    count,
                    currentBag,
                    RecipeIndex.of(level),
                    DropIndex.of(level),
                    facts,
                    tradingContext,
                    sharedAllowance.get());
            lastPlanNanos = System.nanoTime() - planStart;
        }
        if (plan.limited()
                && sharedAllowance.get().spentEvaluations() > 0
                && plan.work().evaluations() <= WorkAllowance.MINIMUM_EVALUATIONS) {
            // The shared allowance cut this solve at its floor; wait for the next tick's fresh target.
            return TaskStatus.RUNNING;
        }
        lastPlanWork = plan.work();
        reusable = new ReusablePlan(facts, currentBag, excludedSiteIds.size(), plan);
        if (shouldTour(plan)) {
            touredContainers = true;
            List<BlockPos> targets =
                    ContainerTour.unchecked(c, ContainerTour.NEAR_RADIUS, ContainerTour.MAX_CONTAINERS);
            if (!targets.isEmpty()) {
                tour = new ContainerTour(targets);
                tour.start(c);
                c.debug("obtain " + item + ": checking " + targets.size() + " containers nearby before going out");
                return TaskStatus.RUNNING;
            }
        }
        // The item is only found in another dimension and the current one cannot supply it: plan the trip first.
        // The Travel step re-checks authorization and portal support before leaving; after arrival the plan is
        // rebuilt from the new dimension's facts, so a genuinely absent resource still fails with a real blocker.
        var requirement = explore
                ? DimensionSources.forItem(item, level.dimension().identifier().toString())
                : java.util.Optional.<DimensionSources.Requirement>empty();
        if (requirement.isPresent() && !plan.limited()) {
            // The trip leads even when the current dimension produced exploratory steps: the destination is where
            // the material exists, and the plan is rebuilt from its world after arrival.
            destinationDimension = requirement.get().dimension();
            destinationSourceBlock = requirement.get().sourceBlock();
            plan = DimensionSources.withTravelFirst(plan, requirement.get());
        }
        if (!plan.actionable()) {
            return fail(ObtainText.failureText(plan, item, count, !explore));
        }
        if (plan.steps().isEmpty()) {
            return fail("can't get " + count + " " + item + " here: nothing to do");
        }
        switch (prepareRoom(c, plan, plan.steps().get(0))) {
            case Room.Ready ignored -> {}
            case Room.Started ignored -> {
                return TaskStatus.RUNNING;
            }
            case Room.Blocked blocked -> {
                return fail(blocked.reason());
            }
        }
        currentStep = plan.steps().get(0);
        if (currentStep instanceof ObtainStep.VisitResource visit && verifiedPresentSites.contains(visit.siteId())) {
            // Visiting the same site again cannot change the world: the planner did not turn the verified presence
            // into a gathering step. Stop with a real blocker instead of visiting it until maxSteps.
            excludedSiteIds.add(visit.siteId());
            recordFailedSource(currentStep, "the site was already verified present");
            failedSteps++;
            return fail("stuck at " + ObtainText.stepText(currentStep)
                    + ": the site was already verified present and the plan still asked to visit it");
        }
        // The step's own evidence at its start: only its products and its own block's sources can credit it later.
        stepStart = evidenceOf(level, currentStep, bag, facts);
        c.decision(
                dev.friendai.foundation.diagnostics.LogEvents.RESOURCE_DECISION,
                "step_selected",
                obtainDecisionFacts(plan, currentStep, have));
        try {
            current = subtask(c, currentStep);
        } catch (IllegalArgumentException refused) {
            // A refused step (a disallowed or non-owner portal trip, a switched-off expedition) is the order's own
            // blocker, not a crash: a throw here would escape the tick and leave the task hanging.
            return fail(ObtainText.stepText(currentStep) + " refused: " + refused.getMessage());
        }
        if (ticks - lastNoticeTick >= NOTICE_INTERVAL) {
            lastNoticeTick = ticks;
            c.debug("obtain " + item + ": " + ObtainText.stepText(currentStep) + " (step " + (stepsRun + 1) + ")");
        }
        current.start(childContext == null ? c : childContext);
        lastChildStamp = current.progressStamp();
        childTicks = 0;
        return TaskStatus.RUNNING;
    }

    /** Starts the single return trip to the dimension the order began in, with the gathered item in the bag. */
    private TaskStatus startReturn(TaskContext c) {
        ObtainStep travel = new ObtainStep.Travel(originDimension);
        currentStep = travel;
        stepStart = StepVerification.Evidence.NONE;
        try {
            current = subtask(c, travel);
        } catch (IllegalArgumentException refused) {
            return fail(ObtainText.stepText(travel) + " refused: " + refused.getMessage());
        }
        if (ticks - lastNoticeTick >= NOTICE_INTERVAL) {
            lastNoticeTick = ticks;
            c.debug("obtain " + item + ": " + ObtainText.stepText(travel) + " (returning with the item)");
        }
        current.start(childContext == null ? c : childContext);
        lastChildStamp = current.progressStamp();
        childTicks = 0;
        return TaskStatus.RUNNING;
    }

    /**
     * One step's own evidence against the current bag and scan. Its products are the item it was planned for, plus the
     * exact output a recipe step names; its sources are the visible count and remembered sites of the one block it
     * targets. Nothing else in the world or the bag is read, so a meal eaten or an unrelated site cannot move this.
     */
    private StepVerification.Evidence evidenceOf(
            ServerLevel level, ObtainStep step, Map<String, Integer> bag, WorldFacts facts) {
        Set<String> blocks = StepEvidence.blocks(step, level);
        Set<Long> sites = StepEvidence.sites(blocks, facts.resourceCandidates());
        int visible = StepEvidence.blocksInSight(blocks, facts.blocksNearby());
        return StepVerification.Evidence.of(
                bag, StepEvidence.products(step, item, level, tradingContext), visible, sites);
    }

    /**
     * True when the refreshed scan exposes a usable source for an Explore step: a directly visible block of the
     * explored block or its resolved source blocks, or a planner candidate site for one of them. This is the same
     * evidence the next plan reads, so a confirmation that exposes nothing the planner can mine or visit is not
     * credited and cannot repeat until the step budget is spent.
     */
    private boolean exploreConfirmedUsable(ServerLevel level, ObtainStep.Explore explore, WorldFacts facts) {
        Set<String> blocks = StepEvidence.blocks(explore, level);
        if (StepEvidence.blocksInSight(blocks, facts.blocksNearby()) > 0) {
            return true;
        }
        return !StepEvidence.sites(blocks, facts.resourceCandidates()).isEmpty();
    }

    /** Already-computed evidence: no second scan, no candidate graph, bounded text. */
    private java.util.Map<String, String> obtainDecisionFacts(ObtainPlan plan, ObtainStep step, int have) {
        java.util.Map<String, String> facts = new java.util.LinkedHashMap<>();
        facts.put("step", step.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT));
        facts.put("stepNumber", Integer.toString(stepsRun + 1));
        facts.put("steps", Integer.toString(plan.steps().size()));
        facts.put("have", Integer.toString(have));
        facts.put("excludedSites", Integer.toString(excludedSiteIds.size()));
        facts.put("attemptedSources", Integer.toString(attempts.entries().size()));
        String missing = ObtainText.missingText(plan.missing(), !explore);
        if (!missing.isBlank()) facts.put("missing", missing);
        // One recorded pass costs what it measured: the search work in evaluations/copies/providers, and the wall
        // time the scan and the search took on this tick. A slow pass is read against these, not guessed.
        facts.put(
                "planWork",
                plan.work().evaluations() + "/" + plan.work().copies() + "/"
                        + plan.work().providers());
        facts.put("planMs", millis(lastScanNanos) + "+" + millis(lastPlanNanos));
        return facts;
    }

    private Task subtask(TaskContext c, ObtainStep step) {
        // One span per composed child: it opens when the child is actually created and closes when it terminates.
        if (span != null) span.finish("replaced", "next_step", java.util.Map.of());
        span = c.beginSpan(
                step.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT),
                "obtain_step",
                java.util.Map.of("step", Integer.toString(stepsRun + 1)));
        childContext = c.forSpan(span);
        if (step instanceof ObtainStep.Take take) {
            currentVisitVerification = null;
            return new TakeFromContainerTask(itemMatcher(take.item()), take.count(), unusableContainers);
        }
        ObtainSubtaskFactory.Created created = subtaskFactory.create(
                c,
                step,
                new ObtainSubtaskFactory.Options(
                        searchScope, caller, tradingContext, exploreRadius, exploreBlocks, exploreTicks));
        currentVisitVerification = created.visitVerification();
        return created.task();
    }

    /**
     * Makes room for the upcoming step only when that step genuinely needs it. The need is measured, not assumed:
     * a produced item first fills the room left in a compatible carried stack (63 cobblestone need no free slot for
     * the 64th), and an ingredient the step consumes first can free the slot its result takes (a log becomes planks).
     * The space is freed through the normal container interaction — walk, protection, open, deposit, record — never by
     * writing into a container at range, and only unrelated stacks move: never the target, a plan item, a reserved
     * material or a station the step will use.
     */
    private Room prepareRoom(TaskContext c, ObtainPlan plan, ObtainStep step) {
        CompanionEntity companion = c.companion();
        StepDemand demand = demandOf(c, step);
        int needed = ObtainCapacity.emptySlotsNeeded(demand.produced(), demand.consumed(), bag(companion));
        if (emptySlots(companion) >= needed) {
            return READY;
        }
        if (!useContainers || roomRuns >= MAX_ROOM_RUNS) {
            return blockedRoom();
        }
        BlockPos pos = roomCandidate(c);
        if (pos == null) {
            return blockedRoom();
        }
        Set<String> keep = itemsUsed(plan, c);
        keep.add(item);
        keep.addAll(demand.keep());
        keep.addAll(c.materialReserve().asMap().keySet());
        roomRuns++;
        roomTarget = pos;
        roomTask = new MakeRoomTask(pos, needed, keep);
        roomTask.start(c);
        return STARTED;
    }

    /** The next authorized room-making destination: a remembered or visible container nearby, nearest first. */
    private BlockPos roomCandidate(TaskContext c) {
        List<BlockPos> candidates = ContainerAccess.known(c, CONTAINER_RADIUS);
        LinkedHashSet<BlockPos> seen = new LinkedHashSet<>();
        for (BlockPos pos : candidates) {
            if (!seen.add(pos) || roomRefusals.contains(pos.asLong())) continue;
            if (!c.companion().hands().canInteract(pos)) continue;
            if (ContainerAccess.at(c.level(), pos).isEmpty()) continue;
            return pos;
        }
        return null;
    }

    /** The blocker the planner matches, carrying the last trip's own evidence when there is any. */
    private Room blockedRoom() {
        return new Room.Blocked(
                roomFailure == null || roomFailure.isBlank()
                        ? "my inventory is full"
                        : "my inventory is full; " + roomFailure);
    }

    /** The room decision for one step: continue, wait for the trip, or stop with the reason. */
    private sealed interface Room {
        record Ready() implements Room {}

        record Started() implements Room {}

        record Blocked(String reason) implements Room {}
    }

    private static final Room READY = new Room.Ready();
    private static final Room STARTED = new Room.Started();

    /** What one step adds to and takes out of the inventory, plus the items it must keep in the bag. */
    private record StepDemand(Map<String, Integer> produced, Map<String, Integer> consumed, Set<String> keep) {}

    private StepDemand demandOf(TaskContext c, ObtainStep step) {
        Map<String, Integer> produced = new LinkedHashMap<>();
        Map<String, Integer> consumed = new LinkedHashMap<>();
        Set<String> keep = new LinkedHashSet<>();
        String product = StepEvidence.productOf(step, item, c.level(), tradingContext);
        switch (step) {
            case ObtainStep.Take take -> produced.put(take.item(), take.count());
            // A pickup adds its own real drop to the bag, exactly like a take from a container.
            case ObtainStep.Pickup pickup -> produced.put(pickup.item(), pickup.count());
            case ObtainStep.Craft craft -> craftDemand(c, craft, produced, consumed, keep);
            case ObtainStep.Smelt smelt -> {
                produced.put(smelt.output(), smelt.count());
                consumed.put(smelt.input(), smelt.count());
                keep.add(smelt.input());
            }
            case ObtainStep.Mine mine ->
                produced.put(
                        product,
                        producedBy(
                                c,
                                product,
                                mine.count(),
                                source -> source instanceof Source.Mine candidate
                                        && candidate.block().equals(mine.block()),
                                source -> ((Source.Mine) source).perBlock()));
            case ObtainStep.Hunt hunt ->
                produced.put(
                        product,
                        producedBy(
                                c,
                                product,
                                hunt.count(),
                                source -> source instanceof Source.Hunt candidate
                                        && candidate.mob().equals(hunt.mob()),
                                source -> ((Source.Hunt) source).perKill()));
            case ObtainStep.Harvest harvest ->
                produced.put(
                        product,
                        producedBy(
                                c,
                                product,
                                harvest.count(),
                                source -> source instanceof Source.Harvest candidate
                                        && candidate.crop().equals(harvest.crop()),
                                source -> ((Source.Harvest) source).perBlock()));
            case ObtainStep.Shear shear ->
                produced.put(
                        product,
                        producedBy(
                                c,
                                product,
                                shear.count(),
                                source -> source instanceof Source.Shear candidate
                                        && candidate.mob().equals(shear.mob())
                                        && java.util.Objects.equals(candidate.variant(), shear.variant()),
                                source -> ((Source.Shear) source).perAnimal()));
            case ObtainStep.Milk milk -> {
                produced.put("minecraft:milk_bucket", milk.count());
                consumed.put("minecraft:bucket", milk.count());
                keep.add("minecraft:bucket");
            }
            case ObtainStep.Trade trade -> tradeDemand(trade, produced, consumed, keep, product);
            case ObtainStep.VisitResource ignored -> {}
            case ObtainStep.Explore ignored -> {}
            case ObtainStep.InspectTrader ignored -> {}
            // A dimension trip carries the bag across; it produces and consumes no item.
            case ObtainStep.Travel ignored -> {}
        }
        keep.addAll(produced.keySet());
        keep.addAll(consumed.keySet());
        return new StepDemand(produced, consumed, keep);
    }

    /**
     * A trade step's demand from its captured offer: each fill yields the offer's output count and costs its
     * payment inputs; both the output and the payments stay out of any room-making deposit.
     */
    private void tradeDemand(
            ObtainStep.Trade trade,
            Map<String, Integer> produced,
            Map<String, Integer> consumed,
            Set<String> keep,
            String product) {
        dev.friendai.features.trading.TradeOffer offer = StepEvidence.offer(trade, tradingContext);
        if (offer == null) {
            produced.put(product, trade.count());
            return;
        }
        int fills = trade.count();
        int perFill = Math.max(1, offer.output().count());
        produced.merge(offer.output().itemId(), Math.multiplyExact(perFill, fills), Integer::sum);
        for (var input : offer.effectiveInputs()) {
            consumed.merge(input.itemId(), Math.multiplyExact(input.count(), fills), Integer::sum);
            keep.add(input.itemId());
        }
    }

    /**
     * What a step that yields drops really adds: its step count times the expected yield the drop index knows for
     * that item and source, rounded up and never below one item per step. The index is the same one the plan was
     * built from, so this neither reads the world again nor guesses a number the plan did not use.
     */
    private static int producedBy(
            TaskContext c, String item, int stepCount, Predicate<Source> match, ToDoubleFunction<Source> yield) {
        double per = DropIndex.of(c.level()).sourcesOf(item).stream()
                .filter(match)
                .mapToDouble(yield)
                .findFirst()
                .orElse(1.0);
        return Math.max(stepCount, (int) Math.ceil(stepCount * per));
    }

    /**
     * A craft consumes its ingredients before its result arrives, so the recipe plan decides both sides. The same
     * planner the craft task will run against is asked here, and its steps are replayed over a copy of the bag; a
     * plan that cannot be replayed falls back to the plain output count, which is the conservative answer.
     */
    private void craftDemand(
            TaskContext c,
            ObtainStep.Craft craft,
            Map<String, Integer> produced,
            Map<String, Integer> consumed,
            Set<String> keep) {
        RecipeIndex index = RecipeIndex.of(c.level());
        Map<String, Integer> inventory = AcquiredItems.inventoryMap(c.companion());
        CraftPlan plan = CraftPlanner.planNew(
                craft.item(), craft.count(), inventory, index, Stations.available(c.level(), c.companion()));
        if (!plan.ok() || plan.steps().isEmpty()) {
            produced.put(craft.item(), craft.count());
            return;
        }
        Map<String, Integer> sim = new LinkedHashMap<>(inventory);
        for (CraftStep step : plan.steps()) {
            if (step.recipe().station() != Station.INVENTORY) {
                String stationItem = index.stationItem(step.recipe().station());
                if (stationItem != null && !stationItem.isBlank()) {
                    keep.add(stationItem);
                }
            }
            for (int run = 0; run < step.times(); run++) {
                for (Ingredient ingredient : step.recipe().ingredients()) {
                    String chosen = null;
                    for (String candidate : ingredient.items()) {
                        if (sim.getOrDefault(candidate, 0) > 0) {
                            chosen = candidate;
                            break;
                        }
                    }
                    if (chosen == null) {
                        produced.clear();
                        consumed.clear();
                        produced.put(craft.item(), craft.count());
                        return;
                    }
                    sim.merge(chosen, -1, Integer::sum);
                    consumed.merge(chosen, 1, Integer::sum);
                }
                sim.merge(step.recipe().output(), step.recipe().outputCount(), Integer::sum);
                produced.merge(step.recipe().output(), step.recipe().outputCount(), Integer::sum);
            }
        }
    }

    /** The live bag, measured the way the game fills it. */
    private static ObtainCapacity.Inventory bag(CompanionEntity companion) {
        Container inventory = companion.inventory();
        return new ObtainCapacity.Inventory() {
            @Override
            public int freeRoom(String itemId) {
                return StackSpace.freeRoom(inventory, itemId);
            }

            @Override
            public int maxStack(String itemId) {
                return StackSpace.maxStack(itemId);
            }

            @Override
            public int emptiedSlots(String itemId, int consumed) {
                return StackSpace.emptiedSlots(inventory, itemId, consumed);
            }
        };
    }

    private Set<String> itemsUsed(ObtainPlan plan, TaskContext c) {
        Set<String> used = new LinkedHashSet<>();
        for (ObtainStep step : plan.steps()) {
            used.addAll(StepEvidence.products(step, item, c.level(), tradingContext));
            switch (step) {
                case ObtainStep.Take take -> used.add(take.item());
                case ObtainStep.Pickup pickup -> used.add(pickup.item());
                case ObtainStep.Craft craft -> used.add(craft.item());
                case ObtainStep.Smelt smelt -> {
                    used.add(smelt.input());
                    used.add(smelt.output());
                }
                case ObtainStep.Mine mine -> {
                    used.add(mine.block());
                    if (mine.tool().vanillaItem() != null) {
                        used.add(mine.tool().vanillaItem());
                    }
                }
                case ObtainStep.VisitResource visit -> used.add(visit.block());
                case ObtainStep.Hunt hunt -> used.add(hunt.mob());
                case ObtainStep.Harvest harvest -> used.add(harvest.crop());
                case ObtainStep.Shear shear -> used.add(shear.mob());
                case ObtainStep.Milk ignored -> {}
                case ObtainStep.Explore ignored -> {}
                case ObtainStep.Trade trade -> {
                    dev.friendai.features.trading.TradeOffer offer = StepEvidence.offer(trade, tradingContext);
                    if (offer != null) {
                        used.add(offer.output().itemId());
                        for (var input : offer.effectiveInputs()) {
                            used.add(input.itemId());
                        }
                    }
                }
                case ObtainStep.InspectTrader ignored -> {}
                case ObtainStep.Travel ignored -> {}
            }
        }
        return used;
    }

    private TaskStatus succeed() {
        StringBuilder text = new StringBuilder("got ")
                .append(count)
                .append(' ')
                .append(item)
                .append(" in ")
                .append(stepsRun)
                .append(" steps");
        if (!history.isEmpty()) {
            text.append(": ");
            int shown = Math.min(history.size(), 8);
            for (int i = 0; i < shown; i++) {
                if (i > 0) {
                    text.append(", ");
                }
                text.append(history.get(i));
            }
            if (history.size() > shown) {
                text.append(", …");
            }
        }
        summary = text.toString();
        return TaskStatus.SUCCESS;
    }

    private TaskStatus fail(String text) {
        summary = text;
        return TaskStatus.FAILED;
    }

    private int have(CompanionEntity companion) {
        return AcquiredItems.have(companion, item);
    }

    private static int emptySlots(CompanionEntity companion) {
        int empty = 0;
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            if (companion.inventory().getItem(slot).isEmpty()) {
                empty++;
            }
        }
        return empty;
    }

    private static ItemMatcher itemMatcher(String id) {
        return ItemMatcher.parse(id).orElseThrow(() -> new IllegalArgumentException("unknown item: " + id));
    }

    /**
     * Whether to look through nearby storage first: once per task, when containers may be used and the next step does
     * not already take from a known container. Check for the finished item before spending materials or going out.
     */
    private boolean shouldTour(ObtainPlan plan) {
        if (touredContainers || !useContainers) return false;
        if (!plan.actionable() || plan.steps().isEmpty()) return true;
        ObtainStep first = plan.steps().get(0);
        return !(first instanceof ObtainStep.Take);
    }

    /**
     * Records the material source a failed step tried, so the next plan prefers another reachable source and stops
     * offering one that already failed twice. Only source-bearing steps count: a craft or a container take has no
     * source to exclude and its own repetition is already caught by the step-repeat guard.
     */
    /**
     * Widens a local search to an expedition when its surface sweep came back without evidence — the case where the
     * target was plainly past the local radius. Only a failed Explore that reports "search-exhausted" escalates, only
     * an owner request does, and only when the server allows expeditions and chunk loading; the widened scope then
     * carries the rest of this acquisition. A guest, a disabled server, or an already-widened search is unchanged.
     */
    private void escalateIfLocalSearchExhausted(TaskContext c, ObtainStep step, String cause) {
        if (!(step instanceof ObtainStep.Explore)) return;
        boolean exhausted = cause != null && cause.contains("search-exhausted");
        if (!exhausted) return;
        var settings = c.resourceSearchSettings();
        String next = dev.friendai.features.acquisition.SearchEscalation.nextScope(
                searchScope,
                true,
                caller != null && caller.access() == dev.friendai.execution.tool.AccessLevel.OWNER,
                settings.allowExpeditions(),
                settings.chunkLoadingEnabled());
        if (!next.equalsIgnoreCase(searchScope)) {
            searchScope = next;
            c.debug("obtain " + item + ": widening the search to an expedition after the local sweep found nothing");
        }
    }

    private void recordFailedSource(ObtainStep step, String cause) {
        switch (step) {
            case ObtainStep.Mine mine -> attempts.recordFailure(item, mine.block(), cause);
            case ObtainStep.Explore explore -> attempts.recordFailure(item, explore.block(), cause);
            case ObtainStep.VisitResource visit -> attempts.recordFailure(item, visit.block(), cause);
            case ObtainStep.Hunt hunt -> attempts.recordFailure(item, hunt.mob(), cause);
            case ObtainStep.Harvest harvest -> attempts.recordFailure(item, harvest.crop(), cause);
            case ObtainStep.Shear shear ->
                attempts.recordFailure(
                        item, shear.variant() == null ? shear.mob() : shear.mob() + "|" + shear.variant(), cause);
            case ObtainStep.Milk ignored -> attempts.recordFailure(item, "milk", cause);
            case ObtainStep.Trade trade -> attempts.recordFailure(item, trade.offerRef(), cause);
            default -> {}
        }
    }

    /**
     * The stop a blocked route earns: the typed refusal, every source the streak ruled out and the last child's own
     * account, so a report names the wall instead of "stuck at" or a spent step budget.
     */
    private String blockedText(String blocker, String cause) {
        StringBuilder text = new StringBuilder("can't reach ")
                .append(item)
                .append(": ")
                .append(blocker)
                .append(" on ")
                .append(attempts.repeatedBlockerAttempts())
                .append(" consecutive attempts");
        String sources = String.join(", ", attempts.repeatedBlockerSources());
        if (!sources.isBlank()) {
            text.append(" through ").append(sources);
        }
        if (cause != null && !cause.isBlank()) {
            text.append(": ").append(cause);
        }
        return text.toString();
    }

    private static String stepKey(ObtainStep step) {
        return switch (step) {
            case ObtainStep.Take take -> "take:" + take.item();
            case ObtainStep.Pickup pickup -> "pickup:" + pickup.item();
            case ObtainStep.Craft craft -> "craft:" + craft.item();
            case ObtainStep.Smelt smelt -> "smelt:" + smelt.input() + "->" + smelt.output();
            case ObtainStep.Mine mine -> "mine:" + mine.block();
            case ObtainStep.VisitResource visit ->
                "visit:" + visit.siteId() + ":" + visit.dimension() + ":" + visit.block();
            case ObtainStep.Hunt hunt -> "hunt:" + hunt.mob();
            case ObtainStep.Harvest harvest -> "harvest:" + harvest.crop();
            case ObtainStep.Shear shear ->
                "shear:" + shear.mob() + (shear.variant() == null ? "" : "/" + shear.variant());
            case ObtainStep.Milk ignored -> "milk";
            case ObtainStep.Explore explore -> "explore:" + explore.block();
            case ObtainStep.Trade trade -> "trade:" + trade.trader() + ":" + trade.offerRef();
            case ObtainStep.InspectTrader inspect -> "inspect:" + inspect.trader();
            case ObtainStep.Travel travel -> "travel:" + travel.dimension();
        };
    }

    private static String pastText(ObtainStep step) {
        return switch (step) {
            case ObtainStep.Take take -> "took " + take.count() + " " + take.item();
            case ObtainStep.Pickup pickup -> "picked up " + pickup.count() + " " + pickup.item();
            case ObtainStep.Craft craft ->
                craft.count() == 1 ? "crafted " + craft.item() : "crafted " + craft.count() + " × " + craft.item();
            case ObtainStep.Smelt smelt -> "smelted " + smelt.count() + " " + smelt.input();
            case ObtainStep.Mine mine -> "mined " + mine.count() + " " + mine.block();
            case ObtainStep.VisitResource visit -> "visited site " + visit.siteId() + " for " + visit.block();
            case ObtainStep.Hunt hunt -> "hunted " + hunt.count() + " " + hunt.mob();
            case ObtainStep.Harvest harvest -> "harvested " + harvest.count() + " " + harvest.crop();
            case ObtainStep.Shear shear -> "sheared " + shear.count() + " " + shear.mob();
            case ObtainStep.Milk milk -> "milked " + milk.count();
            case ObtainStep.Explore explore -> "explored for " + explore.block();
            case ObtainStep.Trade trade -> "traded " + trade.count() + " fill(s) with " + trade.trader();
            case ObtainStep.InspectTrader inspect -> "inspected " + inspect.trader();
            case ObtainStep.Travel travel -> "travelled to " + travel.dimension();
        };
    }

    /** Stops a child task without letting a failing stop take the caller down with it. */
    static void safeStop(Task task, TaskContext c) {
        try {
            task.stop(c);
        } catch (RuntimeException ignored) {
            // A task that cannot stop cleanly must not take the whole obtain down with it.
        }
    }

    /** Releases a naturally settled child exactly once; outer cancellation remains stop-only. */
    static void safeTerminate(Task task, TaskContext c) {
        if (task == null) return;
        safeStop(task, c);
        safeRelease(task, c);
    }

    /** Runs a child's terminal effects alone, for a child whose stop already ran during cancellation. */
    static void safeRelease(Task task, TaskContext c) {
        if (task == null) return;
        try {
            task.onTerminal(c);
        } catch (RuntimeException ignored) {
            // A child's terminal hook must not prevent the acquisition planner from continuing.
        }
    }

    private void clearCreativeCreation() {
        creativeCreationStep = false;
        creativePrototype = null;
        creativeRequested = 0;
        creativeDelivered = 0;
        currentStep = null;
    }

    /** Acquisition owns this nested step; container access and inventory movement are shared helpers. */
    private static final class TakeFromContainerTask implements Task {
        private final ContainerTakeRun run;

        private TakeFromContainerTask(ItemMatcher matcher, int count, Set<Long> unusable) {
            // The chest the item was seen in, live records first; the nearest visible container only as a last resort.
            this.run = new ContainerTakeRun(
                    matcher,
                    count,
                    null,
                    context -> ContainerAccess.withdrawals(context, matcher::accepts, CONTAINER_RADIUS),
                    true,
                    () -> "no storage container with " + matcher.label() + " within " + CONTAINER_RADIUS + " blocks",
                    unusable);
        }

        @Override
        public String type() {
            return "take_items";
        }

        @Override
        public void start(TaskContext c) {
            run.start(c);
        }

        @Override
        public TaskStatus tick(TaskContext c) {
            return run.tick(c);
        }

        @Override
        public void stop(TaskContext c) {
            run.stop(c);
        }

        @Override
        public String describe() {
            return run.describe();
        }

        @Override
        public String resultSummary() {
            return run.resultSummary();
        }

        @Override
        public List<DebugTarget> debugTargets() {
            return run.debugTargets();
        }
    }

    @Override
    public void stop(TaskContext c) {
        clearCreativeCreation();
        if (tour != null) {
            safeStop(tour, c);
            tour = null;
        }
        if (roomTask != null) {
            safeStop(roomTask, c);
            roomTask = null;
        }
        if (span != null) {
            span.finish("cancelled", "stopped", java.util.Map.of());
            span = null;
        }
        childContext = null;
        if (current != null) {
            safeStop(current, c);
            stoppedChild = current;
            current = null;
        }
        c.companion().getNavigation().stop();
    }

    @Override
    public void onTerminal(TaskContext c) {
        if (current != null) {
            safeTerminate(current, childContext == null ? c : childContext);
            current = null;
        }
        if (stoppedChild != null) {
            safeRelease(stoppedChild, c);
            stoppedChild = null;
        }
        if (tour != null) {
            safeTerminate(tour, c);
            tour = null;
        }
        if (span != null) {
            span.finish("finished", "terminal", java.util.Map.of());
            span = null;
        }
        childContext = null;
    }

    @Override
    public String describe() {
        String step = currentStep == null ? "planning" : ObtainText.stepText(currentStep);
        return "getting " + count + " " + item + ": step " + (stepsRun + 1) + " — " + step;
    }

    /**
     * One cheap per-tick reading of verified effects: a pickup of the wanted item and the running child's own stamp.
     * A tick that changed neither is not progress, however busy the task looked.
     */
    private void observeVerifiedProgress(CompanionEntity companion) {
        if (current != null) childTicks++;
        int have = have(companion);
        if (have > lastHave) {
            verifiedProgress += have - lastHave;
        }
        lastHave = have;
        if (current == null) return;
        long child = current.progressStamp();
        if (child != ProgressWatch.UNKNOWN && child != lastChildStamp) {
            lastChildStamp = child;
            verifiedProgress++;
        }
    }

    @Override
    public long progressStamp() {
        return verifiedProgress;
    }

    /**
     * A running child first. An explore step is additionally a declared wait under its own {@code exploreTicks}
     * budget: the parent's generic stall window must not cut a search that is doing exactly what it was asked to.
     */
    @Override
    public int waitingTicks() {
        if (current != null) {
            int child = current.waitingTicks();
            if (child >= 0) return child;
            if (currentStep instanceof ObtainStep.Explore) return childTicks;
        }
        return -1;
    }

    @Override
    public int waitingLimitTicks() {
        if (current != null) {
            if (current.waitingTicks() >= 0) return current.waitingLimitTicks();
            if (currentStep instanceof ObtainStep.Explore) return exploreTicks + EXPLORE_WAIT_MARGIN_TICKS;
        }
        return 0;
    }

    /**
     * Offers a plan computed elsewhere for this same item and count, together with the evidence it was computed from.
     * The first planning step reuses it only when its own fresh scan, the carried bag and the trading context still
     * match; otherwise it searches again. A plan that supplies less than this order asks for is never offered, because
     * it would report a shortfall the caller did not intend.
     */
    public void seedPlan(ObtainPlan plan, WorldFacts facts, Map<String, Integer> inventory, TradingContext trading) {
        if (plan == null || facts == null || trading != tradingContext) {
            return;
        }
        seeded = new ReusablePlan(facts, Map.copyOf(inventory), excludedSiteIds.size(), plan);
    }

    /** The scope this order currently searches under; escalation widens it after a failed local sweep. */
    public String searchScope() {
        return searchScope;
    }

    @Override
    public String debugStatus() {
        String step = currentStep == null ? "planning" : ObtainText.stepText(currentStep);
        String inner = current == null ? "" : current.debugStatus();
        String blocker = attempts.repeatedBlocker();
        return "step " + (stepsRun + 1) + "/" + maxSteps + " " + step
                + " have=" + lastHave + "/" + count
                + " tries=" + attempts.attemptedSources()
                + (blocker.isEmpty() ? "" : " blocked=" + blocker)
                + (inner.isEmpty() ? "" : " | " + inner)
                + " plan=" + lastPlanWork.evaluations() + "/" + lastPlanWork.copies() + "/"
                + lastPlanWork.providers()
                + " ms=" + millis(lastScanNanos) + "+" + millis(lastPlanNanos)
                + " reused=" + planReuses
                + " t=" + ticks + "/" + maxTicks;
    }

    private static long millis(long nanos) {
        return Math.max(0L, nanos) / 1_000_000L;
    }

    /**
     * One computed pass and the inputs that decided it, so the pass that follows a settled step is not searched again
     * when the scan reports the same evidence and the bag is the same: the settlement has just asked the world exactly
     * those questions, and a second identical search would only arrive at the same plan.
     */
    private record ReusablePlan(WorldFacts facts, Map<String, Integer> bag, int excludedSites, ObtainPlan plan) {}

    @Override
    public List<DebugTarget> debugTargets() {
        return current == null ? List.of() : current.debugTargets();
    }

    @Override
    public List<BlockPos> workClaims() {
        return current == null ? List.of() : current.workClaims();
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public Optional<TaskWorkResult> workResult() {
        if (lastHave < 0 || count <= 0) return Optional.empty();
        return ItemMatcher.parse(item).map(matcher -> {
            boolean complete = workStatus == TaskStatus.SUCCESS && lastHave >= count;
            String blocker = complete ? "" : summary.isBlank() ? "acquisition stopped before completion" : summary;
            String next = complete ? "continue with the next order step" : "try another source for the remaining items";
            return new TaskWorkResult(
                    List.of(new TaskWorkResult.Line(matcher.label(), count, lastHave, TaskWorkResult.Evidence.CARRIED)),
                    complete ? "complete" : lastHave > 0 ? "partial" : "blocked",
                    blocker,
                    next);
        });
    }

    /**
     * Saves the acquisition's own boundary rather than its child's: a child checkpoint restored on its own would
     * report a finished step as a finished order and drop the remaining demand. A local or station step is rebuilt by
     * replanning from the live bag, which is exactly how the parent continues; a nested search is never rebuilt here
     * because it must not restart under a fresh budget.
     */
    @Override
    public String saveData() {
        UUID principal = caller == null ? null : caller.uuid();
        if (principal == null) {
            return null;
        }
        return new Saved(
                        Saved.CURRENT_VERSION,
                        phaseOf(currentStep, current == null ? null : current.type()),
                        item,
                        count,
                        useContainers,
                        explore,
                        maxSteps,
                        maxTicks,
                        exploreRadius,
                        exploreBlocks,
                        exploreTicks,
                        searchScope,
                        principal,
                        originDimension == null ? "" : originDimension,
                        returnTried)
                .encode();
    }

    /** Carries the mission origin and return progress from a checkpoint before the task starts. */
    void restoreMission(String origin, boolean returnTried) {
        this.restoredOrigin = origin;
        this.restoredReturnTried = returnTried;
    }

    /** The phase of this acquisition now, so a batch that nests it can record the same boundary. */
    public Phase phase() {
        return phaseOf(currentStep, current == null ? null : current.type());
    }

    /** Where one acquisition was when it was saved. */
    public enum Phase {
        PLANNING,
        LOCAL,
        STATION,
        NESTED_SEARCH
    }

    /**
     * The phase of one acquisition step: a search child or an explore step is a nested search, a craft or smelt is a
     * station step, and anything else gathering without a child running is planning.
     */
    public static Phase phaseOf(ObtainStep step, String childType) {
        if (SearchResourceTask.TYPE.equals(childType)) return Phase.NESTED_SEARCH;
        if (step instanceof ObtainStep.Explore) return Phase.NESTED_SEARCH;
        if (step == null) return Phase.PLANNING;
        if (step instanceof ObtainStep.Craft || step instanceof ObtainStep.Smelt) return Phase.STATION;
        return Phase.LOCAL;
    }

    /**
     * The persisted boundary of one acquisition, bounded and versioned. It carries the effective options the task was
     * built with, so a reload rebuilds the same search reach whether {@code explore} was omitted or written out.
     */
    public record Saved(
            int version,
            Phase phase,
            String item,
            int count,
            boolean useContainers,
            boolean explore,
            int maxSteps,
            int maxTicks,
            int exploreRadius,
            int exploreBlocks,
            int exploreTicks,
            String searchScope,
            UUID principal,
            String originDimension,
            boolean returnTried) {
        /** Historical boundary without the mission origin/return progress. */
        public Saved(
                int version,
                Phase phase,
                String item,
                int count,
                boolean useContainers,
                boolean explore,
                int maxSteps,
                int maxTicks,
                int exploreRadius,
                int exploreBlocks,
                int exploreTicks,
                String searchScope,
                UUID principal) {
            this(
                    version,
                    phase,
                    item,
                    count,
                    useContainers,
                    explore,
                    maxSteps,
                    maxTicks,
                    exploreRadius,
                    exploreBlocks,
                    exploreTicks,
                    searchScope,
                    principal,
                    "",
                    false);
        }

        public static final int CURRENT_VERSION = 1;
        /** The largest descriptor this codec reads or writes; a bigger payload is not an acquisition boundary. */
        public static final int MAX_CHARS = 2048;

        private static final int MAX_ITEM_CHARS = 128;
        private static final int MAX_SCOPE_CHARS = 32;

        public Saved {
            item = item == null ? "" : item.strip();
            searchScope = searchScope == null || searchScope.isBlank() ? "local" : searchScope.strip();
            originDimension = originDimension == null ? "" : originDimension.strip();
        }

        public String encode() {
            JsonObject root = new JsonObject();
            root.addProperty("v", version);
            root.addProperty("phase", phase.name());
            root.addProperty("item", item);
            root.addProperty("count", count);
            root.addProperty("containers", useContainers);
            root.addProperty("explore", explore);
            root.addProperty("steps", maxSteps);
            root.addProperty("ticks", maxTicks);
            root.addProperty("radius", exploreRadius);
            root.addProperty("blocks", exploreBlocks);
            root.addProperty("searchTicks", exploreTicks);
            root.addProperty("scope", searchScope);
            if (principal != null) root.addProperty("principal", principal.toString());
            if (!originDimension.isBlank()) root.addProperty("origin", originDimension);
            if (returnTried) root.addProperty("returnTried", true);
            String text = root.toString();
            if (text.length() > MAX_CHARS) {
                throw new IllegalStateException("acquisition checkpoint exceeds size limit");
            }
            return text;
        }

        /** @return the boundary, or empty for a payload this version did not write or that is out of range */
        public static Optional<Saved> decode(String data) {
            if (data == null || data.length() > MAX_CHARS) {
                return Optional.empty();
            }
            try {
                JsonObject root = JsonParser.parseString(data).getAsJsonObject();
                int version = root.get("v").getAsInt();
                if (version != CURRENT_VERSION) {
                    return Optional.empty();
                }
                Saved saved = new Saved(
                        version,
                        Phase.valueOf(root.get("phase").getAsString()),
                        root.get("item").getAsString(),
                        root.get("count").getAsInt(),
                        root.get("containers").getAsBoolean(),
                        root.get("explore").getAsBoolean(),
                        root.get("steps").getAsInt(),
                        root.get("ticks").getAsInt(),
                        root.get("radius").getAsInt(),
                        root.get("blocks").getAsInt(),
                        root.get("searchTicks").getAsInt(),
                        root.get("scope").getAsString(),
                        root.has("principal")
                                ? UUID.fromString(root.get("principal").getAsString())
                                : null,
                        root.has("origin") && root.get("origin").isJsonPrimitive()
                                ? root.get("origin").getAsString()
                                : "",
                        root.has("returnTried")
                                && root.get("returnTried").isJsonPrimitive()
                                && root.get("returnTried").getAsBoolean());
                return saved.valid() ? Optional.of(saved) : Optional.empty();
            } catch (RuntimeException malformed) {
                return Optional.empty();
            }
        }

        boolean valid() {
            return !item.isBlank()
                    && item.length() <= MAX_ITEM_CHARS
                    && count >= 1
                    && maxSteps >= 1
                    && maxTicks >= 1
                    && exploreRadius >= 0
                    && exploreBlocks >= 0
                    && exploreTicks >= 0
                    && searchScope.length() <= MAX_SCOPE_CHARS;
        }
    }
}
