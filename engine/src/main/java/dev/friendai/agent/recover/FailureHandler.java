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
        if (isCancellation(failureText)) {
            // The player or the brain ended the work on purpose; that is no reason to diagnose, learn or replan.
            return factsLine;
        }
        Optional<Goal> goal = goalOfPlan(board, planId);
        Set<String> tried = new HashSet<>();
        goal.ifPresent(g -> g.lessons().stream()
                .filter(l -> l.startsWith(TRIED))
                .forEach(l -> tried.add(l.substring(TRIED.length()))));
        Diagnosis diagnosis = advisor.diagnose(tool, failureText, tried);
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
            // The budget decides first: a failure that spends the last replan blocks the goal, so the lesson it
            // would have taught is never used and must not grow the board.
            boolean replanned = board.recordReplan(id);
            if (replanned && diagnosis.kind() != FailureKind.UNKNOWN) {
                board.addLesson(id, diagnosis.detail());
                if (!diagnosis.remedies().isEmpty()) {
                    board.addLesson(id, TRIED + diagnosis.remedies().get(0));
                }
            }
            if (!replanned) {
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
        return String.join("; ", parts);
    }

    /** Routes terminal results without inferring owner intent from user-facing summary text. */
    public String onTerminal(
            GoalBoard board, long planId, String tool, TaskDisposition disposition, String summary, String factsLine) {
        TaskDisposition terminal = disposition == null ? TaskDisposition.FAILED : disposition;
        if (terminal == TaskDisposition.CANCELLED) {
            detector.reset();
            return factsLine == null ? "" : factsLine;
        }
        if (!terminal.failure()) return factsLine == null ? "" : factsLine;
        return onFailure(board, planId, tool, summary, factsLine);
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
        detector.reset();
        List<String> parts = new ArrayList<>();
        if (!factsLine.isBlank()) {
            parts.add(factsLine);
        }
        Optional<Goal> goal = goalOfPlan(board, planId);
        if (goal.isPresent()) {
            var unmet = board.unmet(goal.get().id(), facts);
            if (!unmet.isEmpty()) {
                parts.add("unmet: "
                        + String.join("; ", unmet.stream().map(c -> c.text()).toList()));
            } else if (!goal.get().criteria().isEmpty()) {
                parts.add("all criteria confirmed: call finish_goal");
            }
        }
        return String.join("; ", parts);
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

    private static Optional<Goal> goalOfPlan(GoalBoard board, long planId) {
        if (planId == 0) {
            return Optional.empty();
        }
        return board.all().stream().filter(g -> g.planId() == planId).findFirst();
    }
}
