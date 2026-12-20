package dev.friendai.agent.eval;

import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/** Comparable numeric observations shared by the headless and world evaluation harnesses. */
public final class EvaluationMetrics {
    public static final int FORMAT = 1;

    private EvaluationMetrics() {}

    /** Percentiles of one comparable sample population. Missing measurements are never replaced with zero. */
    public record Distribution(int observed, int total, Double p50, Double p95, List<Double> samples) {}

    public static Distribution distribution(List<? extends Number> values) {
        List<Double> sorted = values.stream()
                .filter(Objects::nonNull)
                .map(Number::doubleValue)
                .sorted()
                .toList();
        int n = sorted.size();
        Double median = null;
        if (n >= 2) median = (sorted.get((n - 1) / 2) + sorted.get(n / 2)) / 2.0;
        Double p95 = n >= 20 ? sorted.get((int) Math.ceil(n * 0.95) - 1) : null;
        return new Distribution(n, values.size(), median, p95, sorted);
    }

    /** Stable fixture identity; compare only rows from an unchanged fixture, mode and runtime environment. */
    public static String fixtureId(Scenario scenario) {
        try {
            byte[] data = new Gson().toJson(scenario).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Safe numeric report data, without any model text, prompts, tool arguments, keys or endpoint details. */
    public record Sample(
            boolean passed,
            boolean settled,
            int requests,
            Integer inputTokens,
            Integer outputTokens,
            Integer estimatedInputTokens,
            boolean syntheticUsage,
            int failedCalls,
            int redundantRetries,
            int unchangedRepeats,
            int falseConfirmations,
            int failedActionClaims,
            int clarifications,
            int unscriptedCalls,
            int plannerConsultations,
            int plansApplied,
            ScenarioRunner.Timeline timeline) {
        public static Sample from(ScenarioRunner.Result result) {
            return new Sample(
                    result.passed(),
                    result.settled(),
                    result.requests(),
                    result.usageInputTokens(),
                    result.usageOutputTokens(),
                    result.estimatedInputTokens(),
                    result.syntheticUsage(),
                    result.failedToolCalls(),
                    result.redundantRetries(),
                    result.unchangedRepeats(),
                    result.falseConfirmations(),
                    result.failedActionClaims(),
                    result.clarifications(),
                    result.unscriptedToolCalls(),
                    result.plannerConsultations(),
                    result.plansApplied(),
                    result.timeline());
        }
    }

    public record ScenarioRow(
            String name,
            String fixtureId,
            List<Sample> samples,
            Distribution firstReplyMs,
            Distribution firstActionMs,
            Distribution turnEndMs,
            Distribution requests) {
        public static ScenarioRow of(Scenario scenario, List<ScenarioRunner.Result> results) {
            List<Sample> samples = results.stream().map(Sample::from).toList();
            return new ScenarioRow(
                    scenario.name(),
                    EvaluationMetrics.fixtureId(scenario),
                    samples,
                    distribution(samples.stream()
                            .map(s -> s.timeline().eventToFirstSpeechMs())
                            .toList()),
                    distribution(samples.stream()
                            .map(s -> s.timeline().eventToFirstActionMs())
                            .toList()),
                    distribution(samples.stream()
                            .map(s -> s.timeline().eventToLastTurnEndMs())
                            .toList()),
                    distribution(samples.stream().map(Sample::requests).toList()));
        }
    }

    public record Baseline(
            int format, String revision, String mode, String java, String os, List<ScenarioRow> scenarios) {}

    public record Delta(
            String scenario,
            String status,
            Double requestsP50,
            Double firstReplyP50Ms,
            Double firstActionP50Ms,
            Double turnEndP50Ms,
            Double firstReplyP95Ms,
            Double firstActionP95Ms,
            Double turnEndP95Ms) {}

    /** Compare like-for-like fixtures only; a positive delta means the measurement increased. */
    public static List<Delta> compare(Baseline before, Baseline after) {
        if (before.format() != after.format()
                || !before.mode().equals(after.mode())
                || !before.java().equals(after.java())
                || !before.os().equals(after.os())) {
            throw new IllegalArgumentException("baseline format, mode or environment changed");
        }
        return after.scenarios().stream()
                .map(current -> {
                    ScenarioRow previous = before.scenarios().stream()
                            .filter(row -> row.name().equals(current.name()))
                            .findFirst()
                            .orElse(null);
                    if (previous == null || !previous.fixtureId().equals(current.fixtureId())) {
                        return new Delta(
                                current.name(),
                                previous == null ? "new" : "fixture changed",
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null);
                    }
                    return new Delta(
                            current.name(),
                            "comparable",
                            difference(
                                    previous.requests().p50(),
                                    current.requests().p50()),
                            difference(
                                    previous.firstReplyMs().p50(),
                                    current.firstReplyMs().p50()),
                            difference(
                                    previous.firstActionMs().p50(),
                                    current.firstActionMs().p50()),
                            difference(
                                    previous.turnEndMs().p50(),
                                    current.turnEndMs().p50()),
                            difference(
                                    previous.firstReplyMs().p95(),
                                    current.firstReplyMs().p95()),
                            difference(
                                    previous.firstActionMs().p95(),
                                    current.firstActionMs().p95()),
                            difference(
                                    previous.turnEndMs().p95(),
                                    current.turnEndMs().p95()));
                })
                .toList();
    }

    private static Double difference(Double before, Double after) {
        return before == null || after == null ? null : after - before;
    }

    /** A world-tree receipt is valid only for the item/effect requested and cannot exceed its physical job share. */
    public static boolean validTreeReceipt(dev.friendai.execution.TaskWorkResult.Line line, int requested) {
        return "minecraft:oak_log".equals(line.itemId())
                && line.evidence() == dev.friendai.execution.TaskWorkResult.Evidence.PICKED_UP
                && line.requested() == requested
                && line.verified() <= requested;
    }
}
