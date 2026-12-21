package dev.friendai.server.execution.persistence;

import dev.friendai.FriendaiMod;
import dev.friendai.agent.autonomy.FreeTimeService;
import dev.friendai.agent.coordination.TeamAssignment;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.JobState;
import dev.friendai.execution.queue.PlanRecord;
import dev.friendai.execution.queue.QueueSave;
import dev.friendai.features.acquisition.minecraft.task.SearchResourceTask;
import dev.friendai.features.knowledge.search.SearchLedger;
import dev.friendai.server.configuration.ServerSettings;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.task.Task;
import dev.friendai.task.TaskState;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** Owns bounded execution capture and the complete restore decision before tasks can run. */
public final class TaskPersistenceCoordinator {
    private final Supplier<ServerSettings> settings;
    private final TaskRestoreRegistry registry;
    private final Consumer<CompanionEntity> attachOwnerEvents;
    private final Consumer<UUID> invalidateTradingAuthority;
    private final Function<UUID, SearchLedger> searchLedger;
    private final FreeTimeService freeTime;

    public TaskPersistenceCoordinator(
            Supplier<ServerSettings> settings,
            TaskRestoreRegistry registry,
            Consumer<CompanionEntity> attachOwnerEvents,
            Consumer<UUID> invalidateTradingAuthority,
            Function<UUID, SearchLedger> searchLedger,
            FreeTimeService freeTime) {
        this.settings = settings;
        this.registry = registry;
        this.attachOwnerEvents = attachOwnerEvents;
        this.invalidateTradingAuthority = invalidateTradingAuthority;
        this.searchLedger = searchLedger;
        this.freeTime = freeTime;
    }

    public Optional<SavedExecution> capture(ExecutionCoordinator runner) {
        JobQueue queue = runner.queue();
        Optional<TaskState> activeTask = runner.persistenceTaskState();
        boolean manualPause = runner.manualPause();
        boolean stoppedByOrder = runner.stoppedByOrder();
        // The owner's pause and stop are state of their own: a held companion with no work still has to come back held.
        if (!manualPause
                && !stoppedByOrder
                && queue.jobCount() == 0
                && queue.planCount() == 0
                && queue.archives().isEmpty()
                && activeTask.isEmpty()) return Optional.empty();
        // Only progress whose job is still queued is worth saving; a job that settled takes its checkpoint with it.
        runner.retryCheckpoints().retainOnly(queue.jobs().stream().map(Job::id).toList());
        // Every activation a save must carry, one per RUNNING job: the active one, each parked one and each restored
        // one still waiting. A checkpoint is a position in a budget, so the remaining active time and the timeout it
        // was measured against travel with it; that is what lets a reload bring two held jobs back separately.
        java.util.List<SavedExecution.Activation> activations = new java.util.ArrayList<>();
        for (ExecutionCoordinator.PersistedActivation activation : runner.persistenceActivations()) {
            activations.add(new SavedExecution.Activation(
                    activation.jobId(),
                    activation.state(),
                    boundedElapsed(activation.elapsedTicks()),
                    activation.timeoutSec()));
        }
        long activeJob = runner.persistenceActiveJobId();
        if (activeJob == 0 && activations.isEmpty()) {
            activeTask.ifPresent(state -> activations.add(new SavedExecution.Activation(
                    0,
                    state,
                    boundedElapsed(runner.persistenceActiveElapsedTicks()),
                    runner.persistenceActiveTimeoutSec())));
        }
        java.util.List<Long> activeJobs = new java.util.ArrayList<>();
        for (SavedExecution.Activation activation : activations) {
            if (activation.jobId() > 0 && !activeJobs.contains(activation.jobId())) activeJobs.add(activation.jobId());
        }
        // A RUNNING job whose activation has no readable checkpoint is not listed by an activation, but it is still
        // active work: without its id here, settleUnclaimedRunningRows would requeue it and replay a furnace load or an
        // expedition effect. The active and frozen ids are always carried, whatever the activations say.
        if (activeJob > 0 && !activeJobs.contains(activeJob)) activeJobs.add(activeJob);
        for (Long frozen : runner.persistenceFrozenJobIds()) {
            if (frozen > 0 && !activeJobs.contains(frozen)) activeJobs.add(frozen);
        }
        return Optional.of(new SavedExecution(
                SavedExecution.CURRENT_VERSION,
                new QueueSave.Decoded(queue, activeJobs),
                activations,
                manualPause,
                stoppedByOrder,
                runner.retryCheckpoints().snapshot()));
    }

    public String encode(SavedExecution saved) {
        return SavedExecutionCodec.encode(saved);
    }

    /**
     * The elapsed count a save may carry, clamped to the format's bound. A timed task can never exceed it (the
     * configured timeout is capped far below), so only an open-ended task's diagnostic counter is affected; failing
     * the save over it would lose the whole body's queue because a farm ran overnight.
     */
    static int boundedElapsed(int elapsedTicks) {
        if (elapsedTicks <= 0) return 0;
        return Math.min(elapsedTicks, SavedExecution.MAX_ACTIVE_ELAPSED_TICKS);
    }

    public Optional<SavedExecution> decode(String encoded) {
        return SavedExecutionCodec.decode(encoded, settings.get().queueLimits());
    }

    public List<String> split(String encoded) {
        return SavedExecutionCodec.split(encoded);
    }

    public Optional<String> join(List<String> parts) {
        return SavedExecutionCodec.join(parts);
    }

    public RestoreReport restore(CompanionEntity companion, SavedExecution saved) {
        UUID owner = companion.ownerUuid();
        if (owner == null) return new RestoreReport(List.of(), List.of("execution has no owner"));

        // The task listener must exist before restore notices are placed on the runner.
        attachOwnerEvents.accept(companion);
        invalidateTradingAuthority.accept(owner);
        // Restored work must not run before its owner logs in; free time may resume it under its own policy.
        if (companion.owner().isEmpty()) companion.executionCoordinator().suspend();
        // The owner's pause outlives the restart: the companion comes back held until they release it.
        if (saved.manualPause() && !companion.executionCoordinator().manualPause()) {
            companion.executionCoordinator().setManualPause(true);
        }
        // The owner's stop outlives it too: an unfinished goal must not start asking for work again on its own.
        if (saved.stoppedByOrder()) companion.executionCoordinator().markStoppedByOrder();

        JobQueue queue = saved.queue().queue();
        List<String> restored = new ArrayList<>();
        List<String> rejected = new ArrayList<>();
        Set<Long> rejectedPlans = new HashSet<>();
        boolean creativeRejected = false;

        for (PlanRecord plan : List.copyOf(queue.plans())) {
            if (registry.requiresFreshAuthority(plan)) {
                rejectedPlans.add(plan.id());
                rejected.add("plan #" + plan.id() + ": trading authority expired");
            } else if (!registry.hasPlanTools(plan)) {
                rejectedPlans.add(plan.id());
                rejected.add("plan #" + plan.id() + ": required task is unavailable");
            }
        }
        for (Job job : List.copyOf(queue.jobs())) {
            if (job.planId() > 0 && rejectedPlans.contains(job.planId())) continue;
            if (registry.requiresFreshAuthority(job)) {
                if (job.planId() > 0) rejectedPlans.add(job.planId());
                else {
                    queue.cancel(job.id(), "trading authority expired after restart");
                    rejected.add("job #" + job.id() + ": trading authority expired");
                }
                continue;
            }
            if (!registry.hasTaskTool(job.tool())) {
                queue.markMissingTool(job.id());
                rejected.add("job #" + job.id() + ": task is unavailable");
                continue;
            }
            if (!registry.authorized(job, owner)) {
                if (job.planId() > 0) rejectedPlans.add(job.planId());
                else {
                    queue.cancel(job.id(), "saved actor no longer has access");
                    rejected.add("job #" + job.id() + ": actor no longer has access");
                }
                continue;
            }
            if (companion.creativeMode()
                    && job.creativeSensitive()
                    && job.state() != JobState.DONE
                    && job.state() != JobState.CANCELLED
                    && job.state() != JobState.SKIPPED) {
                if (job.planId() > 0) rejectedPlans.add(job.planId());
                else {
                    queue.cancel(job.id(), "creative task cancelled after reload");
                    rejected.add("job #" + job.id() + ": creative action requires a new request");
                }
                creativeRejected = true;
            }
        }
        for (long planId : rejectedPlans) {
            queue.cancelPlan(planId);
            queue.archivePlan(planId, false, "saved work requires a new request");
            rejected.add("plan #" + planId + ": saved work requires a new request");
        }

        Map<Long, dev.friendai.task.plan.StepFactory> factories = registry.stepFactories(queue);
        Map<Long, Map<String, dev.friendai.task.plan.PlanStepFactory>> planFactories = registry.planFactories(queue);
        // A reserved tree is the one job whose saved position is not read back from a checkpoint: its own arguments
        // name the exact footprint, so the world decides whether the work is repeated, reclaimed or parked instead.
        // A settled reservation whose own work was measured is never repeated — repeating it would harvest twice.
        for (Job job : List.copyOf(queue.jobs())) {
            if (TeamAssignment.targetOf(job) == null) continue;
            TeamAssignment.Reconcile decision =
                    TeamAssignment.reconcile(job, target -> standingReservedLogs(companion, target), targetSize(job));
            if (decision == TeamAssignment.Reconcile.PARK) {
                if (!JobQueue.terminal(job)) {
                    queue.markNeedsDecision(
                            job.id(),
                            Job.TEAM_STOPPED.equals(job.result()) ? Job.TEAM_STOPPED : Job.UNREADABLE_PROGRESS_RESULT);
                }
                rejected.add("job #" + job.id() + ": reserved target needs a decision");
            } else if (decision == TeamAssignment.Reconcile.RECLAIM && job.state() != JobState.DONE) {
                // The reservation named a tree that is no longer there: the token is released and nothing is cut in
                // its place, because a reserved job may never turn into an unconstrained tree search.
                queue.skip(job.id(), Job.SKIP_CONDITION);
                rejected.add("job #" + job.id() + ": reserved target is already gone");
            }
        }
        long activeJobId = saved.queue().activeJobId();
        Task activeTask = null;
        TaskState checkpoint = saved.firstCheckpoint();
        Job activeJob = activeJobId == 0 ? null : queue.job(activeJobId).orElse(null);
        // An acquisition now saves its own boundary. A save written before that kept its child's checkpoint, which is
        // one step's progress and not the whole order; restoring it would report that step as a finished acquisition,
        // so the parent is rebuilt from the live bag instead.
        if (activeJob != null
                && registry.isAcquisition(activeJob)
                && checkpoint != null
                && !registry.savesOwnBoundary(checkpoint.type())) {
            checkpoint = null;
        }
        String activeOutcome = null;
        boolean unreadableProgress = false;
        if (activeJobId > 0 && activeJob != null && activeJob.state() == JobState.RUNNING) {
            // A resource search is recoverable: its ledger session keeps the spent budget, and its checkpoint names
            // the exact trip. Marking the live sessions as reload-interrupted lets either path resume them.
            if (registry.recoverableSearch(activeJob)) searchLedger.apply(owner).interruptActive();
            if (registry.interruptedSearch(activeJob, checkpoint)) {
                searchLedger.apply(owner).interruptActive();
                if (activeJob.planId() > 0) {
                    queue.cancelPlan(activeJob.planId());
                    queue.archivePlan(activeJob.planId(), false, "resource search interrupted by restart");
                } else queue.cancel(activeJob.id(), "resource search interrupted by restart");
                rejected.add("job #" + activeJob.id() + ": resource search interrupted by restart");
            } else if (checkpoint != null) {
                boolean searchCheckpoint = checkpoint.type().equals(SearchResourceTask.TYPE);
                activeTask = registry.restore(checkpoint, companion).orElse(null);
                if (activeTask == null) {
                    // The save recorded progress that no longer decodes. Repeating the request could apply its
                    // committed effects twice, so only a search may fall back to its arguments.
                    unreadableProgress = !registry.recoverableSearch(activeJob);
                    rejected.add("active task: checkpoint could not be restored");
                } else if (searchCheckpoint) activeOutcome = "resource search resumed after restart";
                else if (registry.savesOwnBoundary(checkpoint.type())) {
                    activeOutcome = "acquisition replanned after restart";
                }
            }
            if (activeTask == null
                    && queue.job(activeJobId)
                            .filter(job -> job.state() == JobState.RUNNING)
                            .isPresent()) {
                if (unreadableProgress || registry.commitsWorldEffects(activeJob.tool())) {
                    queue.markNeedsDecision(activeJobId, Job.UNREADABLE_PROGRESS_RESULT);
                    rejected.add("job #" + activeJobId + ": saved progress could not be read, needs a decision");
                } else {
                    var factory = factories.get(activeJobId);
                    if (factory != null) {
                        try {
                            activeTask = factory.create(
                                    companion.executionCoordinator().activeTaskContext());
                            if (registry.recoverableSearch(activeJob))
                                activeOutcome = "resource search retried after restart";
                        } catch (RuntimeException invalidTask) {
                            queue.cancel(activeJobId, "saved task could not be reconstructed");
                            rejected.add("job #" + activeJobId + ": saved task could not be reconstructed");
                        }
                    }
                }
            }
        } else if (activeJobId == 0 && checkpoint != null) {
            activeTask = registry.restore(checkpoint, companion).orElse(null);
            if (activeTask != null) restored.add("active task " + checkpoint.type());
            else rejected.add("active task: task type is unavailable");
        }

        if (activeJobId > 0 && activeTask != null) {
            restored.add("job #" + activeJobId + (activeOutcome == null ? "" : ": " + activeOutcome));
        }
        for (Job job : queue.jobs()) {
            if (job.state() == JobState.PENDING && factories.containsKey(job.id())) restored.add("job #" + job.id());
        }
        for (PlanRecord plan : queue.plans()) {
            if (planFactories.containsKey(plan.id())) restored.add("plan #" + plan.id());
        }

        companion
                .executionCoordinator()
                .installRestoredState(
                        new QueueSave.Decoded(queue, activeTask == null ? 0 : activeJobId),
                        factories,
                        planFactories,
                        activeTask,
                        saved.retryProgress(),
                        // A rebuilt acquisition or a search that retries has started over, so its budget does too;
                        // a task restored from its own checkpoint keeps the active time and timeout it already had.
                        activeTask == null ? 0 : saved.activeElapsedTicks(),
                        activeTask == null ? 0 : saved.activeTimeoutSec());
        // The activations a save carried beside the one above: each owns its own RUNNING job and comes back as its
        // own parked task, so two jobs that were both held before the reload each keep their checkpoint and budget.
        java.util.List<ExecutionCoordinator.RestoredActivation> extra = new java.util.ArrayList<>();
        for (SavedExecution.Activation activation : saved.activations()) {
            if (activation.jobId() <= 0 || activation.jobId() == restoreJobId(activeJobId, activeTask)) continue;
            Job job = queue.job(activation.jobId()).orElse(null);
            if (job == null || job.state() != JobState.RUNNING) continue;
            if (activation.state().type().equals(SearchResourceTask.TYPE)) {
                // A resource search keeps its own recovery path for the active job; an extra saved search is restored
                // the same way here and its ledger marked interrupted once, so its session budget survives the reload
                // instead of the job being requeued and restarted from a fresh session.
                Task restoredSearch =
                        registry.restore(activation.state(), companion).orElse(null);
                if (restoredSearch == null) {
                    rejected.add("job #" + activation.jobId() + ": saved progress could not be read, needs a decision");
                    queue.markNeedsDecision(activation.jobId(), Job.UNREADABLE_PROGRESS_RESULT);
                    continue;
                }
                searchLedger.apply(owner).interruptActive();
                restored.add("job #" + activation.jobId() + ": resource search resumed after restart");
                extra.add(new ExecutionCoordinator.RestoredActivation(
                        restoredSearch, activation.jobId(), activation.elapsedTicks(), activation.timeoutSec()));
                continue;
            }
            Task task = registry.restore(activation.state(), companion).orElse(null);
            if (task == null) {
                rejected.add("job #" + activation.jobId() + ": saved progress could not be read, needs a decision");
                queue.markNeedsDecision(activation.jobId(), Job.UNREADABLE_PROGRESS_RESULT);
                continue;
            }
            restored.add("job #" + activation.jobId() + ": resumed after restart");
            extra.add(new ExecutionCoordinator.RestoredActivation(
                    task, activation.jobId(), activation.elapsedTicks(), activation.timeoutSec()));
        }
        if (!extra.isEmpty()) {
            companion.executionCoordinator().installAdditionalActivations(extra, factories);
        }
        // Every saved activation is in place now: a RUNNING row still without one is a job whose checkpoint the save
        // did not carry, and it is re-queued instead of staying active forever.
        companion.executionCoordinator().settleUnclaimedRunningRows();
        reconcileFreeTimePlan(companion);
        if (creativeRejected)
            companion
                    .executionCoordinator()
                    .notice("Saved creative tasks were cancelled after reload; submit them again.");
        for (String notice : companion.executionCoordinator().queue().holdNotices()) {
            companion.executionCoordinator().notice(notice);
            rejected.add(notice);
        }
        for (Job job : companion.executionCoordinator().queue().jobs()) {
            if (Job.needsDecision(job)) {
                companion
                        .executionCoordinator()
                        .notice(
                                Job.MISSING_TOOL_RESULT.equals(job.result())
                                        ? "Saved queue job #" + job.id() + " needs repair: tool " + job.tool()
                                                + " is unavailable"
                                        : "Saved queue job #" + job.id()
                                                + " could not be resumed: the progress it recorded"
                                                + " is unreadable, so check what it already did before asking again.");
            }
        }
        for (String message : rejected) FriendaiMod.LOGGER.info("Execution restore: {}", message);
        return new RestoreReport(restored, rejected);
    }

    /** The job the activation installed by {@code installRestoredState} belongs to; zero when it has none. */
    private static long restoreJobId(long activeJobId, Task activeTask) {
        return activeTask == null ? 0 : activeJobId;
    }

    /** How many logs a reserved job named when it was queued; zero when its arguments carry no footprint. */
    private static int targetSize(Job job) {
        TeamAssignment.WorkTarget target = TeamAssignment.targetOf(job);
        return target == null ? 0 : target.footprint().size();
    }

    /**
     * The reserved cells of one target that still hold a log, read on the server thread, or null when the world
     * cannot answer: a cell in an unloaded chunk may still be standing, and a target in another dimension than the
     * body stands in was never observed here. Null parks the reservation for the owner instead of reclaiming a tree
     * nobody looked at.
     */
    private static List<TeamAssignment.Cell> standingReservedLogs(
            CompanionEntity companion, TeamAssignment.WorkTarget target) {
        if (!(companion.level() instanceof net.minecraft.server.level.ServerLevel level)) return null;
        if (!target.dimension().isBlank()
                && !level.dimension().identifier().toString().equals(target.dimension())) return null;
        List<TeamAssignment.Cell> standing = new ArrayList<>();
        for (TeamAssignment.Cell cell : target.footprint()) {
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(cell.x(), cell.y(), cell.z());
            if (!level.hasChunkAt(pos)) return null;
            if (level.getBlockState(pos).is(net.minecraft.tags.BlockTags.LOGS)) standing.add(cell);
        }
        return standing;
    }

    public RestoreReport restoreEncoded(CompanionEntity companion, List<String> parts) {
        Optional<String> encoded = join(parts);
        if (encoded.isEmpty()) {
            FriendaiMod.LOGGER.warn("Discarding malformed saved execution for {}", companion.ownerUuid());
            companion.preserveUnsupportedExecution(null);
            reconcileFreeTimePlan(companion);
            return new RestoreReport(List.of(), List.of("saved execution is malformed"));
        }
        Optional<SavedExecution> saved = decode(encoded.get());
        if (saved.isEmpty()) {
            // A well-formed document from a newer build is kept verbatim. Dropping it would let this build's own
            // autosave overwrite the newer queue and checkpoints before the player goes back to that build.
            boolean future = SavedExecutionCodec.isFuture(encoded.get());
            companion.preserveUnsupportedExecution(future ? parts : null);
            if (future) {
                FriendaiMod.LOGGER.warn(
                        "Not reading a saved execution written by a newer build for {}", companion.ownerUuid());
            } else {
                FriendaiMod.LOGGER.warn(
                        "Discarding unsupported or malformed saved execution for {}", companion.ownerUuid());
            }
            reconcileFreeTimePlan(companion);
            return new RestoreReport(
                    List.of(),
                    List.of(
                            future
                                    ? "saved execution was written by a newer build; it is kept until that build loads the world"
                                    : "saved execution format is unsupported"));
        }
        companion.preserveUnsupportedExecution(null);
        return restore(companion, saved.get());
    }

    /** Resolves persisted free-time state after a queue restore, including bodies with no saved queue. */
    public void reconcileFreeTimePlan(CompanionEntity companion) {
        UUID owner = companion.ownerUuid();
        if (owner == null || companion.level().getServer() == null) return;
        freeTime.reconcileRestoredPlan(
                owner,
                companion.companionId().orElse(null),
                id -> {
                    var queue = companion.executionCoordinator().queue();
                    var status = queue.planStatus(id);
                    return (status == dev.friendai.execution.queue.PlanStatus.ACTIVE
                                    || status == dev.friendai.execution.queue.PlanStatus.NEEDS_DECISION)
                            && queue.plan(id)
                                    .map(plan -> plan.goal()
                                            .startsWith(dev.friendai.agent.autonomy.AutonomousWork.PLAN_PREFIX))
                                    .orElse(false);
                },
                System.currentTimeMillis());
    }
}
