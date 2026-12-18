package dev.friendai.client.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.protocol.debug.ActionDebugView;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ActionDebugStateTest {
    private static ActionDebugView viewWithId(int companionId) {
        return new ActionDebugView(List.of(new ActionDebugView.CompanionActivity(
                companionId,
                false,
                "",
                "",
                "mining",
                "",
                -1,
                0,
                "",
                "",
                "idle",
                0,
                "",
                "",
                0,
                0,
                List.of(),
                "",
                "",
                "",
                "",
                "",
                "",
                "",
                "")));
    }

    @BeforeEach
    void enableState() {
        ActionDebugState.reset();
        ActionDebugState.setEnabled(true);
    }

    @AfterEach
    void resetState() {
        ActionDebugState.useClockForTests(null);
        ActionDebugState.reset();
    }

    @Test
    void emptyViewClearsTheLastView() {
        ActionDebugState.onView(viewWithId(4));
        ActionDebugState.onView(ActionDebugView.empty());

        assertEquals(java.util.Optional.empty(), ActionDebugState.view());
    }

    @Test
    void disconnectResetClearsTheViewAndDisablesTheOverlay() {
        ActionDebugState.onView(viewWithId(4));
        ActionDebugState.reset();

        assertFalse(ActionDebugState.enabled());
        assertEquals(java.util.Optional.empty(), ActionDebugState.view());
    }

    @Test
    void overlayStartsOffAndResetSwitchesItOff() {
        ActionDebugState.reset();
        assertFalse(ActionDebugState.enabled());
        ActionDebugState.setEnabled(true);
        assertTrue(ActionDebugState.enabled());
        ActionDebugState.reset();
        assertFalse(ActionDebugState.enabled());
    }

    @Test
    void keepsTheLastViewAcrossAShortServerStall() {
        ActionDebugState.useClockForTests(() -> 0L);
        ActionDebugState.onView(viewWithId(7));

        ActionDebugState.useClockForTests(() -> 3_000L);
        assertTrue(ActionDebugState.view().isPresent());

        ActionDebugState.useClockForTests(() -> 5_001L);
        assertTrue(ActionDebugState.view().isEmpty());
    }

    @Test
    void reportsWaitingUntilTheFirstViewArrives() {
        assertTrue(ActionDebugState.awaitingView());

        ActionDebugState.onView(viewWithId(7));
        assertFalse(ActionDebugState.awaitingView());

        ActionDebugState.onView(ActionDebugView.empty());
        assertTrue(ActionDebugState.awaitingView());
    }

    @Test
    void aRejectedToggleIsVisibleToTheScreen() {
        ActionDebugState.setRequestFailed(true);
        assertTrue(ActionDebugState.requestFailed());

        ActionDebugState.setRequestFailed(false);
        assertFalse(ActionDebugState.requestFailed());
        ActionDebugState.setRequestFailed(true);
        ActionDebugState.reset();
        assertFalse(ActionDebugState.requestFailed());
    }
}
