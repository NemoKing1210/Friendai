package dev.friendai.features.mining.minecraft.mining;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** Exhaustion records carry the budget cause, target context, candidate count and broken blocks. */
class MiningExhaustionTest {
    @Test
    void an_empty_diagnostic_falls_back_to_the_budget_marker_and_keeps_counts() {
        Map<String, String> facts = MiningSession.exhaustionFacts(
                "friendai.mining.search_limit", "", "explore y=48 heading=1", 0, 2, 3, 127, 128, 3592, 12000, "blocks");

        assertEquals("friendai.mining.search_limit", facts.get("failure"));
        assertEquals("budget-blocks", facts.get("diagnostic"));
        assertEquals("blocks", facts.get("budget"));
        assertEquals("explore y=48 heading=1", facts.get("target"));
        assertEquals("0", facts.get("candidates"));
        assertEquals("2", facts.get("excludedTargets"));
        assertEquals("3", facts.get("excludedStances"));
        assertEquals("127", facts.get("broken"));
        assertEquals("128", facts.get("max_blocks"));
        assertEquals("3592", facts.get("ticks"));
        assertEquals("12000", facts.get("max_ticks"));
    }

    @Test
    void an_owned_diagnostic_is_not_replaced_by_the_budget_marker() {
        Map<String, String> facts = MiningSession.exhaustionFacts(
                "friendai.mining.search_limit", "refused-no_tool", "1 2 3", 1, 0, 0, 4, 8, 10, 20, "");

        assertEquals("refused-no_tool", facts.get("diagnostic"));
        assertFalse(facts.containsKey("budget"));
        assertEquals("1 2 3", facts.get("target"));
    }

    @Test
    void the_warning_names_the_budget_target_broken_count_and_ticks() {
        String warning = MiningSession.exhaustionWarning(
                "Nimbus",
                "friendai.mining.search_limit",
                "budget-ticks",
                "explore y=48 heading=1",
                0,
                127,
                128,
                3592,
                12000,
                "ticks");

        assertTrue(warning.contains("friendai.mining.search_limit"), warning);
        assertTrue(warning.contains("diagnostic=budget-ticks"), warning);
        assertTrue(warning.contains("target=explore y=48 heading=1"), warning);
        assertTrue(warning.contains("candidates=0"), warning);
        assertTrue(warning.contains("broken=127/128"), warning);
        assertTrue(warning.contains("ticks=3592/12000"), warning);
        assertTrue(warning.contains("budget=ticks"), warning);
    }
}
