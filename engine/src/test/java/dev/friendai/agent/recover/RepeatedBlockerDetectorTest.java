package dev.friendai.agent.recover;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RepeatedBlockerDetectorTest {
    private static RepeatedBlockerDetector.Attempt attempt(
            String detail, RepeatedBlockerDetector.Evidence evidence, long now, boolean waiting) {
        return new RepeatedBlockerDetector.Attempt(
                "mine_blocks", FailureKind.RESOURCE_NOT_FOUND, detail, evidence, waiting, false, 100L, now);
    }

    @Test
    void repeatedSameBlockerEmitsOneBoundedIncident() {
        RepeatedBlockerDetector detector = new RepeatedBlockerDetector(3, 100_000L);
        assertTrue(detector.observe(
                        attempt("source at 10, 20, 30 is gone", RepeatedBlockerDetector.Evidence.UNCHANGED, 0, false))
                .isEmpty());
        assertTrue(detector.observe(attempt(
                        "source at 11, 21, 31 is gone", RepeatedBlockerDetector.Evidence.UNCHANGED, 10_000, false))
                .isEmpty());
        var incident = detector.observe(
                attempt("source at 12, 22, 32 is gone", RepeatedBlockerDetector.Evidence.UNCHANGED, 20_000, false));
        assertTrue(incident.isPresent());
        assertEquals(3, incident.get().attempts());
        assertEquals(20_000L, incident.get().elapsedMillis());
        assertEquals(300L, incident.get().workTicks());
        assertEquals("unchanged", incident.get().facts().get("evidence"));
        assertTrue(
                detector.observe(attempt(
                                "source at 12, 22, 32 is gone",
                                RepeatedBlockerDetector.Evidence.UNCHANGED,
                                30_000,
                                false))
                        .isEmpty(),
                "the same episode is emitted once");
    }

    @Test
    void progressOrLegitimateWaitDoesNotCountAsALoop() {
        RepeatedBlockerDetector detector = new RepeatedBlockerDetector(2, 100_000L);
        assertTrue(
                detector.observe(attempt("furnace still smelting", RepeatedBlockerDetector.Evidence.UNCHANGED, 0, true))
                        .isEmpty());
        assertTrue(detector.observe(
                        attempt("furnace still smelting", RepeatedBlockerDetector.Evidence.UNCHANGED, 10, true))
                .isEmpty());
        assertTrue(detector.observe(attempt("blocked", RepeatedBlockerDetector.Evidence.UNCHANGED, 20, false))
                .isEmpty());
        assertTrue(detector.observe(attempt("blocked", RepeatedBlockerDetector.Evidence.CHANGED, 30, false))
                .isEmpty());
        assertTrue(
                detector.observe(attempt("blocked", RepeatedBlockerDetector.Evidence.UNCHANGED, 40, false))
                        .isEmpty(),
                "progress reset the episode");
        assertFalse(detector.observe(attempt("blocked", RepeatedBlockerDetector.Evidence.UNCHANGED, 50, false))
                .isEmpty());
    }
}
