package dev.friendai.agent.tick;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.turn.AgentSettings.Initiative;
import dev.friendai.agent.turn.BrainEvent;
import java.util.List;
import org.junit.jupiter.api.Test;

class GoalTickPolicyTest {
    private static final long NOW = 100_000;

    private static TickFacts ready() {
        return new TickFacts(true, true, true, false, false, NOW, NOW - 31_000, Initiative.ASSISTIVE, 30);
    }

    @Test
    void tickWhenAllConditionsHold() {
        assertTrue(GoalTickPolicy.shouldTick(ready()));
    }

    @Test
    void autonomousAlsoTicks() {
        TickFacts f = ready();
        assertTrue(GoalTickPolicy.shouldTick(new TickFacts(
                f.activeGoal(),
                f.queueIdleOrBlocked(),
                f.ownerOnline(),
                f.inCombatOrPaused(),
                f.turnInFlight(),
                f.nowMillis(),
                f.lastTickMillis(),
                Initiative.AUTONOMOUS,
                30)));
    }

    @Test
    void noTickWithoutAGoal() {
        TickFacts f = ready();
        assertFalse(GoalTickPolicy.shouldTick(
                new TickFacts(false, true, true, false, false, NOW, NOW - 31_000, Initiative.ASSISTIVE, 30)));
        assertTrue(GoalTickPolicy.shouldTick(f));
    }

    @Test
    void noTickWhilePassive() {
        assertFalse(GoalTickPolicy.shouldTick(
                new TickFacts(true, true, true, false, false, NOW, NOW - 31_000, Initiative.PASSIVE, 30)));
    }

    @Test
    void noTickWhileBusyOrInCombatOrTalking() {
        assertFalse(
                GoalTickPolicy.shouldTick(
                        new TickFacts(true, false, true, false, false, NOW, NOW - 31_000, Initiative.ASSISTIVE, 30)),
                "queue busy");
        assertFalse(
                GoalTickPolicy.shouldTick(
                        new TickFacts(true, true, true, true, false, NOW, NOW - 31_000, Initiative.ASSISTIVE, 30)),
                "combat, paused, asleep or on an expedition");
        assertFalse(
                GoalTickPolicy.shouldTick(
                        new TickFacts(true, true, true, false, true, NOW, NOW - 31_000, Initiative.ASSISTIVE, 30)),
                "turn in flight");
    }

    @Test
    void noTickWhenTheOwnerIsAway() {
        assertFalse(GoalTickPolicy.shouldTick(
                new TickFacts(true, true, false, false, false, NOW, NOW - 31_000, Initiative.ASSISTIVE, 30)));
    }

    @Test
    void noTickBeforeTheInterval() {
        assertFalse(GoalTickPolicy.shouldTick(
                new TickFacts(true, true, true, false, false, NOW, NOW - 29_999, Initiative.ASSISTIVE, 30)));
        assertTrue(GoalTickPolicy.shouldTick(
                new TickFacts(true, true, true, false, false, NOW, NOW - 30_000, Initiative.ASSISTIVE, 30)));
    }

    private static TickFacts noGoal(Initiative initiative, long idleMillis) {
        return new TickFacts(false, true, true, false, false, NOW, NOW - idleMillis, initiative, 30);
    }

    @Test
    void onlyAutonomousAsksWhatNextAndOnlyAfterALongWait() {
        assertTrue(GoalTickPolicy.shouldAskWhatNext(noGoal(Initiative.AUTONOMOUS, 120_000)));
        assertFalse(GoalTickPolicy.shouldAskWhatNext(noGoal(Initiative.AUTONOMOUS, 119_999)), "four intervals first");
        assertFalse(GoalTickPolicy.shouldAskWhatNext(noGoal(Initiative.ASSISTIVE, 600_000)));
        assertFalse(GoalTickPolicy.shouldAskWhatNext(noGoal(Initiative.PASSIVE, 600_000)));
    }

    @Test
    void autonomousDoesNotAskWhenFreeTimeOwnsTheIdleSpell() {
        TickFacts idle = noGoal(Initiative.AUTONOMOUS, 120_000);
        assertTrue(GoalTickPolicy.shouldAskWhatNext(idle, false));
        assertFalse(
                GoalTickPolicy.shouldAskWhatNext(idle, true),
                "free time starts its own agenda instead of interrupting the owner");
    }

    @Test
    void passiveAutonomyNeverPostsGoalTicksOrQuestions() {
        TickFacts withGoal = new TickFacts(true, true, true, false, false, NOW, 0, Initiative.PASSIVE, 30);
        assertFalse(GoalTickPolicy.shouldTick(withGoal));
        assertFalse(GoalTickPolicy.shouldAskWhatNext(noGoal(Initiative.PASSIVE, 10_000_000)));
    }

    @Test
    void askingNeedsAFreeIdleOwnerPresentCompanion() {
        assertFalse(
                GoalTickPolicy.shouldAskWhatNext(
                        new TickFacts(true, true, true, false, false, NOW, 0, Initiative.AUTONOMOUS, 30)),
                "a goal exists");
        assertFalse(
                GoalTickPolicy.shouldAskWhatNext(
                        new TickFacts(false, false, true, false, false, NOW, 0, Initiative.AUTONOMOUS, 30)),
                "queue busy");
        assertFalse(
                GoalTickPolicy.shouldAskWhatNext(
                        new TickFacts(false, true, false, false, false, NOW, 0, Initiative.AUTONOMOUS, 30)),
                "owner away");
        assertFalse(
                GoalTickPolicy.shouldAskWhatNext(
                        new TickFacts(false, true, true, true, false, NOW, 0, Initiative.AUTONOMOUS, 30)),
                "in combat");
        assertFalse(
                GoalTickPolicy.shouldAskWhatNext(
                        new TickFacts(false, true, true, false, true, NOW, 0, Initiative.AUTONOMOUS, 30)),
                "already talking");
    }

    @Test
    void idleNudgeIsAQuestionNotAnOrder() {
        String line = new BrainEvent.IdleNudge().toPromptLine();
        assertTrue(line.contains("ask your owner one short question"), line);
        assertTrue(line.contains("do not start any work without an answer"), line);
    }

    @Test
    void onlyTheBodyHoldingTheLinkedPlanDrivesTheGoal() {
        assertTrue(GoalTickPolicy.drivesGoal(false, 7, true), "the body holding the goal's plan drives it");
        assertFalse(GoalTickPolicy.drivesGoal(true, 7, false), "the primary body leaves a sibling's plan alone");
        assertFalse(GoalTickPolicy.drivesGoal(false, 7, false), "a body without the plan does not drive it");
        assertTrue(GoalTickPolicy.drivesGoal(true, 0, false), "an unlinked goal is driven by the primary body");
        assertFalse(GoalTickPolicy.drivesGoal(false, 0, false), "a sibling does not plan an unlinked goal");
    }

    @Test
    void eventLineNamesBlockedTeamWorkAndTheCheckTool() {
        String line = new BrainEvent.GoalTick(
                        "craft a stone axe", List.of(), List.of("Jadevale: 0/1 minecraft:stone_axe blocked — no axe"))
                .toPromptLine();
        assertTrue(line.contains("Jadevale"), line);
        assertTrue(line.contains("minecraft:stone_axe"), line);
        assertTrue(line.contains("team_status"), line);
        assertTrue(line.contains("nothing is running for it now"), line);
    }

    @Test
    void possessionCheckFindsPossessesCriteriaIncludingNestedGuards() {
        assertTrue(GoalTickPolicy.checksOwnerPossession(
                goalWith(new dev.friendai.execution.queue.Guard.Possesses("minecraft:stone_axe", 1))));
        assertTrue(GoalTickPolicy.checksOwnerPossession(goalWith(new dev.friendai.execution.queue.Guard.AllOf(List.of(
                new dev.friendai.execution.queue.Guard.HasItem("minecraft:stick", 2),
                new dev.friendai.execution.queue.Guard.Not(
                        new dev.friendai.execution.queue.Guard.Possesses("minecraft:stone_axe", 1)))))));
        assertFalse(GoalTickPolicy.checksOwnerPossession(
                goalWith(new dev.friendai.execution.queue.Guard.HasItem("minecraft:stick", 2))));
        assertFalse(GoalTickPolicy.checksOwnerPossession(null));
    }

    private static dev.friendai.agent.goal.Goal goalWith(dev.friendai.execution.queue.Guard guard) {
        return new dev.friendai.agent.goal.Goal(
                1,
                "craft a stone axe",
                List.of(new dev.friendai.agent.goal.Criterion(
                        "the owner has a stone axe", java.util.Optional.of(guard))),
                dev.friendai.agent.goal.GoalStatus.ACTIVE,
                0,
                0,
                List.of(),
                0,
                false);
    }

    @Test
    void eventLineHasGoalAndUnmetCriteria() {
        String closing = " Pick it up, or tell your owner in one plain sentence what you need from them."
                + " If you already told them, reply exactly [silent].";
        assertEquals(
                "[event] your goal \"iron armor\" is still open; not yet done: 12 ingots; full set worn;"
                        + " nothing is running for it now." + closing,
                new BrainEvent.GoalTick("iron armor", List.of("12 ingots", "full set worn")).toPromptLine());
        assertEquals(
                "[event] your goal \"iron armor\" is still open; nothing is confirmed missing, check whether it is"
                        + " done; nothing is running for it now." + closing,
                new BrainEvent.GoalTick("iron armor", List.of()).toPromptLine());
    }
}
