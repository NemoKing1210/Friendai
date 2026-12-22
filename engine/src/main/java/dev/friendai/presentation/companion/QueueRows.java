package dev.friendai.presentation.companion;

import dev.friendai.execution.queue.GuardFacts;
import dev.friendai.execution.queue.HoldKey;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.JobState;
import dev.friendai.execution.queue.PlanCursor;
import dev.friendai.execution.queue.PlanInterpreter;
import dev.friendai.execution.queue.PlanStatus;
import dev.friendai.execution.queue.QueueHold;
import dev.friendai.execution.queue.QueuePolicy;
import dev.friendai.execution.queue.QueueSnapshot;
import dev.friendai.execution.queue.QueueText;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Flattens the job queue into the bounded, ordered rows the menu draws as a chain. */
public final class QueueRows {
    public static final int MAX_ROWS = 60;
    private static final int MAX_ARGS = 120;
    private static final int MAX_NOTE = 160;

    private QueueRows() {}

    /**
     * Direct jobs first, then each plan in id order; inside a group the jobs follow their queue order.
     * {@code runningDescription} replaces the note of the running job.
     */
    public static List<QueueRow> build(JobQueue queue, GuardFacts facts, String runningDescription) {
        QueueSnapshot snapshot = QueuePolicy.snapshot(queue, facts);
        Map<Long, PlanStatus> statuses = QueuePolicy.statuses(queue);
        List<Long> readyIds = snapshot.ready().stream().map(Job::id).toList();
        List<Job> jobs = new ArrayList<>(queue.jobs());
        jobs.sort(Comparator.comparingLong(Job::planId).thenComparingLong(Job::order));
        List<QueueRow> rows = new ArrayList<>();
        for (Job job : jobs) {
            if (rows.size() >= MAX_ROWS) {
                break;
            }
            String state = job.state().name().toLowerCase(java.util.Locale.ROOT);
            String note = job.result();
            QueueNote noteMessage = QueueNote.EMPTY;
            if (job.state() == JobState.PENDING) {
                boolean ready = readyIds.contains(job.id());
                state = ready ? "ready" : "blocked";
                // A job that already failed keeps that failure beside the reason it waits now: the countdown alone
                // says when the next attempt comes, never what went wrong, and it is gone once the retry is ready.
                String wait = ready ? "" : snapshot.waitingReasons().getOrDefault(job.id(), "");
                if (!ready) noteMessage = QueuePolicy.notReadyNote(queue, job, facts);
                note = append(wait, lastAttempt(job));
            } else if (job.state() == JobState.RUNNING && runningDescription != null && !runningDescription.isBlank()) {
                note = runningDescription;
            }
            if (job.state() == JobState.RUNNING) {
                // A running step the owner has paused is parked at its tick boundary, and the row says so. The hold
                // rides as a structured note, so a non-English client reads a translated frame around its detail.
                QueueHold runningHold =
                        QueuePolicy.blockingHold(queue, job, facts).orElse(null);
                if (runningHold != null) {
                    String detail = runningHold.describe(queue.clock());
                    note = append(note, detail);
                    noteMessage = QueueNote.of("friendai.queue.note.running_hold", detail, detail);
                }
            }
            String goal = job.planId() == 0
                    ? ""
                    : queue.plan(job.planId()).map(p -> p.goal()).orElse("");
            PlanStatus status = job.planId() == 0 ? null : statuses.get(job.planId());
            if (job.planId() > 0) {
                String progress = queue.plan(job.planId())
                        .filter(p -> p.cursor() != null)
                        .map(QueueText::planProgress)
                        .orElse("");
                if (!progress.isBlank()) note = note == null || note.isBlank() ? progress : note + "; " + progress;
            }
            rows.add(new QueueRow(
                    job.id(),
                    job.planId(),
                    goal,
                    status == null ? "" : status.name().toLowerCase(java.util.Locale.ROOT),
                    job.tool(),
                    QueueText.truncate(job.args().toString(), MAX_ARGS),
                    state,
                    QueueText.truncate(note, MAX_NOTE),
                    job.after(),
                    job.attempts(),
                    job.maxAttempts(),
                    job.priority(),
                    0,
                    0,
                    noteMessage));
        }
        for (var plan : queue.plans()) {
            if (rows.size() >= MAX_ROWS) break;
            // The header is the plan's own progress and must stay visible while its materialized jobs render below
            // it; hiding it once any job exists made the bar count jobs instead of the selected path.
            if (plan.cursor() == null) continue;
            PlanStatus status = statuses.get(plan.id());
            QueueHold planHold = queue.hold(HoldKey.plan(plan.id())).orElse(null);
            String note = planHold == null ? "" : planHold.describe(queue.clock());
            // A plan waiting for evidence it cannot read yet names the fact, so the owner knows why nothing moves.
            QueueNote undecidedNote = QueueNote.EMPTY;
            if (facts != null) {
                String reason = QueueText.undecided(plan.definition(), plan.cursor(), facts)
                        .orElse("");
                if (!reason.isBlank()) {
                    note = append(note, "cannot tell yet whether " + reason);
                    undecidedNote = QueueNote.of("friendai.queue.note.cannot_tell", reason, reason);
                }
            }
            String progress = QueueText.planProgress(plan);
            // Both numbers come from the interpreter's selected path, measured from the plan's own progress baseline
            // (the cursor's start tick and distance), so time- or distance-gated arms are counted the way they will
            // run. A ratio is shown only when both walks were exact: an UNKNOWN guard or a lower bound must not turn
            // into a confidently wrong fraction.
            PlanCursor live = plan.cursor();
            PlanCursor baseline = new PlanCursor(
                    List.of(new PlanCursor.Frame(List.of(), 0, "", "", false)),
                    Map.of(),
                    Map.of(),
                    live.startTick(),
                    live.startDistance(),
                    "",
                    null);
            PlanInterpreter.Remaining wholePath = PlanInterpreter.remaining(plan.definition(), baseline, facts);
            PlanInterpreter.Remaining remaining = PlanInterpreter.remaining(plan, 0, facts);
            boolean exact = wholePath.exact() && remaining.exact();
            int total = exact ? wholePath.actions() : 0;
            int done = exact ? Math.max(0, Math.min(total, total - remaining.actions())) : 0;
            QueueNote planNote = planHold == null
                    ? undecidedNote
                    : QueueNote.of(
                            "friendai.queue.note.plan_hold",
                            "plan " + planHold.describe(queue.clock()),
                            planHold.describe(queue.clock()));
            rows.add(new QueueRow(
                    0,
                    plan.id(),
                    plan.goal(),
                    status == null ? "" : status.name().toLowerCase(java.util.Locale.ROOT),
                    "Conditional plan",
                    "",
                    "active",
                    QueueText.truncate(append(progress, note), MAX_NOTE),
                    List.of(),
                    0,
                    0,
                    plan.priority(),
                    done,
                    total,
                    planNote));
        }
        return rows;
    }

    /** The stored failure of the last attempt, as one line the row can wrap; empty for a job that never ran. */
    private static String lastAttempt(Job job) {
        if (job.attempts() <= 0) return "";
        String result = oneLine(job.result());
        return result.isEmpty() ? "" : "last attempt: " + result;
    }

    private static String append(String first, String second) {
        if (first == null || first.isBlank()) return second;
        return second.isEmpty() ? first : first + "; " + second;
    }

    private static String oneLine(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").trim();
    }
}
