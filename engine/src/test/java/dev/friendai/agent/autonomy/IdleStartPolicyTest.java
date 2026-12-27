package dev.friendai.agent.autonomy;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.turn.AgentSettings.Initiative;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class IdleStartPolicyTest {
    private static final FreeTimeSettings S = FreeTimeSettings.DEFAULTS;
    private static final long NOW = 10_000_000;
    private static final long FIVE_MIN = 5 * 60_000;

    private static boolean start(
            FreeTime state,
            FreeTimeSettings s,
            Initiative ceiling,
            boolean goal,
            boolean idle,
            boolean combat,
            boolean online,
            long lastOwner,
            long lastEnd) {
        return IdleStartPolicy.shouldStart(state, s, ceiling, goal, idle, combat, online, NOW, lastOwner, lastEnd);
    }

    @Test
    void startsAfterIdleMinutes() {
        assertTrue(start(FreeTime.OFF, S, Initiative.ASSISTIVE, false, true, false, true, NOW - FIVE_MIN, 0));
    }

    @Test
    void notBeforeIdleMinutes() {
        assertFalse(start(FreeTime.OFF, S, Initiative.ASSISTIVE, false, true, false, true, NOW - FIVE_MIN + 1, 0));
    }

    @Test
    void notWhenAlreadyOn() {
        var on = new FreeTime(
                true, FreeTime.Origin.COMMAND, "", 0, null, false, 1, List.of(), List.of(), Map.of(), List.of());
        assertFalse(start(on, S, Initiative.ASSISTIVE, false, true, false, true, 0, 0));
    }

    @Test
    void notWhenIdleStartDisabled() {
        var noIdle = new FreeTimeSettings(true, false, 5, 60, true, 20, 6, 2, 10, true, true, List.of());
        assertFalse(start(FreeTime.OFF, noIdle, Initiative.ASSISTIVE, false, true, false, true, 0, 0));
        var disabled = new FreeTimeSettings(false, true, 5, 60, true, 20, 6, 2, 10, true, true, List.of());
        assertFalse(start(FreeTime.OFF, disabled, Initiative.ASSISTIVE, false, true, false, true, 0, 0));
    }

    @Test
    void notPassive() {
        assertFalse(start(FreeTime.OFF, S, Initiative.PASSIVE, false, true, false, true, 0, 0));
    }

    @Test
    void autonomousStartsAfterItsShorterIdleWait() {
        long twoMinutes = 2 * 60_000L;
        assertTrue(start(FreeTime.OFF, S, Initiative.AUTONOMOUS, false, true, false, true, NOW - twoMinutes, 0));
        assertFalse(start(FreeTime.OFF, S, Initiative.AUTONOMOUS, false, true, false, true, NOW - twoMinutes + 1, 0));
        assertFalse(
                start(FreeTime.OFF, S, Initiative.ASSISTIVE, false, true, false, true, NOW - twoMinutes, 0),
                "assistive keeps the configured idle wait");
    }

    @Test
    void notWithGoalOrWorkOrCombat() {
        assertFalse(start(FreeTime.OFF, S, Initiative.ASSISTIVE, true, true, false, true, 0, 0));
        assertFalse(start(FreeTime.OFF, S, Initiative.ASSISTIVE, false, false, false, true, 0, 0));
        assertFalse(start(FreeTime.OFF, S, Initiative.ASSISTIVE, false, true, true, true, 0, 0));
    }

    @Test
    void offlineNeedsPermission() {
        assertTrue(start(FreeTime.OFF, S, Initiative.ASSISTIVE, false, true, false, false, 0, 0));
        var noOffline = new FreeTimeSettings(true, true, 5, 60, false, 20, 6, 2, 10, true, true, List.of());
        assertFalse(start(FreeTime.OFF, noOffline, Initiative.ASSISTIVE, false, true, false, false, 0, 0));
    }

    @Test
    void restartNeedsFreshPeriodAfterEnd() {
        assertFalse(start(FreeTime.OFF, S, Initiative.ASSISTIVE, false, true, false, true, 0, NOW - 60_000));
        assertTrue(start(FreeTime.OFF, S, Initiative.ASSISTIVE, false, true, false, true, 0, NOW - FIVE_MIN));
    }
}
