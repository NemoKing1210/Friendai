package dev.friendai.agent.recover;

import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalBoard;
import dev.friendai.agent.verify.LoopMetrics;
import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.queue.GuardFacts;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Builds the extra text of a task or plan event ({@code facts:}, {@code unmet:}, {@code diagnosis:} and the
 * replan-budget notice) and keeps the owner's goal board in step: lessons from failures and the replan count. A
 * remedy the goal already tried is dropped and counted in the owner's {@link LoopMetrics}.
 */
public final class FailureHandler {
    static final String TRIED = "tried: ";
    public static final String BUDGET_SPENT =
            "no further retries: tell the player what is blocking you and ask for help";

    private final RecoveryAdvisor advisor;
    private final LoopMetrics metrics;
    private final RepeatedBlockerDetector detector = new RepeatedBlockerDetector();
    private final Consumer<RepeatedBlockerDetector.Incident> incidentSink;
    /** What each goal actually tried; advice never counts until a matching failure follows it. */
    private final TriedRemedies tried = new TriedRemedies();
    /** The advice the last failure of each goal produced, waiting to be correlated with its real outcome. */
    private final java.util.Map<Long, Advice> pendingAdvice = new java.util.HashMap<>();

    /** Remedies offered for one failure, and the situation they were offered in. */
    private record Advice(List<String> remedies, String context) {}

    public FailureHandler(RecoveryAdvisor advisor, LoopMetrics metrics) {
        this(advisor, metrics, incident -> {});
    }

    public FailureHandler(
            RecoveryAdvisor advisor, LoopMetrics metrics, Consumer<RepeatedBlockerDetector.Incident> incidentSink) {
        this.advisor = advisor;
        this.metrics = metrics;
        this.incidentSink = incidentSink == null ? incident -> {} : incidentSink;
    }

    /**
     * A task or plan failed.
     *
     * @param planId the queue plan that failed, or zero for a direct task
     * @param factsLine the {@code facts:} text from the outcome checker, possibly empty
     * @return text to append to the event line, possibly empty
     */
    public String onFailure(GoalBoard board, long planId, String tool, String failureText, String factsLine) {
        return onFailure(board, planId, null, tool, failureText, factsLine);
    }

    /**
     * As above, attributed to the companion that owns the failing plan. Its plan id is counted in its own queue, so
     * only the goal linked to that plan with the same owner may take the replan, lesson or blocker.
     */
    public String onFailure(
            GoalBoard board,
            long planId,
            dev.friendai.foundation.companion.CompanionId planOwner,
            String tool,
            String failureText,
            String factsLine) {
        if (isCancellation(failureText)) {
            // The player or the brain ended the work on purpose; that is no reason to diagnose, learn or replan.
            return factsLine;
        }
        Optional<Goal> goal = board.goalOfPlan(planId, planOwner);
        long goalId = goal.map(Goal::id).orElse(0L);
        String context = contextOf(tool, failureText);
        // The budget decides before anything else. A failure that spends the last replan blocks the goal, so it can
        // neither learn a lesson nor spend a remedy that the blocked goal would never use.
        boolean blocked = goal.isPresent() && !board.recordReplan(goalId);
        if (!blocked) {
            // The advice of the previous failure only becomes spent now, if this failure is the same trouble: a remedy
            // nobody ran, or a failure about something else, is not evidence against it.
            settleAdvice(board, goalId, context);
        }
        Set<String> alreadyTried = new HashSet<>();
        if (goalId > 0) {
            goal.ifPresent(g -> g.lessons().stream()
                    .filter(l -> l.startsWith(TRIED))
                    .forEach(l -> alreadyTried.add(l.substring(TRIED.length()))));
            alreadyTried.addAll(tried.spent(goalId));
        }
        Diagnosis diagnosis = advisor.diagnose(
                tool, failureText, alreadyTried, remedy -> tried.changedContext(goalId, remedy, context));
        for (int i = 0; i < diagnosis.repeatedRemedies(); i++) {
            metrics.remedyRepeated();
        }
        recordBlocker(tool, diagnosis, factsLine);
        List<String> parts = new ArrayList<>();
        if (!factsLine.isBlank()) {
            parts.add(factsLine);
        }
        if (diagnosis.kind() != FailureKind.UNKNOWN) {
            parts.add(diagnosis.line());
        }
        if (goal.isPresent()) {
            long id = goal.get().id();
            if (!blocked && diagnosis.kind() != FailureKind.UNKNOWN) {
                board.addLesson(id, diagnosis.detail());
            }
            if (blocked) {
                // Say exactly what stopped the work: an owner can act on a named blocker, not on "something failed".
                parts.add(BUDGET_SPENT);
                String cause = diagnosis.kind() != FailureKind.UNKNOWN ? diagnosis.detail() : "";
                cause = cause == null ? "" : cause.strip();
                String detail = failureText == null ? "" : failureText.strip();
                if (detail.length() > 80) {
                    detail = detail.substring(0, 80);
                }
                String blocker = cause.isEmpty()
                        ? detail
                        : detail.isEmpty() || detail.equals(cause) ? cause : cause + " (" + detail + ")";
                if (!blocker.isEmpty()) {
                    parts.add("blocker: " + blocker);
                }
            }
        }
        // The remedies are only advice until the next matching failure proves they were run and did not work.
        if (goalId > 0 && !blocked && !diagnosis.remedies().isEmpty()) {
            tried.advised(goalId, diagnosis.remedies());
            pendingAdvice.put(goalId, new Advice(diagnosis.remedies(), context));
        } else if (goalId > 0) {
            pendingAdvice.remove(goalId);
        }
        return String.join("; ", parts);
    }

    /**
     * The same trouble again proves the previous advice was actually tried and failed: it becomes spent, and a lesson
     * records it. A failure about another cause leaves the advice unspent.
     */
    private void settleAdvice(GoalBoard board, long goalId, String context) {
        if (goalId <= 0) return;
        Advice advice = pendingAdvice.remove(goalId);
        if (advice == null || !advice.context().equals(context)) {
            return;
        }
        for (String remedy : advice.remedies()) {
            tried.failed(goalId, remedy, context);
            board.addLesson(goalId, TRIED + remedy);
        }
    }

    /** The situation a failure happened in, so a changed prerequisite can make a remedy useful again. */
    private static String contextOf(String tool, String failureText) {
        String text = failureText == null ? "" : failureText.strip().toLowerCase(java.util.Locale.ROOT);
        return (tool == null ? "" : tool) + '|' + text;
    }

    /** Routes terminal results without inferring owner intent from user-facing summary text. */
    public String onTerminal(
            GoalBoard board, long planId, String tool, TaskDisposition disposition, String summary, String factsLine) {
        return onTerminal(board, planId, null, tool, disposition, summary, factsLine);
    }

    public String onTerminal(
            GoalBoard board,
            long planId,
            dev.friendai.foundation.companion.CompanionId planOwner,
            String tool,
            TaskDisposition disposition,
            String summary,
            String factsLine) {
        TaskDisposition terminal = disposition == null ? TaskDisposition.FAILED : disposition;
        if (terminal == TaskDisposition.CANCELLED) {
            detector.reset();
            return factsLine == null ? "" : factsLine;
        }
        if (!terminal.failure()) return factsLine == null ? "" : factsLine;
        return onFailure(board, planId, planOwner, tool, summary, factsLine);
    }

    /** True for the summaries of work that was stopped or cancelled on purpose rather than failed. */
    public static boolean isCancellation(String text) {
        if (text == null) {
            return false;
        }
        String lower = text.strip().toLowerCase(java.util.Locale.ROOT);
        return lower.startsWith("stopped") || lower.startsWith("cancelled") || lower.startsWith("canceled");
    }

    /**
     * A task or plan finished well.
     *
     * @return text to append to the event line, possibly empty
     */
    public String onSuccess(GoalBoard board, long planId, String factsLine, GuardFacts facts) {
        return onSuccess(board, planId, null, factsLine, facts);
    }

    public String onSuccess(
            GoalBoard board,
            long planId,
            dev.friendai.foundation.companion.CompanionId planOwner,
            String factsLine,
            GuardFacts facts) {
        detector.reset();
        List<String> parts = new ArrayList<>();
        if (!factsLine.isBlank()) {
            parts.add(factsLine);
        }
        Optional<Goal> goal = board.goalOfPlan(planId, planOwner);
        if (goal.isPresent()) {
            long goalId = goal.get().id();
            var unmet = board.unmet(goalId, facts);
            if (!unmet.isEmpty()) {
                parts.add("unmet: "
                        + String.join("; ", unmet.stream().map(c -> c.text()).toList()));
            } else if (!goal.get().criteria().isEmpty()) {
                // The work that was failing now verifiably succeeds: retire the advice so a later identical
                // failure is not told that a remedy which worked was already known to fail.
                Advice advice = pendingAdvice.remove(goalId);
                if (advice != null) {
                    for (String remedy : advice.remedies()) {
                        tried.succeeded(goalId, remedy);
                    }
                }
                parts.add("all criteria confirmed: call finish_goal");
            }
        }
        return String.join("; ", parts);
    }

    /** Drops a goal that is no longer on the board, so its ledger cannot outlive it. */
    public void forget(long goalId) {
        tried.forget(goalId);
        pendingAdvice.remove(goalId);
    }

    private void recordBlocker(String tool, Diagnosis diagnosis, String factsLine) {
        if (diagnosis == null || diagnosis.kind() == FailureKind.UNKNOWN) return;
        String evidenceText = factsLine == null ? "" : factsLine.toLowerCase(java.util.Locale.ROOT);
        RepeatedBlockerDetector.Evidence evidence = evidenceText.contains("unchanged")
                        || evidenceText.contains("changed nothing")
                        || evidenceText.contains("no progress")
                ? RepeatedBlockerDetector.Evidence.UNCHANGED
                : RepeatedBlockerDetector.Evidence.UNKNOWN;
        detector.observe(new RepeatedBlockerDetector.Attempt(
                        tool,
                        diagnosis.kind(),
                        diagnosis.detail(),
                        evidence,
                        false,
                        false,
                        0L,
                        System.currentTimeMillis()))
                .ifPresent(incident -> {
                    try {
                        incidentSink.accept(incident);
                    } catch (RuntimeException ignored) {
                        // Diagnostics must never change recovery.
                    }
                });
    }
}
