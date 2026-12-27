package dev.friendai.agent.autonomy;

import dev.friendai.agent.recover.FailureKind;
import dev.friendai.agent.recover.RecoveryAdvisor;
import dev.friendai.foundation.text.UserMessage;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** The model-facing lines about free time. */
public final class FreeTimeText {
    private FreeTimeText() {}

    /** The state-block line, empty while free time is off so ordinary prompts stay short. */
    public static String stateLine(FreeTime state, long nowMillis) {
        if (!state.on()) {
            return "";
        }
        long minutes = Math.max(0, nowMillis - state.sinceMillis()) / 60_000;
        Shift shift = state.shift();
        return "Free time: on for " + minutes + " min; "
                + (shift == null
                        ? "between activities"
                        : "current activity: " + shift.goal() + " (purpose: " + shift.purpose() + "; budget: "
                                + shift.budget() + "; stops when "
                                + shift.stopWhen().phrase() + ")");
    }

    /** The audit's note for a shift that ended for a reason other than its own work finishing, or empty. */
    public static String stopNote(ShiftRecord record) {
        return record.stopWhen() == ShiftStopWhen.DONE
                ? ""
                : " [" + record.stopWhen().name() + "]";
    }

    /** Older saves may still contain these lines in the owner's away summary. */
    public static boolean retiredNotice(String key) {
        return switch (key == null ? "" : key) {
            case "friendai.freetime.stage_reached",
                    "friendai.freetime.shift_report.failed",
                    "friendai.freetime.shift_report.scaffold_needed",
                    "friendai.freetime.shift_report.food_not_found",
                    "friendai.freetime.shift_report.support_needed",
                    "friendai.freetime.shift_report.place_protected",
                    "friendai.freetime.shift_report.tree_unreachable",
                    "friendai.freetime.storage_full" -> true;
            default -> false;
        };
    }

    /**
     * A structured English fact for a saved away-summary line, or empty when it is retired or carries nothing useful.
     * Literal lines (new structured facts) pass through; older encoded translation keys are translated to facts so
     * the model can tell the owner in its own words after a reload or upgrade.
     */
    public static Optional<String> awayFact(String line) {
        if (line == null || line.isBlank()) {
            return Optional.empty();
        }
        Optional<UserMessage> encoded = AwaySummary.translationMessage(line);
        if (encoded.isEmpty()) {
            return Optional.of(FreeTime.cut(line.strip(), 200));
        }
        return awayFact(encoded.get());
    }

    private static Optional<String> awayFact(UserMessage message) {
        String key = message.key();
        if (retiredNotice(key)) {
            return Optional.empty();
        }
        String first = arg(message, 0);
        String second = arg(message, 1);
        String fact = switch (key) {
            case "friendai.freetime.idle_start" -> "free time started while the owner was away";
            case "friendai.freetime.no_plan.wish" ->
                "the owner's free-time wish could not be planned" + (first.isBlank() ? "" : ": " + first);
            case "friendai.freetime.no_plan.empty_reply" -> "the planner returned no answer";
            case "friendai.freetime.no_plan.no_json" -> "the planner answered with text instead of a plan";
            case "friendai.freetime.no_plan.broken_json" -> "the planner returned unreadable plan data";
            case "friendai.freetime.no_plan.truncated" -> "the plan was cut off at the output limit";
            case "friendai.freetime.no_plan.rejected" ->
                "the plan was rejected because its actions were invalid or unavailable"
                        + (first.isBlank() ? "" : " (" + first + ")");
            case "friendai.freetime.no_plan.too_large" -> "the plan exceeds the queue limits";
            case "friendai.freetime.no_plan.timeout" -> "the planner did not answer in time";
            case "friendai.freetime.no_plan.blocked" ->
                "the planner said something is still missing for the next stage";
            case "friendai.freetime.no_plan.unavailable" -> "the planner could not be reached";
            case "friendai.freetime.no_plan.step" -> "the plan was rejected at step " + first;
            case "friendai.freetime.no_plan.invalid_steps" ->
                "the plan was rejected because its actions were invalid or unavailable";
            case "friendai.routine.exhausted" -> "routine \"" + first + "\" finished its planned runs";
            case "friendai.routine.paused" ->
                "routine \"" + first + "\" is paused because free time is off or initiative is passive";
            case "friendai.routine.done" -> "routine \"" + first + "\" finished its run";
            case "friendai.routine.failed" ->
                "routine \"" + first + "\" failed" + (second.isBlank() ? "" : ": " + second);
            case "friendai.routine.failed_unknown" -> "routine \"" + first + "\" failed with no detail";
            case "friendai.routine.interrupted" -> "routine \"" + first + "\" was interrupted";
            case "friendai.freetime.storage_full" -> "a free-time shift stopped because storage was full";
            default -> "";
        };
        return fact.isBlank() ? Optional.empty() : Optional.of(FreeTime.cut(fact, 200));
    }

    private static String arg(UserMessage message, int index) {
        if (message.args().size() <= index) {
            return "";
        }
        Object value = message.args().get(index);
        return value == null ? "" : value.toString().strip();
    }

    /** A translated owner line for an actionable blocker. Other failures stay in shift history. */
    public static Optional<UserMessage> shiftFailureMessage(String summary) {
        if (summary != null && summary.contains("storage is full")) {
            return Optional.of(UserMessage.of("friendai.freetime.storage_full"));
        }
        if (summary != null && summary.contains("storage_full")) {
            return Optional.of(UserMessage.of("friendai.freetime.storage_full"));
        }
        var diagnosis = new RecoveryAdvisor().diagnose("", summary, Set.of());
        if (diagnosis.kind() == FailureKind.MISSING_ITEM && diagnosis.detail().startsWith("missing scaffold blocks:")) {
            return Optional.of(UserMessage.of("friendai.freetime.shift_report.scaffold_needed"));
        }
        if (diagnosis.kind() == FailureKind.RESOURCE_NOT_FOUND
                && diagnosis.detail().equals("no food source in the local search area")) {
            return Optional.of(UserMessage.of("friendai.freetime.shift_report.food_not_found"));
        }
        if (diagnosis.kind() == FailureKind.UNREACHABLE && diagnosis.detail().startsWith("missing support at")) {
            return Optional.of(UserMessage.of("friendai.freetime.shift_report.support_needed"));
        }
        if (diagnosis.kind() == FailureKind.RESOURCE_NOT_FOUND
                && diagnosis.detail().startsWith("protected by the place ")) {
            return Optional.of(UserMessage.of(
                    "friendai.freetime.shift_report.place_protected",
                    diagnosis.detail().substring("protected by the place ".length())));
        }
        if (diagnosis.kind() == FailureKind.UNREACHABLE && diagnosis.detail().equals("no way up the tree")) {
            return Optional.of(UserMessage.of("friendai.freetime.shift_report.tree_unreachable"));
        }
        return Optional.empty();
    }

    /**
     * An English, self-contained away fact for a known shift-failure line, so an owner who was away hears it on
     * return without depending on a translation key that is retired from older saves. The key alone is used when the
     * detail adds nothing, otherwise the summary is appended in a bounded form.
     */
    public static String awayFailureFact(UserMessage line, String summary) {
        String key = line == null ? "" : line.key();
        String fact = switch (key == null ? "" : key) {
            case "friendai.freetime.storage_full" -> "a free-time shift stopped because storage was full";
            case "friendai.freetime.shift_report.scaffold_needed" ->
                "a free-time shift stopped because it needed a dirt or cobblestone block to climb a tree";
            case "friendai.freetime.shift_report.food_not_found" ->
                "a free-time shift stopped because no food was found nearby";
            case "friendai.freetime.shift_report.support_needed" ->
                "a free-time shift stopped because the build site needed support blocks it did not have";
            case "friendai.freetime.shift_report.place_protected" ->
                "a free-time shift stopped because the place was protected" + argumentSuffix(line, " (%s)");
            case "friendai.freetime.shift_report.tree_unreachable" ->
                "a free-time shift stopped because the tree could not be climbed";
            default -> "a free-time shift could not finish";
        };
        if (!"a free-time shift could not finish".equals(fact)) return fact;
        return summary == null || summary.isBlank() ? fact : fact + ": " + FreeTime.cut(summary.strip(), 120);
    }

    private static String argumentSuffix(UserMessage line, String template) {
        if (line == null || line.args().isEmpty()) return "";
        Object first = line.args().getFirst();
        String value = first == null ? "" : first.toString().strip();
        return value.isBlank() ? "" : template.formatted(value);
    }

    /** An English diagnostic for tests and internal views; player-facing shift reports use translation keys. */
    public static String endReport(Shift shift, boolean success, String summary, ShiftStopWhen stopWhen) {
        ShiftStopWhen stop = stopWhen == null ? ShiftStopWhen.DONE : stopWhen;
        String purpose = shift == null ? ShiftContract.UNNAMED : shift.purpose();
        String done = summary == null || summary.isBlank()
                ? (success ? "done" : "nothing came of it")
                : FreeTime.cut(summary.strip(), 160);
        StringBuilder line =
                new StringBuilder("Free time: ").append(purpose).append(" — ").append(done);
        if (!done.equals(stop.phrase())) {
            line.append("; ").append(stop.phrase());
        }
        return line.append('.').toString();
    }

    /** The last shifts, newest first, one short line each. */
    public static List<String> recent(FreeTime state) {
        return state.history().stream()
                .map(r -> r.goal() + ": " + (r.success() ? "ok" : "failed")
                        + (r.summary().isBlank() ? "" : ", " + FreeTime.cut(r.summary(), 120)) + stopNote(r))
                .toList();
    }

    /** The next decision in words, for the owner's status and the audit. */
    public static String decisionLabel(ShiftPolicy.Decision decision) {
        if (decision instanceof ShiftPolicy.Reflex reflex) {
            return "reflex: " + reflex.need().kind();
        }
        if (decision instanceof ShiftPolicy.Fallback fallback) {
            return "fallback: " + fallback.need().kind();
        }
        if (decision instanceof ShiftPolicy.Director) {
            return "director";
        }
        if (decision instanceof ShiftPolicy.Expired) {
            return "close expired shift";
        }
        if (decision instanceof ShiftPolicy.CloseStale) {
            return "close stale shift";
        }
        if (decision instanceof ShiftPolicy.None waiting) {
            return waiting.reason().label();
        }
        if (decision instanceof ShiftPolicy.WaitBudget) {
            return "waiting for budget";
        }
        return "waiting";
    }

    /** Keeps the existing status field readable to older clients while allowing fixed labels to be localized. */
    public static java.util.Optional<String> decisionTranslationKey(String label) {
        for (ShiftPolicy.WaitReason reason : ShiftPolicy.WaitReason.values()) {
            if (reason.label().equals(label)) return Optional.of(reason.translationKey());
        }
        return Optional.empty();
    }

    /** One English line for the model or the audit; the owner-facing command builds its own components. */
    public static String statusLine(FreeTimeStatus status) {
        if (!status.on()) {
            return "Free time: off.";
        }
        StringBuilder sb = new StringBuilder("Free time: on");
        if (!status.activity().isBlank()) {
            sb.append("; activity: ").append(status.activity());
            if (!status.why().isBlank()) {
                sb.append(" (").append(status.why()).append(')');
            }
        } else {
            sb.append("; between activities");
        }
        if (!status.next().isBlank()) {
            sb.append("; next: ").append(status.next());
        }
        if (!status.preference().isBlank()) {
            sb.append("; preference: ").append(status.preference());
            if (!status.preferenceNote().isBlank())
                sb.append(" (").append(status.preferenceNote()).append(')');
        }
        if (!status.milestone().isBlank()) {
            sb.append("; improving: ").append(status.milestone());
            if (!status.developmentNext().isBlank()) sb.append("; next step: ").append(status.developmentNext());
            if (!status.blocker().isBlank()) sb.append("; blocked: ").append(status.blocker());
        } else if (!status.blocker().isBlank()) {
            sb.append("; development: ").append(status.blocker());
        }
        if (!status.budget().isBlank()) {
            sb.append("; budget: ").append(status.budget());
        }
        if (!status.last().isBlank()) {
            sb.append("; last: ").append(status.last());
        }
        if (!status.plannerModel().isBlank()) {
            sb.append("; planner model: ").append(status.plannerModel());
        }
        return sb.append('.').toString();
    }
}
