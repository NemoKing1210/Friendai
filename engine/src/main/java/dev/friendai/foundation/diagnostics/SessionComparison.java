package dev.friendai.foundation.diagnostics;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Deterministic comparison of two comparable session summaries. It compares the same scenario only, exposes changed
 * world/model/roster constraints and active-time differences, and never treats fewer completed tasks in a shorter
 * session as an improvement. Missing values stay unknown rather than becoming zero.
 */
public final class SessionComparison {
    /** Conditions that must match before two summaries are comparable. */
    public static final List<String> COMPARABLE_CONDITIONS =
            List.of("world", "scenario", "model", "provider", "roster", "settingsFingerprint");

    /** Metrics compared across versions; unknown metrics are omitted from the delta list. */
    public static final List<String> TRACKED_METRICS = List.of(
            "activeMinutes",
            "verifiedTasks",
            "failedTasks",
            "partialTasks",
            "unplannedIdleMinutes",
            "waitMinutes",
            "routeReplans",
            "routeAttempts",
            "p95TickMs",
            "inputTokens",
            "outputTokens",
            "modelRequests");

    public record SessionSummary(
            String label,
            String version,
            String scenario,
            Map<String, String> conditions,
            Map<String, Double> metrics) {
        public SessionSummary {
            label = label == null ? "" : label;
            version = version == null ? "" : version;
            scenario = scenario == null ? "" : scenario;
            conditions = conditions == null ? Map.of() : Map.copyOf(conditions);
            metrics = metrics == null ? Map.of() : Map.copyOf(metrics);
        }
    }

    public record Result(boolean comparable, List<String> blockers, String report) {}

    private SessionComparison() {}

    /** Compares a baseline summary with a candidate and renders a deterministic Markdown report. */
    public static Result compare(SessionSummary baseline, SessionSummary candidate) {
        if (baseline == null || candidate == null) {
            return new Result(
                    false, List.of("missing_summary"), "# Comparison\n" + "comparable: no (missing summary)\n");
        }
        List<String> blockers = new ArrayList<>();
        Map<String, String[]> conditionRows = new TreeMap<>();
        for (String key : COMPARABLE_CONDITIONS) {
            String left = baseline.conditions().getOrDefault(key, "");
            String right = candidate.conditions().getOrDefault(key, "");
            if (!left.equals(right)) {
                blockers.add("condition_changed:" + key);
                conditionRows.put(key, new String[] {left, right});
            }
        }
        String scenario = baseline.scenario().isBlank() ? candidate.scenario() : baseline.scenario();
        if (scenario.isBlank()) blockers.add("scenario_unknown");
        if (baseline.version().equals(candidate.version())) blockers.add("same_version");

        StringBuilder text = new StringBuilder();
        text.append("# Session comparison\n");
        text.append("baseline: ")
                .append(display(baseline.label(), "baseline"))
                .append(" (")
                .append(display(baseline.version(), "unknown"))
                .append(")\n");
        text.append("candidate: ")
                .append(display(candidate.label(), "candidate"))
                .append(" (")
                .append(display(candidate.version(), "unknown"))
                .append(")\n");
        text.append("scenario: ").append(display(scenario, "unknown")).append('\n');
        boolean comparable = blockers.isEmpty();
        text.append("comparable: ").append(comparable ? "yes" : "no");
        if (!blockers.isEmpty())
            text.append(" (").append(String.join(", ", blockers)).append(')');
        text.append("\n\n");
        if (!conditionRows.isEmpty()) {
            text.append("## Confounders\n");
            for (var entry : conditionRows.entrySet()) {
                text.append("- ")
                        .append(entry.getKey())
                        .append(": ")
                        .append(display(entry.getValue()[0], "unknown"))
                        .append(" -> ")
                        .append(display(entry.getValue()[1], "unknown"))
                        .append('\n');
            }
            text.append('\n');
        }
        text.append("## Metrics\n");
        text.append("| metric | baseline | candidate | delta | note |\n|---|---|---|---|---|\n");
        double baseMinutes = baseline.metrics().getOrDefault("activeMinutes", Double.NaN);
        double candidateMinutes = candidate.metrics().getOrDefault("activeMinutes", Double.NaN);
        boolean activeTimeKnown = !Double.isNaN(baseMinutes) && !Double.isNaN(candidateMinutes);
        if (!activeTimeKnown) {
            text.append("| activeMinutes | missing | missing | unknown | ");
            text.append(display(baseline.metrics().containsKey("activeMinutes") ? "present" : "missing", "missing"))
                    .append(" / ")
                    .append(display(
                            candidate.metrics().containsKey("activeMinutes") ? "present" : "missing", "missing"))
                    .append(" |\n");
        }
        boolean shorter = activeTimeKnown && candidateMinutes < baseMinutes * 0.8;
        for (String metric : TRACKED_METRICS) {
            if (activeTimeKnown && "activeMinutes".equals(metric)) {
                appendRow(text, metric, baseMinutes, candidateMinutes, false, "");
                continue;
            }
            Double left = baseline.metrics().get(metric);
            Double right = candidate.metrics().get(metric);
            if (left == null || right == null || Double.isNaN(left) || Double.isNaN(right)) {
                text.append("| ")
                        .append(metric)
                        .append(" | ")
                        .append(left == null ? "missing" : format(left))
                        .append(" | ")
                        .append(right == null ? "missing" : format(right))
                        .append(" | unknown | ")
                        .append(left == null ? "baseline missing" : "candidate missing")
                        .append(" |\n");
                continue;
            }
            String note = "";
            if (shorter && (metric.endsWith("Tasks") || metric.endsWith("Tokens") || metric.endsWith("Requests"))) {
                note = "candidate ran shorter; compare rates";
            }
            appendRow(text, metric, left, right, false, note);
        }
        text.append('\n');
        if (!comparable) {
            text.append("Do not rank these sessions: the differences above confound the measurement.\n\n");
        }
        if (shorter) {
            text.append(
                    "Candidate session has materially less active time; total-count reductions alone are not an improvement.\n\n");
        }
        text.append("## Normalized rates (per active minute)\n");
        if (!activeTimeKnown || baseMinutes <= 0.0 || candidateMinutes <= 0.0) {
            text.append("- unknown: activeMinutes is missing or zero on one side\n");
        } else {
            for (String metric : List.of("verifiedTasks", "failedTasks", "inputTokens", "modelRequests")) {
                Double left = baseline.metrics().get(metric);
                Double right = candidate.metrics().get(metric);
                if (left == null || right == null || Double.isNaN(left) || Double.isNaN(right)) {
                    text.append("- ").append(metric).append(": unknown\n");
                    continue;
                }
                text.append("- ")
                        .append(metric)
                        .append(": ")
                        .append(format(left / baseMinutes))
                        .append(" -> ")
                        .append(format(right / candidateMinutes))
                        .append('\n');
            }
        }
        return new Result(comparable, List.copyOf(blockers), text.toString());
    }

    private static void appendRow(
            StringBuilder text, String metric, double left, double right, boolean higherIsBetter, String note) {
        double delta = right - left;
        String percent;
        if (left == 0.0) {
            percent = right == 0.0 ? "0.0%" : "n/a";
        } else {
            double ratio = delta / Math.abs(left) * 100.0;
            percent = (ratio > 0.0 ? "+" : "") + format(ratio) + "%";
        }
        text.append("| ")
                .append(metric)
                .append(" | ")
                .append(format(left))
                .append(" | ")
                .append(format(right))
                .append(" | ")
                .append(delta > 0.0 ? "+" : "")
                .append(format(delta))
                .append(" (")
                .append(percent)
                .append(") | ")
                .append(note)
                .append(" |\n");
    }

    private static String display(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String format(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) return "unknown";
        return String.format(Locale.ROOT, "%.2f", value);
    }
}
