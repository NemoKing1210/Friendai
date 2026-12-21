package dev.friendai.features.acquisition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SearchEscalationTest {
    @Test
    void aFailedLocalSweepEscalatesForAnOwnerWhenAllowed() {
        assertTrue(SearchEscalation.shouldEscalate(false, true, true, true, true));
        assertEquals("expedition", SearchEscalation.nextScope("local", true, true, true, true));
    }

    @Test
    void escalationNeedsAnOwnerAndTheServerSettings() {
        assertFalse(SearchEscalation.shouldEscalate(false, true, false, true, true), "a guest may not expedition");
        assertFalse(SearchEscalation.shouldEscalate(false, true, true, false, true), "expeditions disabled");
        assertFalse(SearchEscalation.shouldEscalate(false, true, true, true, false), "no chunk loading");
        // The scope stays exactly what it was when escalation is refused.
        assertEquals("local", SearchEscalation.nextScope("local", true, false, true, true));
    }

    @Test
    void aSearchThatNeverFailedDoesNotEscalate() {
        assertFalse(SearchEscalation.shouldEscalate(false, false, true, true, true));
        assertEquals("local", SearchEscalation.nextScope("local", false, true, true, true));
    }

    @Test
    void anAlreadyWidenedSearchStaysWidened() {
        assertFalse(SearchEscalation.shouldEscalate(true, true, true, true, true), "already on an expedition");
        assertEquals("expedition", SearchEscalation.nextScope("expedition", true, true, true, true));
    }

    @Test
    void aBlankScopeReadsAsLocal() {
        assertEquals("local", SearchEscalation.nextScope(null, false, true, true, true));
        assertEquals("expedition", SearchEscalation.nextScope(null, true, true, true, true));
    }
}
