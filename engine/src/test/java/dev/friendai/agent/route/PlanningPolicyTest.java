package dev.friendai.agent.route;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.plan.PlanSubject;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlanningPolicyTest {
    private static final String ORDER = "qwrtp zxcvb";

    private final PlanningPolicy policy = new PlanningPolicy();

    private static PlanSignals signals(TurnMode mode, String text, boolean owner) {
        return new PlanSignals(mode, text, false, false, false, false, owner, false, 0L, "", 0L, List.of(), 0L);
    }

    private static PlanSignals troubled(long planId, boolean budgetSpent, boolean owner) {
        return new PlanSignals(
                TurnMode.RECOVERY,
                "",
                false,
                false,
                !budgetSpent,
                false,
                owner,
                budgetSpent,
                planId,
                "boom",
                0L,
                List.of(),
                0L);
    }

    private static PlanSignals goalTickWithoutQueuedWork(boolean unmet) {
        return new PlanSignals(
                TurnMode.EVENT, "", true, unmet, false, false, true, false, 0L, "", 3L, List.of("2 logs missing"), 0L);
    }

    private static PlanSignals freeTime(long shiftId) {
        return PlanSignals.freeTimeShift(shiftId);
    }

    @Test
    void plainPlayerMessagesAreNotPlannedAutomaticallyInAutoMode() {
        for (String text :
                List.of("build a house and bring iron", "make a plan to mine iron", "Построй дом и принеси железо")) {
            PlanningDecision decision = policy.beforeTurn(signals(TurnMode.ACTION, text, true));
            assertEquals(PlanNeed.NONE, decision.need(), text);
            assertEquals("no-plan-occasion", decision.reason(), text);
            assertNull(decision.subject(), text);
        }
    }

    @Test
    void aQueuedTroubledPlanIsReplannedFromTheTypedEvent() {
        PlanningDecision decision = policy.beforeTurn(troubled(7, false, true));
        assertEquals(PlanNeed.REQUIRED, decision.need());
        assertEquals(new PlanSubject.TroubledPlan(7, "boom"), decision.subject());
        assertEquals("plan-trouble", decision.reason());
        assertEquals(
                new PlanSubject.TroubledPlan(7, "boom"),
                policy.beforeTurn(troubled(7, false, false)).subject(),
                "a guest's troubled plan is still repaired as its own principal");
    }

    @Test
    void aSpentBudgetStopsReplanningAGoalAndATroubledPlan() {
        assertEquals(PlanNeed.NONE, policy.beforeTurn(troubled(7, true, true)).need());
        PlanSignals spentGoal =
                new PlanSignals(TurnMode.EVENT, "", true, true, false, false, true, true, 0L, "", 3L, List.of("x"), 0L);
        assertEquals(PlanNeed.NONE, policy.beforeTurn(spentGoal).need());
    }

    @Test
    void aGoalTickOnlyPlansWithUnmetCriteriaAndNoQueuedWork() {
        assertEquals(
                PlanNeed.NONE,
                policy.beforeTurn(goalTickWithoutQueuedWork(false)).need());
        assertEquals(
                new PlanSubject.ActiveGoal(3, List.of("2 logs missing")),
                policy.beforeTurn(goalTickWithoutQueuedWork(true)).subject());
        PlanSignals withQueued = new PlanSignals(
                TurnMode.EVENT, "", false, true, false, false, true, false, 0L, "", 3L, List.of("x"), 0L);
        assertEquals(PlanNeed.NONE, policy.beforeTurn(withQueued).need());
        PlanSignals guest = new PlanSignals(
                TurnMode.EVENT, "", true, true, false, false, false, false, 0L, "", 3L, List.of("x"), 0L);
        assertEquals(PlanNeed.NONE, policy.beforeTurn(guest).need());
    }

    @Test
    void aFreeTimeShiftPlansItsOwnWork() {
        assertEquals(
                new PlanSubject.FreeTimeShift(9), policy.beforeTurn(freeTime(9)).subject());
    }

    @Test
    void plannerOffNeverAsksAboutAnySubject() {
        for (PlanSignals s : List.of(
                signals(TurnMode.ACTION, ORDER, true),
                troubled(7, false, true),
                goalTickWithoutQueuedWork(true),
                freeTime(9))) {
            PlanningDecision decision = policy.beforeTurn(s, PlannerMode.OFF);
            assertEquals(PlanNeed.NONE, decision.need());
            assertEquals("planner-off", decision.reason());
            assertNull(decision.subject());
        }
    }

    @Test
    void plannerAlwaysForcesEveryNonBlankOwnerPlayerMessage() {
        PlanningDecision decision = policy.beforeTurn(signals(TurnMode.ACTION, ORDER, true), PlannerMode.ALWAYS);
        assertEquals(PlanNeed.REQUIRED, decision.need());
        assertEquals(new PlanSubject.OwnerOrder(ORDER), decision.subject());
        assertEquals("planner-always", decision.reason());

        PlanningDecision recovery = policy.beforeTurn(
                new PlanSignals(
                        TurnMode.RECOVERY,
                        ORDER,
                        false,
                        false,
                        true,
                        false,
                        true,
                        false,
                        7L,
                        "boom",
                        0L,
                        List.of(),
                        0L),
                PlannerMode.ALWAYS);
        assertEquals(new PlanSubject.OwnerOrder(ORDER), recovery.subject(), "an owner line wins over a failed plan");
    }

    @Test
    void plannerAlwaysLeavesGuestsBlankLinesEventsAndChatAlone() {
        assertEquals(
                PlanNeed.NONE,
                policy.beforeTurn(signals(TurnMode.ACTION, ORDER, false), PlannerMode.ALWAYS)
                        .need());
        assertEquals(
                PlanNeed.NONE,
                policy.beforeTurn(signals(TurnMode.ACTION, "  ", true), PlannerMode.ALWAYS)
                        .need());
        assertEquals(
                PlanNeed.NONE,
                policy.beforeTurn(signals(TurnMode.EVENT, ORDER, true), PlannerMode.ALWAYS)
                        .need());
        assertEquals(
                PlanNeed.NONE,
                policy.beforeTurn(signals(TurnMode.CHAT, ORDER, true), PlannerMode.ALWAYS)
                        .need());
    }

    @Test
    void plannerAlwaysLeavesATypedShiftAndGoalToTheirOwnSubjects() {
        assertEquals(
                new PlanSubject.FreeTimeShift(9),
                policy.beforeTurn(freeTime(9), PlannerMode.ALWAYS).subject());
        assertEquals(
                new PlanSubject.ActiveGoal(3, List.of("2 logs missing")),
                policy.beforeTurn(goalTickWithoutQueuedWork(true), PlannerMode.ALWAYS)
                        .subject());
    }

    @Test
    void chatNeverPlansWithoutATypedEvent() {
        PlanningDecision decision = policy.beforeTurn(signals(TurnMode.CHAT, ORDER, true));
        assertEquals(PlanNeed.NONE, decision.need());
        assertEquals("no-plan-occasion", decision.reason());
        assertNull(decision.subject());
    }

    @Test
    void plannerModeUnknownTextReadsAsAuto() {
        assertEquals(PlannerMode.AUTO, PlannerMode.parse("bogus"));
        assertEquals(PlannerMode.AUTO, PlannerMode.parse(null));
        assertEquals(PlannerMode.OFF, PlannerMode.parse(" OFF "));
        assertEquals(PlannerMode.ALWAYS, PlannerMode.parse("always"));
        assertTrue(PlannerMode.parse("own") == PlannerMode.AUTO || PlannerMode.parse("own") == null);
    }
}
