package dev.friendai.features.knowledge.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SearchFailureTextTest {
    @Test
    void includesTheLegSummaryAndTheDebugReason() {
        String text = SearchFailureText.miningLeg(
                "minecraft:stone",
                "dug 3 blocks down to Y 62 without finding minecraft:stone",
                "why=no-route x3 cand=0 feet=solid head=air below=air");
        assertTrue(text.contains("minecraft:stone"), text);
        assertTrue(text.contains("dug 3 blocks down to Y 62"), text);
        assertTrue(text.contains("why=no-route x3"), text);
    }

    @Test
    void omitsBlankParts() {
        String text = SearchFailureText.miningLeg("minecraft:stone", " ", "");
        assertFalse(text.isBlank());
        assertFalse(text.contains("why="), text);
    }

    @Test
    void theWhyTokenKeepsTheRefusalAndDropsTheDebugCoordinates() {
        assertEquals(
                "why=walk-failed",
                SearchFailureText.whyToken(
                        "search iron_ore 0/1 phase=none why=walk-failed x2 cand=0 ex=0/1 feet=1,2,3"));
        assertEquals(
                "why=return-route-obstructed-1,2,3->1,3,3",
                SearchFailureText.whyToken("why=return-route-obstructed-1,2,3->1,3,3 x1"));
        assertEquals("", SearchFailureText.whyToken("no refusal here"));
        assertEquals("", SearchFailureText.whyToken(null));
    }
}
