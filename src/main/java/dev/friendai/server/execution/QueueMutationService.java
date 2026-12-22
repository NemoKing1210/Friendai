package dev.friendai.server.execution;

import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.PlanRecord;
import dev.friendai.execution.queue.PlanStatus;
import dev.friendai.execution.queue.QueueText;
import dev.friendai.server.execution.ActiveTaskController.ActiveTask;
import dev.friendai.task.Task;
import dev.friendai.task.TaskStatus;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The runner's cancel, skip and clear operations. Every one of them runs inside the coordinator's transition, keeps
 * the single queue and the one transition order, and hands control back the way the runner does: a cleanup task if the
 * stopped work asked for one, otherwise the next job or the default activity.
 */
final class QueueMutationService {
    private final ExecutionCoordinator coordinator;

    QueueMutationService(ExecutionCoordinator coordinator) {
        this.coordinator = coordinator;
    }

    void stop(String reason) {
        coordinator.inTransition(() -> {
            ActiveTask active = coordinator.activeTask();
            if (active == null || active.defaultActivity()) {
                stopActive(reason);
                return;
            }
            // Something was running, so the owner's stop is an interrupt: count it now and its wait when idle.
            coordinator
                    .metrics()
                    .interruptIssued(coordinator.companion().level().getGameTime());
            stopActive(reason);
        });
    }

    private void stopActive(String reason) {
        coordinator.discardPendingRestored();
        if (coordinator.activeTask() != null && coordinator.activeTask().interrupt()) {
            // An interruptible task has no job yet; its cleanup must run here, or the body keeps its leftovers.
            coordinator.cancelCurrentWithCleanup(reason);
            coordinator.resumeFrozen();
            return;
        }
        ActiveTask active = coordinator.activeTask();
        if (active != null && active.jobId() > 0) {
            Task cleanup = active.task().cleanupAfterCancel(coordinator.context());
            List<Job> pending =
                    active.planId() > 0 ? uncancelledJobsOfPlan(active.planId(), Set.of(active.jobId())) : List.of();
            coordinator.cancelCurrent(reason);
            publishCancelled(pending, reason);
            if (active.planId() > 0) {
                coordinator.queueDriver().cancelPlan(active.planId());
                coordinator.queueDriver().finishPlan(active.planId(), "stopped by request", TaskDisposition.CANCELLED);
            } else {
                coordinator.queueDriver().cancelJob(active.jobId());
                coordinator.queueDriver().remove(active.jobId());
                coordinator.queueDriver().clearFactory(active.jobId());
            }
            if (cleanup != null) coordinator.begin(cleanup, "scaffold_cleanup", false, false);
            else coordinator.startNextOrDefault();
            return;
        }
        Task cleanup = active == null ? null : active.task().cleanupAfterCancel(coordinator.context());
        if (active != null) coordinator.cancelCurrent(reason);
        if (cleanup != null) coordinator.begin(cleanup, "scaffold_cleanup", false, false);
        else coordinator.startNextOrDefault();
    }

    /**
     * Cancels one build's own activation and plan, running its cleanup and leaving the rest of the queue alone. The
     * board's cancel must not clear unrelated queued work the way a whole-queue stop does; this is the narrow path.
     */
    void cancelBuild(String buildId, String reason) {
        cancelBuild(buildId, job -> false, reason);
    }

    /**
     * Cancels one build's own activation and plan and any queued build jobs the caller identifies as belonging to
     * the same site, running the active build's cleanup and leaving unrelated queued work alone.
     */
    void cancelBuild(String buildId, Predicate<Job> pendingMatch, String reason) {
        coordinator.inTransition(() -> {
            ActiveTask active = coordinator.activeTask();
            ActiveTask target = active != null && isBuild(active.task(), buildId) ? active : null;
            if (target == null) {
                for (ActiveTaskController.Parked parked : coordinator.parkedTasks()) {
                    if (isBuild(parked.task().task(), buildId)) {
                        target = parked.task();
                        break;
                    }
                }
            }
            long targetPlan = target == null ? -1 : target.planId();
            List<Job> pending = uncancelledJobs(
                            coordinator.queueDriver().queue().jobs(), activeAndFrozenIds())
                    .stream()
                    .filter(pendingMatch)
                    .filter(job -> targetPlan <= 0 || job.planId() != targetPlan)
                    .toList();
            if (!pending.isEmpty()) {
                publishCancelled(pending, reason);
                Set<Long> plans = new HashSet<>();
                for (Job job : pending) {
                    if (job.planId() > 0) {
                        plans.add(job.planId());
                    } else {
                        coordinator.queueDriver().cancelJob(job.id());
                        coordinator.queueDriver().remove(job.id());
                        coordinator.queueDriver().clearFactory(job.id());
                    }
                }
                for (long plan : plans) {
                    coordinator.queueDriver().cancelPlan(plan);
                    coordinator.queueDriver().finishPlan(plan, reason, TaskDisposition.CANCELLED);
                }
            }
            if (target == null) {
                if (!pending.isEmpty() && coordinator.activeTask() == null) coordinator.startNextOrDefault();
                return;
            }
            Task cleanup = target.task().cleanupAfterCancel(coordinator.context(target));
            long planId = target.planId();
            if (target == active) coordinator.cancelCurrent(reason);
            else {
                coordinator.stopFrozen(target.jobId(), reason);
                publishStopped(target, reason);
            }
            if (planId > 0) {
                coordinator.queueDriver().cancelPlan(planId);
                coordinator.queueDriver().finishPlan(planId, reason, TaskDisposition.CANCELLED);
            } else if (target.jobId() > 0) {
                coordinator.queueDriver().cancelJob(target.jobId());
                coordinator.queueDriver().remove(target.jobId());
                coordinator.queueDriver().clearFactory(target.jobId());
            }
            if (cleanup != null) coordinator.begin(cleanup, "scaffold_cleanup", false, false);
            else if (coordinator.activeTask() == null) coordinator.startNextOrDefault();
        });
    }

    private static boolean isBuild(Task task, String buildId) {
        return task instanceof dev.friendai.features.construction.minecraft.task.BuildTask build
                && build.buildId().equals(buildId);
    }

    void stopWithoutCleanup(String reason) {
        coordinator.inTransition(() -> stopWithoutCleanupActive(reason));
    }

    private void stopWithoutCleanupActive(String reason) {
        coordinator.discardPendingRestored();
        coordinator.releaseAnnouncement();
        List<Job> pending = uncancelledJobs(coordinator.queueDriver().queue().jobs(), activeAndFrozenIds());
        if (coordinator.activeTask() != null) coordinator.cancelCurrent(reason);
        for (dev.friendai.server.execution.ActiveTaskController.Parked parked : coordinator.parkedTasks()) {
            ActiveTask frozen = parked.task();
            coordinator.stopFrozen(frozen.jobId(), reason);
            publishStopped(frozen, reason);
        }
        publishCancelled(pending, reason);
        for (PlanRecord plan : coordinator.queueDriver().queue().plans()) {
            coordinator.queueDriver().cancelPlan(plan.id());
            coordinator.queueDriver().finishPlan(plan.id(), reason, TaskDisposition.CANCELLED);
        }
        coordinator.queueDriver().clear();
        coordinator.queueDriver().clearFactories();
        coordinator.queueDriver().clearAwaitingDecisions();
        coordinator.startDefault();
    }

    /**
     * Cancels the body's work before a dismissal, collecting and running the active task's cancel cleanup. The
     * companion is about to be discarded and cannot tick afterwards, so the cleanup must start now.
     */
    void cancelForDismissal(String reason) {
        coordinator.inTransition(() -> {
            ActiveTask active = coordinator.activeTask();
            Task cleanup = active == null ? null : active.task().cleanupAfterCancel(coordinator.context());
            if (active != null) coordinator.cancelCurrent(reason);
            for (ActiveTaskController.Parked parked : coordinator.parkedTasks()) {
                coordinator.stopFrozen(parked.task().jobId(), reason);
            }
            coordinator.queueDriver().clear();
            coordinator.queueDriver().clearFactories();
            coordinator.queueDriver().clearAwaitingDecisions();
            if (cleanup != null) {
                // The body is discarded straight after this call and can never tick the cleanup task, so the cleanup
                // runs here to its terminal state while the companion is still alive. A bounded step count keeps a
                // stubborn cleanup from holding the dismissal forever.
                cleanup.start(coordinator.context());
                for (int step = 0; step < DISMISSAL_CLEANUP_STEPS; step++) {
                    TaskStatus status;
                    try {
                        status = cleanup.tick(coordinator.context());
                    } catch (RuntimeException failure) {
                        break;
                    }
                    if (status != TaskStatus.RUNNING) break;
                }
                try {
                    cleanup.stop(coordinator.context());
                } catch (RuntimeException ignored) {
                    // Cleanup has already done what it could; never fail the dismissal over it.
                }
            }
        });
    }

    /** Bounded ticks one dismissal spends running the active task's cleanup before the body goes away. */
    private static final int DISMISSAL_CLEANUP_STEPS = 200;

    /** Cancels stale work during a capability transition without reporting task failures to the brain. */
    void cancelForCapabilityChange() {
        coordinator.inTransition(this::cancelForCapabilityChangeActive);
    }

    private void cancelForCapabilityChangeActive() {
        coordinator.releaseAnnouncement();
        coordinator.discardPendingRestored();
        ActiveTask active = coordinator.activeTask();
        Task cleanup = active == null ? null : active.task().cleanupAfterCancel(coordinator.context());
        for (dev.friendai.server.execution.ActiveTaskController.Parked parked : coordinator.parkedTasks()) {
            ActiveTask frozen = parked.task();
            cleanup =
                    coordinator.combineCleanup(cleanup, frozen.task().cleanupAfterCancel(coordinator.context(frozen)));
            coordinator.stopFrozen(frozen.jobId(), "creative authority changed");
            if (frozen.planId() == 0) coordinator.noteDirectCancelled(frozen.jobId());
        }
        if (active != null) {
            if (active.planId() == 0) coordinator.noteDirectCancelled(active.jobId());
            coordinator.activeTasks().stop(new StopRequest("creative authority changed"), coordinator.context(active));
        }
        coordinator.queueDriver().clear();
        coordinator.queueDriver().clearFactories();
        coordinator.queueDriver().clearPlanState();
        coordinator.queueDriver().clearAwaitingDecisions();
        if (cleanup != null) coordinator.begin(cleanup, "scaffold_cleanup", false, false);
        else coordinator.startDefault();
    }

    void stopAll(String reason) {
        coordinator.inTransition(() -> stopAllActive(reason));
    }

    private void stopAllActive(String reason) {
        coordinator.releaseAnnouncement();
        coordinator.discardPendingRestored();
        ActiveTask active = coordinator.activeTask();
        Task cleanup = active == null ? null : active.task().cleanupAfterCancel(coordinator.context());
        List<Job> pending = uncancelledJobs(coordinator.queueDriver().queue().jobs(), activeAndFrozenIds());
        for (dev.friendai.server.execution.ActiveTaskController.Parked parked : coordinator.parkedTasks()) {
            ActiveTask frozen = parked.task();
            cleanup =
                    coordinator.combineCleanup(cleanup, frozen.task().cleanupAfterCancel(coordinator.context(frozen)));
            coordinator.stopFrozen(frozen.jobId(), reason);
            publishStopped(frozen, reason);
        }
        if (active != null) coordinator.cancelCurrent(reason);
        publishCancelled(pending, reason);
        for (PlanRecord p : coordinator.queueDriver().queue().plans()) {
            coordinator.queueDriver().cancelPlan(p.id());
            coordinator.queueDriver().finishPlan(p.id(), "stopped by request", TaskDisposition.CANCELLED);
        }
        coordinator.queueDriver().clear();
        coordinator.queueDriver().clearFactories();
        coordinator.queueDriver().clearAwaitingDecisions();
        if (cleanup != null) coordinator.begin(cleanup, "scaffold_cleanup", false, false);
        else coordinator.startDefault();
    }

    String clearQueue(String reason) {
        return coordinator.inTransition(() -> clearQueueActive(reason));
    }

    private String clearQueueActive(String reason) {
        coordinator.releaseAnnouncement();
        coordinator.discardPendingRestored();
        ActiveTask active = coordinator.activeTask();
        int plans = coordinator.queueDriver().queue().plans().size();
        int jobs = coordinator.queueDriver().queue().jobCount();
        boolean stoppedActive = active != null && active.jobId() > 0;
        Set<Long> activeAndFrozen = activeAndFrozenIds();
        List<Job> pending = uncancelledJobs(coordinator.queueDriver().queue().jobs(), activeAndFrozen);
        Task cleanup = stoppedActive ? active.task().cleanupAfterCancel(coordinator.context()) : null;
        for (dev.friendai.server.execution.ActiveTaskController.Parked parked : coordinator.parkedTasks()) {
            ActiveTask frozen = parked.task();
            cleanup =
                    coordinator.combineCleanup(cleanup, frozen.task().cleanupAfterCancel(coordinator.context(frozen)));
            coordinator.stopFrozen(frozen.jobId(), reason);
            publishStopped(frozen, reason);
        }
        if (stoppedActive) coordinator.cancelCurrent(reason);
        publishCancelled(pending, reason);
        for (PlanRecord plan : coordinator.queueDriver().queue().plans()) {
            coordinator.queueDriver().cancelPlan(plan.id());
            coordinator.queueDriver().finishPlan(plan.id(), reason, TaskDisposition.CANCELLED);
        }
        String result;
        if (plans == 0 && jobs == 0) {
            result = stoppedActive ? "stopped the active task" : QueueText.cleared(0, 0);
        } else {
            result = QueueText.cleared(plans, jobs);
            if (stoppedActive) result += " and stopped the active task";
        }
        coordinator.queueDriver().clear();
        coordinator.queueDriver().clearFactories();
        coordinator.queueDriver().clearAwaitingDecisions();
        if (cleanup != null) coordinator.begin(cleanup, "scaffold_cleanup", false, false);
        else coordinator.startNextOrDefault();
        return result;
    }

    void cancelJob(long id, String reason) {
        coordinator.inTransition(() -> cancelJobActive(id, reason));
    }

    private void cancelJobActive(long id, String reason) {
        Job original = coordinator.queueDriver().queue().job(id).orElse(null);
        ActiveTask active = coordinator.activeTask();
        dev.friendai.server.execution.ActiveTaskController.Parked parked = coordinator.parkedTaskOf(id);
        ActiveTask frozen = parked == null ? null : parked.task();
        boolean activeMatched = active != null && active.jobId() == id;
        boolean frozenMatched = frozen != null;
        boolean wholePlan =
                original != null && original.planId() > 0 && coordinator.isStructuredPlan(original.planId());
        Set<Long> excluded = new HashSet<>();
        if (activeMatched) excluded.add(id);
        if (frozenMatched) excluded.add(id);
        List<Job> planPending = wholePlan ? uncancelledJobsOfPlan(original.planId(), excluded) : List.of();
        Task cleanup = null;
        if (activeMatched) {
            cleanup = active.task().cleanupAfterCancel(coordinator.context());
            coordinator.cancelCurrent(reason);
            coordinator.queueDriver().cancelJob(id);
            coordinator.queueDriver().clearFactory(id);
        } else {
            if (frozenMatched) {
                cleanup = frozen.task().cleanupAfterCancel(coordinator.context(frozen));
                coordinator.stopFrozen(id, reason);
                publishStopped(frozen, reason);
            } else if (original != null && !JobQueue.terminal(original) && !wholePlan) {
                coordinator.publishQueuedCancellation(original, reason);
            }
            coordinator.queueDriver().cancelJob(id);
            coordinator.queueDriver().clearFactory(id);
        }
        Job j = coordinator.queueDriver().queue().job(id).orElse(null);
        if (j != null && j.planId() == 0) coordinator.queueDriver().remove(id);
        else if (j != null && coordinator.isStructuredPlan(j.planId())) {
            publishCancelled(planPending, reason);
            coordinator.queueDriver().cancelPlan(j.planId());
            coordinator.queueDriver().finishPlan(j.planId(), "action cancelled", TaskDisposition.CANCELLED);
        } else if (j != null
                && j.planId() > 0
                && coordinator.queueDriver().queue().planStatus(j.planId()) != PlanStatus.ACTIVE)
            coordinator.queueDriver().finishPlan(j.planId(), "cancelled", TaskDisposition.CANCELLED);
        if (cleanup != null) coordinator.begin(cleanup, "scaffold_cleanup", false, false);
        else if (coordinator.activeTask() == null) coordinator.startNextOrDefault();
    }

    JobQueue.Result skipJob(long id) {
        return coordinator.inTransition(() -> skipJobActive(id));
    }

    private JobQueue.Result skipJobActive(long id) {
        JobQueue.Result result = coordinator.queueDriver().skipJob(id);
        if (!result.ok()) return result;
        coordinator.wakeQueue();
        if (coordinator.activeTask() == null) coordinator.startNextOrDefault();
        return result;
    }

    void cancelPlan(long id, String reason) {
        coordinator.inTransition(() -> cancelPlanActive(id, reason));
    }

    private void cancelPlanActive(long id, String reason) {
        ActiveTask active = coordinator.activeTask();
        Task cleanup = null;
        Set<Long> excluded = new HashSet<>();
        if (active != null && active.planId() == id) excluded.add(active.jobId());
        for (dev.friendai.server.execution.ActiveTaskController.Parked parked : coordinator.parkedTasks()) {
            if (parked.task().planId() == id) excluded.add(parked.task().jobId());
        }
        List<Job> pending = uncancelledJobsOfPlan(id, excluded);
        if (active != null && active.planId() == id) {
            cleanup = active.task().cleanupAfterCancel(coordinator.context());
            coordinator.cancelCurrent(reason);
        }
        for (dev.friendai.server.execution.ActiveTaskController.Parked parked : coordinator.parkedTasks()) {
            ActiveTask frozen = parked.task();
            if (frozen.planId() != id) continue;
            cleanup =
                    coordinator.combineCleanup(cleanup, frozen.task().cleanupAfterCancel(coordinator.context(frozen)));
            coordinator.stopFrozen(frozen.jobId(), reason);
            publishStopped(frozen, reason);
        }
        publishCancelled(pending, reason);
        coordinator.queueDriver().cancelPlan(id);
        coordinator.queueDriver().finishPlan(id, "cancelled", TaskDisposition.CANCELLED);
        if (cleanup != null) coordinator.begin(cleanup, "scaffold_cleanup", false, false);
        else if (coordinator.activeTask() == null) coordinator.startNextOrDefault();
    }

    Optional<String> stopNamed(String name, String reason) {
        ActiveTask a = coordinator.activeTask();
        if (a == null || !(a.toolName().equals(name) || a.task().matches(name))) return Optional.empty();
        String description = a.task().describe();
        stop(reason);
        return Optional.of(description);
    }

    private Set<Long> activeAndFrozenIds() {
        Set<Long> ids = new HashSet<>();
        ActiveTask active = coordinator.activeTask();
        if (active != null && active.jobId() > 0) ids.add(active.jobId());
        for (dev.friendai.server.execution.ActiveTaskController.Parked parked : coordinator.parkedTasks()) {
            if (parked.task().jobId() > 0) ids.add(parked.task().jobId());
        }
        return ids;
    }

    private List<Job> uncancelledJobs(Collection<Job> jobs, Set<Long> excluded) {
        return jobs.stream()
                .filter(job -> !JobQueue.terminal(job) && !excluded.contains(job.id()))
                .toList();
    }

    private List<Job> uncancelledJobsOfPlan(long planId, Set<Long> excluded) {
        return uncancelledJobs(coordinator.queueDriver().queue().jobsOfPlan(planId), excluded);
    }

    private void publishCancelled(List<Job> jobs, String reason) {
        for (Job job : jobs) coordinator.publishQueuedCancellation(job, reason);
    }

    private void publishStopped(ActiveTask active, String reason) {
        if (active.planId() == 0) {
            coordinator.noteDirectCancelled(active.jobId());
            coordinator.emit(sink -> sink.onCancelled(active.id(), active.execution(), active.toolName(), reason));
        } else {
            coordinator.emit(sink -> sink.onJobFinished(
                    active.jobId(),
                    active.planId(),
                    active.toolName(),
                    TaskDisposition.CANCELLED,
                    reason,
                    active.execution()));
        }
    }
}
