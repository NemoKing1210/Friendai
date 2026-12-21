package dev.friendai.execution.queue;

import dev.friendai.presentation.companion.QueueNote;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Stateless readiness and selection policy. */
public final class QueuePolicy {
    private static final Comparator<Job> SELECTION =
            Comparator.comparingInt(Job::priority).reversed().thenComparingLong(Job::order);

    private QueuePolicy() {}

    public static boolean ready(JobQueue queue, Job job, GuardFacts facts) {
        return ready(queue, job, facts, statuses(queue));
    }

    private static boolean ready(JobQueue queue, Job job, GuardFacts facts, Map<Long, PlanStatus> statuses) {
        if (job.state() != JobState.PENDING) return false;
        if (job.planId() != 0 && statuses.get(job.planId()) == PlanStatus.NEEDS_DECISION) return false;
        if (held(queue, job, facts)) return false;
        if (job.retryAtTick() > queue.clock()) return false;
        if (!dependenciesDone(queue, job)) return false;
        long startTick = progressStartTick(queue, job), startDistance = progressStartDistance(queue, job);
        for (Guard guard : job.guards()) if (!guard.holds(facts, startTick, startDistance)) return false;
        return true;
    }

    /**
     * The simulation tick one job's progress is measured from: a structured plan starts at its saved cursor, a flat
     * plan at its own jobs' baseline, and a stand-alone job at the tick it was queued. Negative means not known, so a
     * record written before the queue kept this baseline waits instead of measuring from the world's age.
     */
    public static long progressStartTick(JobQueue queue, Job job) {
        PlanRecord plan = job.planId() == 0 ? null : queue.plan(job.planId()).orElse(null);
        if (plan == null) return job.planId() == 0 ? job.queuedTick() : -1;
        return plan.cursor() != null ? plan.cursor().startTick() : job.queuedTick();
    }

    /** The odometer reading one job's travel is measured from; negative when the queue never stored one. */
    public static long progressStartDistance(JobQueue queue, Job job) {
        PlanRecord plan = job.planId() == 0 ? null : queue.plan(job.planId()).orElse(null);
        if (plan == null) return job.planId() == 0 ? job.queuedDistance() : -1;
        return plan.cursor() != null ? plan.cursor().startDistance() : job.queuedDistance();
    }

    /**
     * The local hold that currently stops this job: its plan's hold first, then its own. A pause always stops it; a
     * deferral stops it until its wake tick and condition pass. Readiness, guard skipping and an already-running
     * action share this one disposition, so none of them acts while the owner has the work held.
     */
    public static Optional<QueueHold> blockingHold(JobQueue queue, Job job, GuardFacts facts) {
        long startTick = progressStartTick(queue, job), startDistance = progressStartDistance(queue, job);
        if (job.planId() != 0) {
            QueueHold planHold = queue.hold(HoldKey.plan(job.planId())).orElse(null);
            if (planHold != null && !planHold.satisfied(queue.clock(), facts, startTick, startDistance)) {
                return Optional.of(planHold);
            }
        }
        QueueHold jobHold = queue.hold(HoldKey.job(job.id())).orElse(null);
        if (jobHold != null && !jobHold.satisfied(queue.clock(), facts, startTick, startDistance)) {
            return Optional.of(jobHold);
        }
        return Optional.empty();
    }

    /** Whether a plan's own hold currently stops it, for work that has no materialized job yet. */
    public static boolean planHeld(JobQueue queue, long planId, GuardFacts facts) {
        QueueHold hold = queue.hold(HoldKey.plan(planId)).orElse(null);
        PlanRecord plan = queue.plan(planId).orElse(null);
        long startTick =
                plan == null ? -1 : plan.cursor() != null ? plan.cursor().startTick() : plan.addedTick();
        long startDistance =
                plan == null || plan.cursor() == null ? -1 : plan.cursor().startDistance();
        return hold != null && !hold.satisfied(queue.clock(), facts, startTick, startDistance);
    }

    public static boolean held(JobQueue queue, Job job, GuardFacts facts) {
        return blockingHold(queue, job, facts).isPresent();
    }

    /**
     * Whether a `SKIP` job's guard is confirmed unmet, so the step may be dropped. Missing evidence is not an answer:
     * an unknown guard leaves the step in place for the next pass.
     */
    public static boolean guardConfirmedUnmet(JobQueue queue, Job job, GuardFacts facts) {
        long startTick = progressStartTick(queue, job), startDistance = progressStartDistance(queue, job);
        for (Guard guard : job.guards()) {
            if (guard.evaluate(facts, startTick, startDistance) == Guard.Truth.FALSE) return true;
        }
        return false;
    }

    public static boolean dependenciesDone(JobQueue queue, Job job) {
        for (long dependency : job.after()) {
            Job other = queue.job(dependency).orElse(null);
            if (other == null) return false;
            // A skipped step has been decided, so its ordering no longer blocks; an effect it was meant to produce is
            // re-verified by the dependent's own guard. A failed or cancelled step still blocks.
            if (other.state() != JobState.DONE && other.state() != JobState.SKIPPED) return false;
        }
        return true;
    }

    public static Optional<Job> next(JobQueue queue, GuardFacts facts) {
        // The queue's own clock, and each job's plan deadline when it has one: the production selection path uses
        // this overload, so urgency is real rather than a constant.
        return next(
                queue,
                facts,
                job -> queue.plan(job.planId()).map(PlanRecord::deadlineTick).orElse(0L),
                queue.clock());
    }

    /**
     * The same selection with each pending job's goal deadline, so a due goal can break a tie inside one static
     * priority. Urgency never outranks an explicit higher priority, never changes readiness (a held, stopped or blocked
     * job is not offered), and never interrupts the running job: only the choice among ready jobs changes.
     *
     * @param deadlineOf the goal deadline for a job in ticks, or 0 when it has none
     */
    public static Optional<Job> next(
            JobQueue queue, GuardFacts facts, java.util.function.ToLongFunction<Job> deadlineOf, long now) {
        Map<Long, PlanStatus> statuses = statuses(queue);
        Job best = null;
        long bestUrgency = Long.MAX_VALUE;
        for (Job job : queue.jobs()) {
            if (!ready(queue, job, facts, statuses)) continue;
            if (best == null) {
                best = job;
                bestUrgency = urgencyOf(deadlineOf, job, now);
                continue;
            }
            // Static priority is strict: an explicit higher priority is never displaced by urgency.
            if (job.priority() != best.priority()) {
                if (job.priority() > best.priority()) {
                    best = job;
                    bestUrgency = urgencyOf(deadlineOf, job, now);
                }
                continue;
            }
            long urgency = urgencyOf(deadlineOf, job, now);
            // Within one priority, a more urgent deadline wins; equal urgency keeps the older queue order.
            if (urgency < bestUrgency || (urgency == bestUrgency && job.order() < best.order())) {
                best = job;
                bestUrgency = urgency;
            }
        }
        return Optional.ofNullable(best);
    }

    private static long urgencyOf(java.util.function.ToLongFunction<Job> deadlineOf, Job job, long now) {
        long deadline = deadlineOf == null ? 0L : deadlineOf.applyAsLong(job);
        return UrgencyPolicy.rank(new UrgencyPolicy.Facts(deadline, job.queuedTick(), -1L, true), false, now);
    }

    public static PlanStatus planStatus(JobQueue queue, long id) {
        List<Job> jobs = queue.jobsOfPlan(id);
        if (jobs.isEmpty())
            return queue.plan(id)
                    .filter(p -> p.definition() != null && p.cursor() != null)
                    .map(p -> p.cursor().stack().isEmpty() ? PlanStatus.FAILED : PlanStatus.ACTIVE)
                    .orElse(PlanStatus.FAILED);
        return status(queue, jobs);
    }

    /** The status of every plan, computed in one pass over the jobs. */
    public static Map<Long, PlanStatus> statuses(JobQueue queue) {
        Map<Long, List<Job>> byPlan = new HashMap<>();
        for (Job job : queue.jobs())
            if (job.planId() != 0)
                byPlan.computeIfAbsent(job.planId(), id -> new ArrayList<>()).add(job);
        Map<Long, PlanStatus> result = new HashMap<>();
        byPlan.forEach((id, jobs) -> result.put(id, status(queue, jobs)));
        for (PlanRecord plan : queue.plans())
            if (!result.containsKey(plan.id())) {
                result.put(
                        plan.id(),
                        plan.definition() != null
                                        && plan.cursor() != null
                                        && !plan.cursor().stack().isEmpty()
                                ? PlanStatus.ACTIVE
                                : PlanStatus.FAILED);
            }
        return result;
    }

    private static PlanStatus status(JobQueue queue, List<Job> jobs) {
        if (jobs.isEmpty()) return PlanStatus.FAILED;
        boolean allTerminal = true;
        for (Job job : jobs) {
            if (job.state() == JobState.FAILED && job.onFailure() == FailurePolicy.ASK)
                return PlanStatus.NEEDS_DECISION;
            if (Job.needsDecision(job)) return PlanStatus.NEEDS_DECISION;
            if (!JobQueue.terminal(job)) allTerminal = false;
        }
        if (allTerminal) {
            return jobs.stream().anyMatch(j -> j.state() == JobState.FAILED || j.state() == JobState.CANCELLED)
                    ? PlanStatus.FAILED
                    : PlanStatus.DONE;
        }
        // A pending job behind a failed, skipped or cancelled step can never run unless somebody repairs the plan.
        for (Job job : jobs) {
            if (job.state() != JobState.PENDING) continue;
            for (long dependency : job.after()) {
                Job other = queue.job(dependency).orElse(null);
                // A skipped step is a decision, not a missing one; only a failure, a cancellation or a lost row
                // leaves the dependent unable to say why it waits.
                if (other == null
                        || (JobQueue.terminal(other)
                                && other.state() != JobState.DONE
                                && other.state() != JobState.SKIPPED)) return PlanStatus.NEEDS_DECISION;
            }
        }
        return PlanStatus.ACTIVE;
    }

    /** The English sentence the model and log read; the structured form is {@link #notReadyNote}. */
    public static String notReadyReason(JobQueue queue, Job job, GuardFacts facts) {
        return notReadyNote(queue, job, facts).text();
    }

    /**
     * Why a job waits now, as a translatable note: the frame (a plan needs a decision, a dependency failed, a retry is
     * counting down, a guard is unmet) is a key the client renders in the player's language, and a guard's or hold's own
     * detail rides as a plain argument. The English text is the exact sentence the queue text has always shown.
     */
    public static QueueNote notReadyNote(JobQueue queue, Job job, GuardFacts facts) {
        // A prerequisite that failed, was cancelled or is missing is the concrete blocker, so it is named before the
        // plan's own "waiting for your decision", which would hide it.
        QueueNote dependency = dependencyNote(queue, job);
        if (dependency != null) return dependency;
        if (job.planId() != 0 && planStatus(queue, job.planId()) == PlanStatus.NEEDS_DECISION)
            return QueueNote.of("friendai.queue.note.needs_decision", "plan waits for your decision");
        QueueHold planHold = job.planId() == 0
                ? null
                : queue.hold(HoldKey.plan(job.planId())).orElse(null);
        long startTick = progressStartTick(queue, job), startDistance = progressStartDistance(queue, job);
        // The hold is judged against the same progress frame as the guards, so a pause and its condition agree.
        if (planHold != null && !planHold.satisfied(queue.clock(), facts, startTick, startDistance))
            return QueueNote.of(
                    "friendai.queue.note.plan_hold",
                    "plan " + planHold.describe(queue.clock()),
                    planHold.describe(queue.clock()));
        QueueHold jobHold = queue.hold(HoldKey.job(job.id())).orElse(null);
        if (jobHold != null && !jobHold.satisfied(queue.clock(), facts, startTick, startDistance))
            return QueueNote.of(
                    "friendai.queue.note.job_hold", jobHold.describe(queue.clock()), jobHold.describe(queue.clock()));
        if (job.retryAtTick() > queue.clock()) {
            long remaining = job.retryAtTick() - queue.clock();
            return QueueNote.of(
                    "friendai.queue.note.retry_in", "retries in " + remaining + " ticks", Long.toString(remaining));
        }
        return job.guards().stream()
                .filter(g -> g.evaluate(facts, startTick, startDistance) != Guard.Truth.TRUE)
                .findFirst()
                .map(g -> g.evaluate(facts, startTick, startDistance) == Guard.Truth.UNKNOWN
                        ? QueueNote.of(
                                "friendai.queue.note.cannot_tell",
                                "cannot tell yet whether " + g.describe(),
                                g.describe())
                        : QueueNote.of("friendai.queue.note.waits_for", "waits for " + g.describe(), g.describe()))
                .orElseGet(() -> QueueNote.of("friendai.queue.note.pending", "pending"));
    }

    /** The dependency note that stops this job, or null when every one of them has been decided in its favour. */
    private static QueueNote dependencyNote(JobQueue queue, Job job) {
        for (long id : job.after()) {
            Job other = queue.job(id).orElse(null);
            if (other == null) {
                return QueueNote.of(
                        "friendai.queue.note.depends_missing",
                        "depends on #" + id + ", which is missing",
                        Long.toString(id));
            }
            if (other.state() != JobState.DONE && other.state() != JobState.SKIPPED) {
                return QueueNote.of(
                        "friendai.queue.note.depends",
                        "depends on #" + id + ", which " + stateWord(other),
                        Long.toString(id),
                        stateWord(other));
            }
        }
        return null;
    }

    /** The dependency that stops this job, or null when every one of them has been decided in its favour. */
    private static String dependencyReason(JobQueue queue, Job job) {
        for (long id : job.after()) {
            Job other = queue.job(id).orElse(null);
            if (other == null) return "depends on #" + id + ", which is missing";
            if (other.state() != JobState.DONE && other.state() != JobState.SKIPPED)
                return "depends on #" + id + ", which " + stateWord(other);
        }
        return null;
    }

    private static String stateWord(Job job) {
        return switch (job.state()) {
            case FAILED -> "failed";
            case CANCELLED -> "was cancelled";
            case SKIPPED -> "was skipped";
            default -> job.state().name().toLowerCase();
        };
    }

    public static String summaryReason(JobQueue q, Job j, GuardFacts f) {
        return notReadyReason(q, j, f).replace("waits for ", "needs ");
    }

    public static QueueSnapshot snapshot(JobQueue queue, GuardFacts facts) {
        Map<Long, PlanStatus> statuses = statuses(queue);
        List<Job> running = new ArrayList<>(), ready = new ArrayList<>(), waiting = new ArrayList<>();
        for (Job job : queue.jobs()) {
            if (job.state() == JobState.RUNNING) running.add(job);
            else if (job.state() == JobState.PENDING) (ready(queue, job, facts, statuses) ? ready : waiting).add(job);
        }
        ready.sort(SELECTION);
        LinkedHashMap<Long, String> reasons = new LinkedHashMap<>();
        for (Job job : waiting) reasons.put(job.id(), notReadyReason(queue, job, facts));
        return new QueueSnapshot(running, ready, waiting, reasons, queue.archives());
    }
}
