package dev.friendai.foundation.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class SessionComparisonTest {
    private static final Map<String, String> CONDITIONS = Map.of(
            "world", "arena-1",
            "scenario", "survival-run",
            "model", "claude-sonnet-5-5",
            "provider", "anthropic",
            "roster", "3",
            "settingsFingerprint", "sha256:abc");

    private static SessionComparison.SessionSummary summary(
            String version, double minutes, double verified, double tokens, Map<String, String> conditions) {
        return new SessionComparison.SessionSummary(
                "run-" + version,
                version,
                "survival-run",
                conditions,
                Map.of(
                        "activeMinutes",
                        minutes,
                        "verifiedTasks",
                        verified,
                        "inputTokens",
                        tokens,
                        "failedTasks",
                        1.0,
                        "routeReplans",
                        2.0));
    }

    @Test
    void identicalConditionsCompareDeterministicallyAndShowAnImprovement() {
        var baseline = summary("0.306.0", 10, 4, 20_000, CONDITIONS);
        var candidate = summary("0.307.0", 10, 6, 15_000, CONDITIONS);

        var first = SessionComparison.compare(baseline, candidate);
        var second = SessionComparison.compare(baseline, candidate);

        assertTrue(first.comparable());
        assertEquals(first.report(), second.report());
        assertTrue(first.report().contains("verifiedTasks | 4.00 | 6.00 | +2.00 (+50.00%)"), first.report());
        assertTrue(first.report().contains("inputTokens | 20000.00 | 15000.00 | -5000.00 (-25.00%)"), first.report());
        assertTrue(first.report().contains("Normalized rates"));
    }

    @Test
    void changedConditionMarksTheComparisonIncomparable() {
        var changed = Map.of(
                "world", "arena-2",
                "scenario", "survival-run",
                "model", "claude-sonnet-5-5",
                "provider", "anthropic",
                "roster", "3",
                "settingsFingerprint", "sha256:abc");
        var result = SessionComparison.compare(
                summary("0.306.0", 10, 4, 20_000, CONDITIONS), summary("0.307.0", 10, 8, 20_000, changed));

        assertFalse(result.comparable());
        assertTrue(result.blockers().contains("condition_changed:world"));
        assertTrue(result.report().contains("world: arena-1 -> arena-2"), result.report());
        assertTrue(result.report().contains("Do not rank these sessions"));
    }

    @Test
    void aShorterSessionIsNotAutomaticallyBetterAndMissingUsageIsUnknown() {
        var baseline = summary("0.306.0", 10, 6, 20_000, CONDITIONS);
        var candidate = new SessionComparison.SessionSummary(
                "run-short",
                "0.307.0",
                "survival-run",
                CONDITIONS,
                Map.of("activeMinutes", 2.0, "verifiedTasks", 2.0, "failedTasks", 0.0));
        var result = SessionComparison.compare(baseline, candidate);

        assertTrue(result.comparable());
        assertTrue(result.report().contains("Candidate session has materially less active time"), result.report());
        assertTrue(result.report().contains("candidate ran shorter; compare rates"), result.report());
        assertTrue(
                result.report().contains("inputTokens | 20000.00 | missing | unknown | candidate missing"),
                result.report());
        assertTrue(result.report().contains("- inputTokens: unknown"), result.report());
    }
}
