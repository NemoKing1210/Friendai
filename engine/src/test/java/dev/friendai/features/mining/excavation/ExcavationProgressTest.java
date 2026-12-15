package dev.friendai.features.mining.excavation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ExcavationProgressTest {
    @Test
    void refusalSummaryNamesTheCountedReasonsAndSkips() {
        ExcavationProgress progress = new ExcavationProgress();
        progress.markSkipped("already empty");
        progress.markRefused("a cell supports the companion or its route");
        progress.markRefused("a cell cannot be reached safely");
        progress.markRefused("a cell supports the companion or its route");

        assertEquals(
                "a cell supports the companion or its route (2), a cell cannot be reached safely (1)",
                progress.refusalSummary());
    }

    @Test
    void noRefusalLeavesTheSummaryEmpty() {
        ExcavationProgress progress = new ExcavationProgress();
        progress.markSkipped("fluid");
        progress.markSkipped("container");

        assertTrue(progress.refusalSummary().isEmpty());
    }
}
