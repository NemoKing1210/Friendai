package dev.friendai.features.construction.board;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class BuildSiteBoardStateTest {
    @Test
    void pauseAndResumeToggleTheState() {
        BuildSiteBoardState idle = BuildSiteBoardState.idle();
        var paused = idle.pause();
        assertEquals(BuildSiteBoardState.Action.PAUSED, paused.action());
        assertTrue(paused.state().paused());

        var resumed = paused.state().resume();
        assertEquals(BuildSiteBoardState.Action.RESUMED, resumed.action());
        assertFalse(resumed.state().paused());
        assertEquals(
                BuildSiteBoardState.Action.NO_CHANGE, resumed.state().resume().action());
    }

    @Test
    void cancelNeedsASecondClickInsideTheBoundedWindow() {
        BuildSiteBoardState idle = BuildSiteBoardState.idle();
        var armed = idle.requestCancel(100);
        assertEquals(BuildSiteBoardState.Action.CANCEL_ARMED, armed.action());
        assertTrue(armed.state().cancelArmed(100));
        assertTrue(armed.state().cancelArmed(100 + BuildSiteBoardState.CANCEL_CONFIRM_TICKS));

        var cancelled = armed.state().requestCancel(150);
        assertEquals(BuildSiteBoardState.Action.CANCELLED, cancelled.action());
        assertFalse(cancelled.state().paused());
        assertEquals(-1, cancelled.state().cancelArmedUntilTick());
    }

    @Test
    void anExpiredCancelStartsAFreshArmInsteadOfCancelling() {
        BuildSiteBoardState idle = BuildSiteBoardState.idle();
        var armed = idle.requestCancel(100).state();
        assertFalse(armed.cancelArmed(301));
        var expired = armed.requestCancel(301);
        assertEquals(BuildSiteBoardState.Action.CANCEL_ARMED, expired.action());
        assertEquals(
                301 + BuildSiteBoardState.CANCEL_CONFIRM_TICKS, expired.state().cancelArmedUntilTick());
    }

    @Test
    void pauseClearsAnArmedCancel() {
        var armed = BuildSiteBoardState.idle().requestCancel(10).state();
        var paused = armed.pause();
        assertEquals(BuildSiteBoardState.Action.PAUSED, paused.action());
        assertEquals(-1, paused.state().cancelArmedUntilTick());
        assertEquals(
                BuildSiteBoardState.Action.NO_CHANGE,
                armed.pause().state().pause().action());
    }
}
