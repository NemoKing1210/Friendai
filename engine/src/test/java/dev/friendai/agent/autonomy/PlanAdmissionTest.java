package dev.friendai.agent.autonomy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import dev.friendai.agent.turn.AgentSettings.Initiative;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PlanAdmissionTest {
    private static FreeTime on() {
        return new FreeTime(
                true, FreeTime.Origin.COMMAND, "", 0, null, false, 1, List.of(), List.of(), Map.of(), List.of());
    }

    /** The default autonomy settings with the three values the admission reads switched as asked. */
    private static FreeTimeSettings settings(boolean enabled, boolean offline) {
        return new FreeTimeSettings(enabled, true, 5, 60, offline, 20, 6, 2, 10, true, true, List.of());
    }

    private static PlanAdmission.Admission admit(
            boolean online, boolean offlineAllowed, boolean enabled, Initiative ceiling) {
        return PlanAdmission.admit(on(), settings(enabled, offlineAllowed), ceiling, online);
    }

    @Test
    void anUnchangedEligibleShiftIsAdmitted() {
        assertInstanceOf(PlanAdmission.Allowed.class, admit(true, false, true, Initiative.ASSISTIVE));
        assertInstanceOf(PlanAdmission.Allowed.class, admit(false, true, true, Initiative.ASSISTIVE));
    }

    @Test
    void disablingAutonomyRefusesTheAnswer() {
        assertEquals(
                PlanAdmission.Reason.DISABLED,
                assertInstanceOf(PlanAdmission.Refused.class, admit(true, true, false, Initiative.ASSISTIVE))
                        .reason());
        assertEquals(
                PlanAdmission.Reason.DISABLED,
                assertInstanceOf(PlanAdmission.Refused.class, admit(true, true, true, Initiative.PASSIVE))
                        .reason());
        assertEquals(
                PlanAdmission.Reason.DISABLED,
                assertInstanceOf(
                                PlanAdmission.Refused.class,
                                PlanAdmission.admit(on(), settings(false, true), Initiative.ASSISTIVE, true))
                        .reason());
    }

    @Test
    void anAnswerForFreeTimeThatIsAlreadyOffIsRefused() {
        assertEquals(
                PlanAdmission.Reason.DISABLED,
                assertInstanceOf(
                                PlanAdmission.Refused.class,
                                PlanAdmission.admit(
                                        FreeTime.OFF, FreeTimeSettings.DEFAULTS, Initiative.ASSISTIVE, true))
                        .reason());
    }

    @Test
    void theShiftWaitsWhileTheOwnerIsAwayWithoutOfflineWork() {
        assertEquals(
                PlanAdmission.Reason.OWNER_ABSENT,
                assertInstanceOf(PlanAdmission.Refused.class, admit(false, false, true, Initiative.ASSISTIVE))
                        .reason());
    }

    @Test
    void refusalReasonsCarryStableCodesAndSummaries() {
        assertEquals("disabled", PlanAdmission.Reason.DISABLED.code());
        assertEquals("owner-absent", PlanAdmission.Reason.OWNER_ABSENT.code());
        assertEquals(PlanAdmission.DISABLED_SUMMARY, PlanAdmission.Reason.DISABLED.summary());
        assertEquals(PlanAdmission.OWNER_ABSENT_SUMMARY, PlanAdmission.Reason.OWNER_ABSENT.summary());
    }
}
