package dev.friendai.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.friendai.foundation.companion.TurnPhase;
import org.junit.jupiter.api.Test;

/** Which wait the Control tab names, and which of them stay silent. */
final class ControlTabTurnPhaseTest {
    @Test
    void onlyTheTwoProviderWaitsEarnALine() {
        assertEquals("friendai.menu.turn_phase.planning", ControlTab.turnPhaseKey(TurnPhase.PLANNING));
        assertEquals("friendai.menu.turn_phase.waiting_reply", ControlTab.turnPhaseKey(TurnPhase.WAITING_REPLY));
        assertNull(ControlTab.turnPhaseKey(TurnPhase.IDLE), "an idle companion has no wait to name");
        assertNull(ControlTab.turnPhaseKey(TurnPhase.WORKING), "local work already shows as thinking");
    }
}
