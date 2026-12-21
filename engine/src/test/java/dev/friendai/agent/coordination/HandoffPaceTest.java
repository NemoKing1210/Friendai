package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** A handoff walk is bounded by lack of progress, not by its total length. */
class HandoffPaceTest {
    @Test
    void anApproachThatKeepsClosingTheDistanceNeverStalls() {
        HandoffPace pace = new HandoffPace();
        int tick = 0;
        for (double distance = 40; distance > 2; distance -= 0.1) {
            tick++;
            pace.observed(distance, tick);
        }

        assertFalse(pace.stalled(tick), "progress at every step keeps the walk alive");
    }

    @Test
    void aBodyThatStopsMakingHeadwayIsReleasedAfterTheInterval() {
        HandoffPace pace = new HandoffPace();
        assertTrue(pace.observed(20, 1));
        assertFalse(pace.stalled(1 + HandoffPace.MAX_TICKS_WITHOUT_PROGRESS));
        assertTrue(pace.stalled(2 + HandoffPace.MAX_TICKS_WITHOUT_PROGRESS), "no progress for the interval");
    }

    @Test
    void realProgressRestartsTheInterval() {
        HandoffPace pace = new HandoffPace();
        pace.observed(20, 1);
        assertTrue(pace.observed(10, 300));
        assertFalse(pace.stalled(300 + HandoffPace.MAX_TICKS_WITHOUT_PROGRESS));
        assertTrue(pace.stalled(301 + HandoffPace.MAX_TICKS_WITHOUT_PROGRESS));
    }
}
