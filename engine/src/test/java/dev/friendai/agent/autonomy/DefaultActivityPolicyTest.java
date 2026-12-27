package dev.friendai.agent.autonomy;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.turn.AgentSettings.Initiative;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DefaultActivityPolicyTest {
    private static final FreeTimeSettings S = FreeTimeSettings.DEFAULTS;
    private static final FreeTime ON = new FreeTime(
            true, FreeTime.Origin.COMMAND, "", 0, null, false, 1, List.of(), List.of(), Map.of(), List.of());
    private static final FreeTime ON_WITH_SHIFT = new FreeTime(
            true,
            FreeTime.Origin.COMMAND,
            "",
            0,
            new Shift(1, "make tools", List.of(), "", 7, 0, 1, false, NeedKind.STOCK),
            false,
            2,
            List.of(),
            List.of(),
            Map.of(),
            List.of());
    private static final FreeTimeSettings DISABLED =
            new FreeTimeSettings(false, true, 5, 60, true, 20, 6, 2, 10, true, true, List.of());

    private static boolean follow(
            FreeTime state, FreeTimeSettings s, Initiative ceiling, boolean ownerWork, boolean combat) {
        return follow(true, state, s, ceiling, ownerWork, combat);
    }

    private static boolean follow(
            boolean followModeOn,
            FreeTime state,
            FreeTimeSettings s,
            Initiative ceiling,
            boolean ownerWork,
            boolean combat) {
        return DefaultActivityPolicy.shouldFollow(state, s, ceiling, followModeOn, ownerWork, combat);
    }

    @Test
    void followModeOffNeverWalks() {
        assertFalse(follow(false, FreeTime.OFF, S, Initiative.ASSISTIVE, false, false));
        assertFalse(follow(false, ON, S, Initiative.ASSISTIVE, true, false));
        assertFalse(follow(false, ON_WITH_SHIFT, S, Initiative.ASSISTIVE, false, true));
        assertFalse(follow(false, ON, DISABLED, Initiative.PASSIVE, false, false));
    }

    @Test
    void freeTimeOffFollows() {
        assertTrue(follow(FreeTime.OFF, S, Initiative.ASSISTIVE, false, false));
    }

    @Test
    void disabledAutonomyFollows() {
        assertTrue(follow(ON, DISABLED, Initiative.ASSISTIVE, false, false));
    }

    @Test
    void passiveCeilingFollows() {
        assertTrue(follow(ON, S, Initiative.PASSIVE, false, false));
    }

    @Test
    void ownBusinessStandsStill() {
        assertFalse(follow(ON, S, Initiative.ASSISTIVE, false, false));
        assertFalse(follow(ON, S, Initiative.AUTONOMOUS, false, false));
    }

    @Test
    void aRunningShiftStillStands() {
        assertFalse(follow(ON_WITH_SHIFT, S, Initiative.ASSISTIVE, false, false));
    }

    @Test
    void ownerWorkQueuedFollows() {
        assertTrue(follow(ON, S, Initiative.ASSISTIVE, true, false));
    }

    @Test
    void combatFollows() {
        assertTrue(follow(ON, S, Initiative.ASSISTIVE, false, true));
    }
}
