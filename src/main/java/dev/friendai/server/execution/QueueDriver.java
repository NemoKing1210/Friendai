package dev.friendai.server.execution;

import com.google.gson.JsonObject;
import dev.friendai.agent.autonomy.AutonomousWork;
import dev.friendai.agent.plan.PlannerScope;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.queue.ErrandTripPolicy;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.GuardFacts;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.JobState;
import dev.friendai.execution.queue.PlanCursor;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanInterpreter;
import dev.friendai.execution.queue.PlanOptions;
import dev.friendai.execution.queue.PlanRecord;
import dev.friendai.execution.queue.PlanStatus;
import dev.friendai.execution.queue.QueuePolicy;
import dev.friendai.execution.queue.QueueSave;
import dev.friendai.execution.queue.QueueText;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.features.coordination.minecraft.tool.HandoffValidation;
import dev.friendai.features.creative.CreativeActionContext;
import dev.friendai.server.configuration.ServerSettings;
import dev.friendai.task.TaskContext;
import dev.friendai.task.interact.ContainerAccess;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.task.plan.PlanStepFactory;
import dev.friendai.task.plan.StepFactory;
import dev.friendai.task.queue.CompanionGuardFacts;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Owns queued jobs, plan progression, guard results and task factories for one execution coordinator. */
public final class QueueDriver {
    private final ExecutionCoordinator coordinator;
    private JobQueue queue;
    private ServerSettings queueSettings = ServerSettings.DEFAULTS;
    private final Map<Long, StepFactory> factories = new HashMap<>();
    private final Map<Long, Map<String, PlanStepFactory>> structuredFactories = new HashMap<>();
    private final Map<Long, String> blockedPlans = new HashMap<>();
    private final Set<Long> awaitingDecision = new HashSet<>();
    private final Set<Long> autonomousPlans = new HashSet<>();
    private final Map<Long, List<TaskWorkResult>> structuredWork = new HashMap<>();
    private long blockedSince = -1;
    private long nextPoll;
    private CompanionGuardFacts sharedFacts;
    private long pendingTravelled = -1;

    QueueDriver(ExecutionCoordinator coordinator) {
        this.coordinator = coordinator;
        this.queue = new JobQueue(queueSettings.queueLimits());
    }

    JobQueue queue() {
        return queue;
    }

    void advanceClock() {
        queue.advanceClock();
    }

    void markRunning(long id) {
        queue.markRunning(id);
    }

    JobQueue.FailureOutcome fail(long id, String reason) {
        return fail(id, reason, java.util.Optional.empty(), java.util.Optional.empty());
    }

    JobQueue.FailureOutcome fail(
            long id,
            String reason,
            java.util.Optional<dev.friendai.execution.TaskWorkResult> workResult,
            java.util.Optional<dev.friendai.agent.recover.FailureKind> typedCause) {
        dev.friendai.agent.recover.FailureKind kind = typedCause
                .or(() -> workResult.flatMap(result -> causeOfCode(result.reasonCode())))
                .orElseGet(() -> new dev.friendai.agent.recover.RecoveryAdvisor()
                        .diagnose("", reason, java.util.Set.of())
                        .kind());
        return queue.fail(id, reason, JobQueue.RetryCause.of(kind));
    }

    /** Typed failure reason codes carried by a TaskWorkResult, before any display-text fallback. */
    private static java.util.Optional<dev.friendai.agent.recover.FailureKind> causeOfCode(String code) {
        if (code == null || code.isBlank()) return java.util.Optional.empty();
        String normalized = code.strip().toLowerCase(java.util.Locale.ROOT);
        if (normalized.contains("temporary")
                || normalized.contains("occupied")
                || normalized.contains("unavailable")
                || normalized.contains("chunk")
                || normalized.contains("retry")) {
            return java.util.Optional.of(dev.friendai.agent.recover.FailureKind.TEMPORARY);
        }
        if (normalized.contains("policy")
                || normalized.contains("protected")
                || normalized.contains("forbidden")
                || normalized.contains("denied")) {
            return java.util.Optional.of(dev.friendai.agent.recover.FailureKind.FORBIDDEN);
        }
        if (normalized.contains("unreachable")) {
            return java.util.Optional.of(dev.friendai.agent.recover.FailureKind.UNREACHABLE);
        }
        if (normalized.contains("missing")) {
            return java.util.Optional.of(dev.friendai.agent.recover.FailureKind.MISSING_ITEM);
        }
        return java.util.Optional.empty();
    }

    JobQueue.FailureOutcome failPermanently(long id, String reason) {
        return queue.failPermanently(id, reason);
    }

    void finish(long id, String summary) {
        queue.finish(id, summary);
    }

    void remove(long id) {
        queue.remove(id);
        // A row kept as another step's blocker can be retried, so its factory outlives the settlement.
        if (queue.job(id).isEmpty()) factories.remove(id);
    }

    void cancelJob(long id) {
        queue.cancel(id);
    }

    void cancelJob(long id, String reason) {
        queue.cancel(id, reason);
    }

    void cancelPlan(long id) {
        queue.cancelPlan(id);
    }

    void requeue(long id) {
        queue.requeue(id);
    }

    List<Long> expiredPlans() {
        return queue.expiredPlans();
    }

    long nextExpiredPlan() {
        return queue.nextExpiredPlan();
    }

    void markAwaitingDecision(long id) {
        awaitingDecision.add(id);
    }

    void clearAwaitingDecision(long id) {
        awaitingDecision.remove(id);
    }

    void clearBlockedPlan(long id) {
        blockedPlans.remove(id);
    }

    void resetBlockedClock() {
        blockedSince = -1;
    }

    void deferNextPoll(long interval) {
        nextPoll = queue.clock() + interval;
    }

    boolean pollDue() {
        return queue.clock() >= nextPoll;
    }

    boolean isAutonomous(long planId) {
        return autonomousPlans.contains(planId);
    }

    /**
     * True for a plan free time queued itself. The mark is in memory and is dropped by a restart, while the plan's goal
     * prefix is saved with the queue, so the saved marker is honoured whenever the mark is missing.
     */
    boolean autonomousPlan(long planId) {
        if (autonomousPlans.contains(planId)) return true;
        return planId > 0
                && queue.plan(planId)
                        .map(plan -> plan.goal().startsWith(AutonomousWork.PLAN_PREFIX))
                        .orElse(false);
    }

    /**
     * Whether one job's tool may start now. A job of an autonomous plan must not build while
     * {@code autonomy.allowBuilding} is off, and the answer is read at the step, so a setting switched while the plan
     * waited is honoured. A job the owner queued keeps every tool.
     *
     * @param placesBlocks whether the tool raises, places or clears construction
     */
    boolean autonomyAllows(long planId, String tool, boolean placesBlocks) {
        if (!placesBlocks) return true;
        return AutonomousWork.mayStart(
                autonomousPlan(planId), coordinator.settings().autonomy().allowBuilding(), true);
    }

    /**
     * Whether a tool raises, places or clears construction. The activation boundary asks this rather than the markup a
     * factory could ignore, so a tool the runtime never registered is still refused when its name is a building one.
     */
    private boolean builds(String tool) {
        if (coordinator.markedBuildingTools().contains(tool)) return true;
        return PlannerScope.builds(tool, coordinator.buildToolGroups().get(tool));
    }

    long totalTravelledDistance() {
        return sharedFacts == null ? 0 : sharedFacts.totalTravelledDistance();
    }

    GuardFacts refreshFacts(CompanionEntity companion) {
        if (sharedFacts == null) sharedFacts = new CompanionGuardFacts(companion);
        sharedFacts.refresh();
        applyPendingTravelled();
        return sharedFacts;
    }

    GuardFacts refreshPlanFacts(CompanionEntity companion, PlanRecord plan) {
        if (sharedFacts == null) sharedFacts = new CompanionGuardFacts(companion);
        // A flat plan has no saved cursor, so its facts expose the time since it was added and no distance baseline
        // rather than pretending the queue's own start is the plan's.
        sharedFacts.refresh(
                plan.cursor() == null ? plan.addedTick() : plan.cursor().startTick(),
                plan.cursor() == null ? -1 : plan.cursor().startDistance());
        applyPendingTravelled();
        return sharedFacts;
    }

    private void applyPendingTravelled() {
        if (pendingTravelled >= 0 && sharedFacts != null) {
            sharedFacts.restoreTravelled(pendingTravelled);
            pendingTravelled = -1;
        }
    }

    /** Remembers the odometer in the queue so plan baselines survive a save and reload. */
    void rememberTravelled() {
        if (sharedFacts == null) return;
        queue.travelledDistance(Math.max(queue.travelledDistance(), sharedFacts.totalTravelledDistance()));
    }

    JobQueue.Result skipJob(long id) {
        Job job = queue.job(id).orElse(null);
        if (job == null) return JobQueue.Result.error("unknown job #" + id);
        JobQueue.Result result = queue.skip(id, Job.SKIP_OWNER);
        if (!result.ok()) return result;
        if (job.planId() == 0) {
            remove(job.id());
        } else if (isStructuredPlan(job.planId())) {
            advanceStructuredPlan(job.planId(), new PlanInterpreter.ActionResult.Succeeded());
        } else if (queue.planStatus(job.planId()) == PlanStatus.DONE
                || queue.planStatus(job.planId()) == PlanStatus.FAILED) {
            finishPlan(
                    job.planId(),
                    QueueText.planSummary(queue, job.planId()),
                    queue.planStatus(job.planId()) == PlanStatus.DONE);
        }
        return result;
    }

    Job enqueue(QueuedStep step) {
        return queue.addDirect(step);
    }

    JobQueue.Added enqueuePlan(String goal, List<QueuedStep> steps, PlanOptions options) {
        return queue.addPlan(goal, steps, options);
    }

    long enqueueStructuredPlan(
            String goal, PlanDefinition definition, PlanOptions options, long startTick, long distance) {
        long id = queue.addStructuredPlan(goal, definition, options);
        queue.updatePlanCursor(id, PlanCursor.start(startTick, distance));
        return id;
    }

    JobQueue.Result clear() {
        factories.clear();
        structuredFactories.clear();
        awaitingDecision.clear();
        autonomousPlans.clear();
        blockedPlans.clear();
        resetAfterClear();
        return queue.clear();
    }

    void clearFactory(long id) {
        factories.remove(id);
    }

    void clearFactories() {
        factories.clear();
        structuredFactories.clear();
    }

    void clearPlanState() {
        blockedPlans.clear();
        awaitingDecision.clear();
    }

    void removeAwaitingDecision(long id) {
        awaitingDecision.remove(id);
    }

    void clearAwaitingDecisions() {
        awaitingDecision.clear();
    }

    void addStructuredFactories(long planId, Map<String, PlanStepFactory> planFactories) {
        structuredFactories.put(planId, Map.copyOf(planFactories));
    }

    void pruneFactories() {
        factories.keySet().removeIf(id -> queue.job(id).isEmpty());
    }

    void clearFactoryForRemovedJobs() {
        factories.keySet().removeIf(id -> queue.job(id).isEmpty());
    }

    void addFactory(long jobId, StepFactory factory) {
        factories.put(jobId, factory);
    }

    void markAutonomous(long planId) {
        autonomousPlans.add(planId);
    }

    void unmarkAutonomous(long planId) {
        autonomousPlans.remove(planId);
    }

    void resetAfterClear() {
        blockedSince = -1;
        nextPoll = 0;
    }

    boolean isAwaitingDecision() {
        awaitingDecision.removeIf(id -> queue.planStatus(id) != PlanStatus.NEEDS_DECISION);
        return !awaitingDecision.isEmpty();
    }

    void rebuildAwaitingDecisionState() {
        awaitingDecision.clear();
        for (PlanRecord plan : queue.plans())
            if (queue.planStatus(plan.id()) == PlanStatus.NEEDS_DECISION) awaitingDecision.add(plan.id());
    }

    void cancelPlanAndFinish(long id, String summary) {
        cancelPlanAndFinish(id, summary, TaskDisposition.CANCELLED);
    }

    void cancelPlanAndFinish(long id, String summary, TaskDisposition disposition) {
        List<Job> pending = queue.jobsOfPlan(id).stream()
                .filter(job -> !JobQueue.terminal(job))
                .toList();
        queue.cancelPlan(id);
        pending.forEach(job -> coordinator.publishQueuedCancellation(job, summary));
        finishPlan(id, summary, disposition);
    }

    void applySettings(ServerSettings settings) {
        if (settings == null || queueSettings == settings) return;
        queue.setLimits(settings.queueLimits());
        queueSettings = settings;
    }

    void restore(
            QueueSave.Decoded decoded,
            Map<Long, StepFactory> restoredFactories,
            Map<Long, Map<String, PlanStepFactory>> restoredPlanFactories) {
        applySettings(coordinator.settings());
        queue = decoded.queue();
        queue.setLimits(queueSettings.queueLimits());
        factories.clear();
        factories.putAll(restoredFactories);
        structuredFactories.clear();
        restoredPlanFactories.forEach((id, map) -> structuredFactories.put(id, Map.copyOf(map)));
        awaitingDecision.clear();
        nextPoll = 0;
        // The saved odometer continues where it stopped, so a plan's saved baseline still measures.
        pendingTravelled = queue.travelledDistance();
    }

    public Optional<Job> next(GuardFacts facts) {
        return QueuePolicy.next(queue, facts);
    }

    /**
     * One dispatch boundary for every kind of queued work: a ready job and a structured plan that can still emit an
     * action are compared by the same priority rule, so a conditional order is not held behind lower-priority ready
     * jobs merely because it has no materialized job yet. A plan advances only when it wins, at most one interpreter
     * step per dispatch, and its emitted action joins the ordinary ready set; if that action cannot run, the work
     * that was already ready keeps the body. An explicit interruption is not part of this comparison: a direct task
     * and an owner stop take the body at their own safe boundary.
     */
    Optional<Job> nextReady() {
        GuardFacts facts = coordinator.facts();
        skipUnmet(facts);
        Optional<Job> ready = next(facts);
        Optional<Job> errandTrip = errandTripHead(facts, ready);
        if (errandTrip.isPresent()) ready = errandTrip;
        java.util.Set<Long> considered = new java.util.HashSet<>();
        // One dispatch may inspect several structured plans: a higher-priority tree waiting for unknown world
        // evidence must not starve another runnable tree on every poll. Each tree gets at most one interpreter step
        // here, priority among executable work stays strict, and a tree whose fact is still unavailable keeps its
        // cursor and is reconsidered when the evidence changes.
        while (true) {
            PlanRecord plan = nextStructuredPlan(considered).orElse(null);
            if (plan == null
                    || (ready.isPresent() && plan.priority() <= ready.get().priority())) return ready;
            considered.add(plan.id());
            PlanInterpreter.Event event =
                    advanceStructuredPlanEvent(plan.id(), new PlanInterpreter.ActionResult.None(), Optional.empty());
            if (event instanceof PlanInterpreter.Event.EmitAction) {
                skipUnmet(facts);
                return next(facts);
            }
            if (event instanceof PlanInterpreter.Event.Undecided undecided) {
                noticeUndecided(plan, undecided.reason() + " at " + undecided.path());
                continue;
            }
            ready = next(facts);
        }
    }

    private static boolean isErrandTool(String tool) {
        return "pickup_items".equals(tool) || "store_items".equals(tool);
    }

    /**
     * A compatible nearby errand trip may reorder ready errands of the same priority and principal toward a shorter
     * shared route. It never displaces a higher-priority order or a non-errand ready job of the same priority, and an
     * errand that fails its live capacity, destination, reservation or route check simply stays independent work.
     */
    private Optional<Job> errandTripHead(GuardFacts facts, Optional<Job> ready) {
        CompanionEntity companion = coordinator.companion();
        if (companion == null || !(companion.level() instanceof ServerLevel level)) return Optional.empty();
        if (queue.jobs().size() < 2) return Optional.empty();
        List<Job> errands = new ArrayList<>();
        for (Job job : queue.jobs()) {
            if (!isErrandTool(job.tool())) continue;
            if (!QueuePolicy.ready(queue, job, facts)) continue;
            errands.add(job);
            if (errands.size() >= 8) break;
        }
        if (errands.size() < 2) return Optional.empty();
        int bestPriority = Integer.MIN_VALUE;
        for (Job errand : errands) bestPriority = Math.max(bestPriority, errand.priority());
        if (ready.isPresent()) {
            Job head = ready.get();
            if (head.priority() > bestPriority) return Optional.empty();
            if (head.priority() == bestPriority && !isErrandTool(head.tool())) return Optional.empty();
        }
        long earliestNonErrand = Long.MAX_VALUE;
        for (Job job : queue.jobs()) {
            if (job.priority() != bestPriority || isErrandTool(job.tool())) continue;
            if (!QueuePolicy.ready(queue, job, facts)) continue;
            earliestNonErrand = Math.min(earliestNonErrand, job.order());
        }
        java.util.UUID principal = ready.map(Job::principal).orElse(null);
        List<Job> group = new ArrayList<>();
        for (Job errand : errands) {
            if (errand.priority() != bestPriority) continue;
            if (errand.order() >= earliestNonErrand) continue;
            if (principal != null && !java.util.Objects.equals(principal, errand.principal())) continue;
            group.add(errand);
        }
        if (principal == null && !group.isEmpty()) {
            java.util.UUID firstPrincipal = group.getFirst().principal();
            group.removeIf(errand -> !java.util.Objects.equals(firstPrincipal, errand.principal()));
        }
        if (group.size() < 2) return Optional.empty();
        List<ErrandTripPolicy.Errand> entries = new ArrayList<>();
        for (Job errand : group) {
            resolveErrand(errand, level, companion).ifPresent(entries::add);
        }
        if (entries.size() < 2) return Optional.empty();
        ErrandTripPolicy.Trip trip = ErrandTripPolicy.plan(
                        companion.getX(), companion.getY(), companion.getZ(), entries, queue.clock())
                .orElse(null);
        if (trip == null) return Optional.empty();
        Job chosen = queue.job(trip.firstJobId()).orElse(null);
        return Optional.ofNullable(chosen);
    }

    private Optional<ErrandTripPolicy.Errand> resolveErrand(Job job, ServerLevel level, CompanionEntity companion) {
        JsonObject args = job.args();
        long deadline = queue.plan(job.planId()).map(PlanRecord::deadlineTick).orElse(0L);
        if ("pickup_items".equals(job.tool())) {
            if (args.has("placed")
                    && args.get("placed").isJsonPrimitive()
                    && args.get("placed").getAsBoolean()) {
                return Optional.empty();
            }
            int radius = args.has("radius") && args.get("radius").isJsonPrimitive()
                    ? Math.max(1, Math.min(16, args.get("radius").getAsInt()))
                    : 8;
            ItemMatcher filter = null;
            if (args.has("item") && args.get("item").isJsonPrimitive()) {
                filter = ItemMatcher.parse(args.get("item").getAsString()).orElse(null);
                if (filter == null) return Optional.empty();
            }
            Vec3 origin = companion.position();
            AABB box = new AABB(origin, origin).inflate(radius);
            ItemMatcher wanted = filter;
            ItemEntity nearest = null;
            double nearestDistance = Double.MAX_VALUE;
            for (ItemEntity drop : level.getEntitiesOfClass(
                    ItemEntity.class,
                    box,
                    entity -> entity.isAlive()
                            && !entity.getItem().isEmpty()
                            && companion.canCollect(entity)
                            && (wanted == null || wanted.test(entity.getItem())))) {
                if (!companion.inventory().canAddItem(drop.getItem())) continue;
                double distance = drop.distanceToSqr(origin);
                if (distance < nearestDistance) {
                    nearestDistance = distance;
                    nearest = drop;
                }
            }
            if (nearest == null) return Optional.empty();
            return Optional.of(new ErrandTripPolicy.Errand(
                    job.id(),
                    ErrandTripPolicy.Kind.PICKUP,
                    nearest.getX(),
                    nearest.getY(),
                    nearest.getZ(),
                    job.priority(),
                    job.order(),
                    deadline,
                    true));
        }
        if ("store_items".equals(job.tool())) {
            if (!numeric(args, "x") || !numeric(args, "y") || !numeric(args, "z")) return Optional.empty();
            BlockPos target = new BlockPos(
                    args.get("x").getAsInt(),
                    args.get("y").getAsInt(),
                    args.get("z").getAsInt());
            if (!level.hasChunkAt(target)) return Optional.empty();
            Container container = ContainerAccess.at(level, target).orElse(null);
            if (container == null) return Optional.empty();
            ItemMatcher matcher = null;
            if (args.has("item") && args.get("item").isJsonPrimitive()) {
                matcher = ItemMatcher.parse(args.get("item").getAsString()).orElse(null);
                if (matcher == null) return Optional.empty();
            }
            int requested = args.has("count") && args.get("count").isJsonPrimitive()
                    ? Math.max(1, args.get("count").getAsInt())
                    : Integer.MAX_VALUE;
            int held = 0;
            boolean room = false;
            for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
                ItemStack stack = companion.inventory().getItem(slot);
                if (stack.isEmpty() || (matcher != null && !matcher.test(stack))) continue;
                held += stack.getCount();
                if (!room) room = hasContainerRoom(container, stack);
            }
            int reserved = 0;
            if (matcher != null && !matcher.isWildcard() && !matcher.label().startsWith("#")) {
                reserved = HandoffValidation.reservedFor(companion, matcher.label());
            }
            if (held - reserved <= 0 || !room) return Optional.empty();
            if (requested < 1) return Optional.empty();
            return Optional.of(new ErrandTripPolicy.Errand(
                    job.id(),
                    ErrandTripPolicy.Kind.DROP_OFF,
                    target.getX() + 0.5,
                    target.getY(),
                    target.getZ() + 0.5,
                    job.priority(),
                    job.order(),
                    deadline,
                    true));
        }
        return Optional.empty();
    }

    private static boolean hasContainerRoom(Container container, ItemStack stack) {
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            if (!container.canPlaceItem(slot, stack)) continue;
            ItemStack existing = container.getItem(slot);
            if (existing.isEmpty()) return true;
            if (existing.is(stack.getItem())
                    && existing.getCount() < Math.min(existing.getMaxStackSize(), container.getMaxStackSize())) {
                return true;
            }
        }
        return false;
    }

    private static boolean numeric(JsonObject args, String key) {
        return args.has(key)
                && args.get(key).isJsonPrimitive()
                && args.get(key).getAsJsonPrimitive().isNumber();
    }

    public Job nextGuardSkip(GuardFacts facts) {
        for (Job job : queue.jobs()) {
            if (job.state() != dev.friendai.execution.queue.JobState.PENDING
                    || job.onUnmet() != dev.friendai.execution.queue.GuardAction.SKIP) continue;
            // A held job is neither run nor skipped: its guard is only evaluated once the owner lets it go, its
            // dependencies are done and any retry backoff has elapsed.
            if (QueuePolicy.held(queue, job, facts)
                    || !QueuePolicy.dependenciesDone(queue, job)
                    || job.retryAtTick() > queue.clock()) continue;
            if (QueuePolicy.guardConfirmedUnmet(queue, job, facts)) return job;
        }
        return null;
    }

    public PlanInterpreter.Transition advance(
            PlanDefinition definition, PlanCursor cursor, GuardFacts facts, PlanInterpreter.ActionResult result) {
        return PlanInterpreter.advance(definition, cursor, facts, result);
    }

    public StepFactory factory(long jobId) {
        return factories.get(jobId);
    }

    public PlanStepFactory planFactory(long planId, String tool) {
        return structuredFactories.getOrDefault(planId, Map.of()).get(tool);
    }

    public Optional<PlanRecord> nextStructuredPlan() {
        return nextStructuredPlan(Set.of());
    }

    private Optional<PlanRecord> nextStructuredPlan(Set<Long> skip) {
        PlanRecord selected = null;
        boolean anyHolds = queue.hasHolds();
        GuardFacts facts = anyHolds ? coordinator.facts() : null;
        for (PlanRecord plan : queue.plans()) {
            if (skip.contains(plan.id())) continue;
            if (plan.cursor() == null
                    || !plan.cursor().pendingActionPath().isEmpty()
                    || plan.cursor().stack().isEmpty()) continue;
            // A held structured plan emits no action; its interpreter only moves once the hold lets it.
            if (anyHolds && QueuePolicy.planHeld(queue, plan.id(), facts)) continue;
            if (selected == null
                    || plan.priority() > selected.priority()
                    || plan.priority() == selected.priority() && plan.addedTick() < selected.addedTick()) {
                selected = plan;
            }
        }
        return Optional.ofNullable(selected);
    }

    private void noticeUndecided(PlanRecord plan, String reason) {
        String bounded = QueueText.truncate("waiting for " + reason, QueueText.MAX_BLOCKED_REASON);
        if (bounded.equals(blockedPlans.get(plan.id()))) return;
        blockedPlans.put(plan.id(), bounded);
        PlanInterpreter.Remaining remaining = PlanInterpreter.remaining(plan, 0, coordinator.planFacts(plan));
        coordinator.publishPlanBlocked(
                plan.id(), plan.goal(), 0L, "", bounded, remaining.actions(), remaining.exact(), Optional.empty());
    }

    boolean isStructuredPlan(long planId) {
        return queue.plan(planId)
                .map(plan -> plan.definition() != null && plan.cursor() != null)
                .orElse(false);
    }

    void advanceStructuredPlan(long planId, PlanInterpreter.ActionResult result) {
        advanceStructuredPlan(planId, result, Optional.empty());
    }

    void advanceStructuredPlan(long planId, PlanInterpreter.ActionResult result, Optional<TaskWorkResult> workResult) {
        advanceStructuredPlanEvent(planId, result, workResult);
    }

    private PlanInterpreter.Event advanceStructuredPlanEvent(
            long planId, PlanInterpreter.ActionResult result, Optional<TaskWorkResult> workResult) {
        if (workResult.isPresent()) throughputRecord(planId, workResult.get());
        PlanRecord plan = queue.plan(planId).orElse(null);
        if (plan == null || plan.cursor() == null) return null;
        var transition = advance(plan.definition(), plan.cursor(), coordinator.planFacts(plan), result);
        queue.updatePlanCursor(planId, transition.cursor());
        if (transition.event() instanceof PlanInterpreter.Event.EmitAction emit) {
            blockedPlans.remove(planId);
            QueuedStep action = emit.step();
            PlanStepFactory factory = planFactory(planId, action.tool());
            if (factory == null) {
                queue.cancelPlan(planId);
                finishPlan(planId, "task factory is unavailable for " + action.tool() + " at " + emit.path(), false);
                return transition.event();
            }
            // A step re-emitted from a tree free time drafted may be a building step the switch has since withheld. The
            // interpreter only runs the action once it is emitted, so the plan ends with the refusal instead of
            // running.
            if (!autonomyAllows(planId, action.tool(), builds(action.tool()))) {
                String refusal = AutonomousWork.refusal(action.tool());
                finishPlan(planId, refusal, false);
                return transition.event();
            }
            CreativeActionContext actionContext =
                    coordinator.actionContext(action.principal(), action.creativeSensitive());
            TaskContext taskContext = coordinator.queueTaskContext(actionContext);
            if (!factory.authorized(taskContext, action)) {
                queue.cancelPlan(planId);
                finishPlan(planId, "access to " + action.tool() + " was revoked at " + emit.path(), false);
                return transition.event();
            }
            try {
                coordinator.requireCreativeAuthorization(action.principal(), action.creativeSensitive());
                QueuedStep emitted = new QueuedStep(
                        action.tool(),
                        action.args(),
                        action.priority(),
                        action.guards(),
                        action.onUnmet(),
                        action.onFailure(),
                        action.maxAttempts(),
                        List.of(),
                        action.principal(),
                        action.creativeSensitive());
                Job job = queue.addJob(planId, emitted);
                queue.updatePlanCursor(
                        planId, queue.plan(planId).orElseThrow().cursor().withPendingJob(job.id()));
                factories.put(job.id(), context -> factory.create(context, emitted));
            } catch (RuntimeException exception) {
                queue.cancelPlan(planId);
                finishPlan(planId, "could not emit action at " + emit.path() + ": " + exception.getMessage(), false);
            }
        } else if (transition.event() instanceof PlanInterpreter.Event.Complete) {
            blockedPlans.remove(planId);
            finishPlan(planId, "conditional plan completed", true);
        } else if (transition.event() instanceof PlanInterpreter.Event.Failed failed) {
            blockedPlans.remove(planId);
            queue.cancelPlan(planId);
            finishPlan(planId, failed.path() + ": " + failed.reason(), false);
        }
        // An Undecided event keeps the updated cursor and emits nothing: the plan waits until the fact it needs can be
        // read, and the plan row says which one.
        return transition.event();
    }

    void skipUnmet(GuardFacts facts) {
        Job job;
        while ((job = nextGuardSkip(facts)) != null) {
            queue.skip(job.id(), Job.SKIP_CONDITION);
            if (isStructuredPlan(job.planId()))
                advanceStructuredPlan(job.planId(), new PlanInterpreter.ActionResult.Succeeded());
            else if (job.planId() > 0 && queue.planStatus(job.planId()) != PlanStatus.ACTIVE)
                finishPlan(
                        job.planId(),
                        QueueText.planSummary(queue, job.planId()),
                        queue.planStatus(job.planId()) == PlanStatus.DONE);
        }
    }

    void handleStructuredActionFailure(long planId, long jobId, String reason) {
        handleStructuredActionFailure(planId, jobId, reason, TaskDisposition.FAILED, Optional.empty());
    }

    void handleStructuredActionFailure(long planId, long jobId, String reason, TaskDisposition disposition) {
        handleStructuredActionFailure(planId, jobId, reason, disposition, Optional.empty());
    }

    void handleStructuredActionFailure(
            long planId, long jobId, String reason, TaskDisposition disposition, Optional<TaskWorkResult> workResult) {
        PlanRecord plan = queue.plan(planId).orElse(null);
        if (plan == null) return;
        FailurePolicy policy = queue.job(jobId).map(Job::onFailure).orElse(plan.onFailure());
        switch (policy) {
            case SKIP -> {
                // The plan continues past this step, so its row records an omission rather than leaving a cancelled
                // action that the archive would report as unfinished work. A row its own retry policy already skipped
                // keeps the failure text it settled with. Measured work from the omitted step stays in the plan tally.
                workResult.ifPresent(result -> throughputRecord(planId, result));
                queue.job(jobId)
                        .filter(job -> job.state() != JobState.SKIPPED)
                        .ifPresent(job -> queue.skip(jobId, reason));
                advanceStructuredPlan(planId, new PlanInterpreter.ActionResult.Succeeded());
            }
            case STOP_PLAN -> {
                queue.cancelPlan(planId);
                finishPlan(planId, reason, disposition);
            }
            case ASK -> {
                awaitingDecision.add(planId);
                notifyBlocked(planId, jobId, reason, workResult);
            }
        }
    }

    void notifyBlocked(long planId, long jobId, String reason) {
        notifyBlocked(planId, jobId, reason, Optional.empty());
    }

    void notifyBlocked(long planId, long jobId, String reason, Optional<TaskWorkResult> workResult) {
        Job job = queue.job(jobId).orElse(null);
        if (job == null) return;
        PlanRecord plan = queue.plan(planId).orElse(null);
        String goal = plan == null ? "" : plan.goal();
        // A structured plan emits its jobs one step at a time, so the pending count is not the work left; the
        // interpreter's committed path is. A flat plan stores a definition with a null cursor, so the distinguishing
        // fact is the cursor, not the definition: walking the interpreter from a fresh start would count finished
        // steps again.
        long pending = queue.jobsOfPlan(planId).stream()
                .filter(candidate -> candidate.state() == JobState.PENDING)
                .count();
        PlanInterpreter.Remaining remaining = PlanInterpreter.remaining(
                plan, (int) Math.min(Integer.MAX_VALUE, pending), plan == null ? null : coordinator.planFacts(plan));
        String bounded = QueueText.truncate(reason, QueueText.MAX_BLOCKED_REASON);
        blockedPlans.put(planId, bounded);
        coordinator.publishPlanBlocked(
                planId,
                goal,
                jobId,
                job.tool(),
                bounded,
                remaining.actions(),
                remaining.exact(),
                workResult == null ? Optional.empty() : workResult);
    }

    void finishPlan(long id, String summary, boolean success) {
        finishPlan(id, summary, success ? TaskDisposition.SUCCESS : TaskDisposition.FAILED);
    }

    void finishPlan(long id, String summary, TaskDisposition disposition) {
        finishPlan(id, summary, disposition, Optional.empty());
    }

    void finishPlan(long id, String summary, TaskDisposition disposition, Optional<TaskWorkResult> workResult) {
        PlanRecord plan = queue.plan(id).orElse(null);
        if (plan == null) return;
        TaskDisposition terminal = disposition == null ? TaskDisposition.FAILED : disposition;
        String goal = plan.goal();
        // Read the step results before archiving removes the jobs. QueueSave still bounds the persisted archive
        // summary at 200 characters, so a reloaded archive may be shorter than the live event.
        String full = QueueText.finishedSummary(queue, id, summary);
        List<Job> finishedJobs = queue.jobsOfPlan(id);
        List<TaskWorkResult> collected = structuredWork.remove(id);
        TaskWorkResult merged = mergeWork(collected, workResult.orElse(null));
        boolean productiveStructuredWork = true;
        if (plan.cursor() != null) {
            boolean executed = finishedJobs.stream().anyMatch(job -> job.state() == JobState.DONE);
            productiveStructuredWork = executed;
            if (terminal == TaskDisposition.SUCCESS && !executed) {
                // A structured plan whose every action was omitted (or whose branch emitted none) ends at the cursor,
                // but it verified no effect: settle the shift on that fact instead of crediting success.
                List<TaskWorkResult.Line> lines = merged == null ? List.of() : merged.lines();
                List<dev.friendai.execution.queue.CommittedEvent> events =
                        merged == null ? List.of() : merged.committedEvents();
                merged = new TaskWorkResult(
                        lines,
                        "nothing_done",
                        "the plan finished without running a productive step",
                        "try another approach",
                        events);
            }
            workResult = Optional.ofNullable(merged);
        } else if (workResult.isEmpty() && merged != null) {
            workResult = Optional.of(merged);
        }
        queue.archivePlan(id, terminal == TaskDisposition.SUCCESS && productiveStructuredWork, full);
        factories.entrySet().removeIf(entry -> queue.job(entry.getKey()).isEmpty());
        structuredFactories.remove(id);
        structuredWork.remove(id);
        blockedPlans.remove(id);
        awaitingDecision.remove(id);
        coordinator.publishPlanFinished(id, goal, terminal, full, workResult == null ? Optional.empty() : workResult);
    }

    void maybeNoticeBlocked(GuardFacts facts, long noticeInterval, boolean activeJob) {
        if (activeJob) return;
        if (blockedSince < 0) blockedSince = queue.clock();
        if (queue.clock() - blockedSince < noticeInterval) return;
        for (PlanRecord plan : queue.plans()) {
            PlanStatus status = queue.planStatus(plan.id());
            if (status == PlanStatus.NEEDS_DECISION) {
                // A step waiting on a prerequisite that failed, was cancelled or is missing says which one, once.
                Job stuck = queue.jobsOfPlan(plan.id()).stream()
                        .filter(j -> j.state() == JobState.PENDING && !QueuePolicy.dependenciesDone(queue, j))
                        .findFirst()
                        .orElse(null);
                if (stuck == null) continue;
                String reason = QueueText.truncate(
                        QueuePolicy.notReadyReason(queue, stuck, facts), QueueText.MAX_BLOCKED_REASON);
                if (!reason.equals(blockedPlans.get(plan.id()))) notifyBlocked(plan.id(), stuck.id(), reason);
                continue;
            }
            if (status != PlanStatus.ACTIVE) continue;
            Job gating = queue.jobsOfPlan(plan.id()).stream()
                    .filter(j -> j.state() == JobState.PENDING
                            && j.retryAtTick() <= queue.clock()
                            && QueuePolicy.dependenciesDone(queue, j)
                            && !QueuePolicy.held(queue, j, facts))
                    .findFirst()
                    .orElse(null);
            if (gating == null) continue;
            if (QueuePolicy.ready(queue, gating, facts)) {
                blockedPlans.remove(plan.id());
                continue;
            }
            String reason =
                    QueueText.truncate(QueuePolicy.notReadyReason(queue, gating, facts), QueueText.MAX_BLOCKED_REASON);
            if (!reason.equals(blockedPlans.get(plan.id()))) notifyBlocked(plan.id(), gating.id(), reason);
        }
    }

    static QueuedStep step(Job job) {
        return new QueuedStep(
                job.tool(),
                job.args(),
                job.priorityExplicit() ? job.priority() : null,
                job.guards(),
                job.onUnmet(),
                job.onFailure(),
                job.maxAttempts(),
                List.of(),
                job.principal(),
                job.creativeSensitive());
    }

    /** Records one step's measured result for a structured plan, keeping the bounded list until settlement. */
    private void throughputRecord(long planId, TaskWorkResult result) {
        if (result == null) return;
        structuredWork
                .computeIfAbsent(planId, ignored -> new java.util.ArrayList<>())
                .add(result);
    }

    /** Sums the verified work of a plan's steps; null when no step produced a work receipt. */
    private static TaskWorkResult mergeWork(List<TaskWorkResult> collected, TaskWorkResult direct) {
        java.util.List<TaskWorkResult> all = new java.util.ArrayList<>();
        if (collected != null) all.addAll(collected);
        if (direct != null) all.add(direct);
        if (all.isEmpty()) return null;
        java.util.Map<String, TaskWorkResult.Line> lines = new java.util.LinkedHashMap<>();
        java.util.List<dev.friendai.execution.queue.CommittedEvent> events = new java.util.ArrayList<>();
        String reason = "";
        String blocker = "";
        String next = "";
        for (TaskWorkResult result : all) {
            for (TaskWorkResult.Line line : result.lines()) {
                String key = line.itemId() + "\u0000" + line.evidence();
                TaskWorkResult.Line previous = lines.get(key);
                if (previous == null) {
                    lines.put(key, line);
                } else {
                    try {
                        lines.put(
                                key,
                                new TaskWorkResult.Line(
                                        line.itemId(),
                                        previous.requested() + line.requested(),
                                        previous.verified() + line.verified(),
                                        line.evidence()));
                    } catch (IllegalArgumentException tooLarge) {
                        // Keep the first bounded line when summing would overflow the record's valid range.
                    }
                }
            }
            for (var event : result.committedEvents()) {
                if (events.size() < TaskWorkResult.MAX_COMMITTED_EVENTS) events.add(event);
            }
            if (!result.reasonCode().isBlank()) reason = result.reasonCode();
            if (!result.blocker().isBlank()) blocker = result.blocker();
            if (!result.nextAction().isBlank()) next = result.nextAction();
        }
        List<TaskWorkResult.Line> bounded = new ArrayList<>(lines.values());
        if (bounded.size() > TaskWorkResult.MAX_LINES) {
            bounded = new ArrayList<>(bounded.subList(0, TaskWorkResult.MAX_LINES));
        }
        if (reason.isBlank()) reason = "completed";
        if (next.isBlank()) next = "continue";
        try {
            return new TaskWorkResult(bounded, reason, blocker, next, events);
        } catch (IllegalArgumentException invalid) {
            return all.getLast();
        }
    }
}
