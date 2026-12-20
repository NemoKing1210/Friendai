package dev.friendai.agent.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.execution.TaskWorkResult;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class EvaluationMetricsTest {
    @Test
    void percentilesKeepUnknownSamplesAndRequireEnoughComparableObservations() {
        var shortRun = EvaluationMetrics.distribution(Arrays.asList(10, null, 30));
        assertEquals(2, shortRun.observed());
        assertEquals(3, shortRun.total());
        assertEquals(20.0, shortRun.p50());
        assertNull(shortRun.p95());
        var longRun = EvaluationMetrics.distribution(
                IntStream.rangeClosed(1, 20).boxed().toList());
        assertEquals(10.5, longRun.p50());
        assertEquals(19.0, longRun.p95());
        assertNull(EvaluationMetrics.distribution(Arrays.<Integer>asList(null, null))
                .p50());
    }

    @Test
    void comparisonsOnlyUseCompatibleFixtureAndClockProvenance() {
        var oldTime = EvaluationMetrics.distribution(List.of(100, 100));
        var newTime = EvaluationMetrics.distribution(List.of(80, 80));
        var oldRow = new EvaluationMetrics.ScenarioRow("test", "hash", List.of(), oldTime, oldTime, oldTime, oldTime);
        var newRow = new EvaluationMetrics.ScenarioRow("test", "hash", List.of(), newTime, newTime, newTime, newTime);
        var before = new EvaluationMetrics.Baseline(1, "old", "virtual", "25", "test", List.of(oldRow));
        var after = new EvaluationMetrics.Baseline(1, "new", "virtual", "25", "test", List.of(newRow));
        assertEquals(-20.0, EvaluationMetrics.compare(before, after).getFirst().firstReplyP50Ms());
        assertNull(EvaluationMetrics.compare(before, after).getFirst().firstReplyP95Ms());

        var changed =
                new EvaluationMetrics.ScenarioRow("test", "different", List.of(), newTime, newTime, newTime, newTime);
        var changedBaseline = new EvaluationMetrics.Baseline(1, "new", "virtual", "25", "test", List.of(changed));
        assertNull(EvaluationMetrics.compare(before, changedBaseline).getFirst().firstReplyP50Ms());
        var live = new EvaluationMetrics.Baseline(1, "new", "live", "25", "test", List.of(newRow));
        assertThrows(IllegalArgumentException.class, () -> EvaluationMetrics.compare(before, live));
    }

    @Test
    void wrongItemEvidenceAndQuantityCannotCountAsVerifiedTreeWork() {
        var pickedUp = TaskWorkResult.Evidence.PICKED_UP;
        assertTrue(EvaluationMetrics.validTreeReceipt(new TaskWorkResult.Line("minecraft:oak_log", 4, 4, pickedUp), 4));
        assertFalse(
                EvaluationMetrics.validTreeReceipt(new TaskWorkResult.Line("minecraft:birch_log", 4, 4, pickedUp), 4));
        assertFalse(
                EvaluationMetrics.validTreeReceipt(new TaskWorkResult.Line("minecraft:oak_log", 4, 5, pickedUp), 4));
        assertFalse(EvaluationMetrics.validTreeReceipt(
                new TaskWorkResult.Line("minecraft:oak_log", 4, 4, TaskWorkResult.Evidence.DROPPED), 4));
    }
}
