package dev.friendai.server.agent;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The food fallback must answer both acquisition shapes, including the batch item 645 named. */
class FreeTimePlanGateFallbackTest {
    @Test
    void bothAcquisitionShapesAreEligibleForTheFoodFallback() {
        assertTrue(FreeTimePlanGate.eligibleForFoodFallback("obtain_item"));
        assertTrue(
                FreeTimePlanGate.eligibleForFoodFallback("obtain_items"),
                "a batch food row must reach the fallback, not be refused outright");
    }

    @Test
    void unrelatedToolsAreNot() {
        assertFalse(FreeTimePlanGate.eligibleForFoodFallback("mine_blocks"));
        assertFalse(FreeTimePlanGate.eligibleForFoodFallback("craft_item"));
    }
}
