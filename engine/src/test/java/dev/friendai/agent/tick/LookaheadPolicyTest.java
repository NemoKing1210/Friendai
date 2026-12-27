package dev.friendai.agent.tick;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import dev.friendai.agent.autonomy.Executor;
import dev.friendai.agent.autonomy.NeedKind;
import dev.friendai.agent.turn.AgentSettings.Initiative;
import java.util.List;
import org.junit.jupiter.api.Test;

class LookaheadPolicyTest {
    private static LookaheadPolicy.Gate gate() {
        return new LookaheadPolicy.Gate(Initiative.ASSISTIVE, true, false, false, false, false, false, false);
    }

    private static LookaheadPolicy.GoalCandidate goal() {
        return new LookaheadPolicy.GoalCandidate(4, 11, 2, true, List.of("2 logs"), true);
    }

    private static LookaheadPolicy.ShiftCandidate shift(boolean running) {
        return new LookaheadPolicy.ShiftCandidate(
                running ? 7 : 0,
                running ? 12 : 0,
                NeedKind.UNLOAD,
                Executor.REFLEX,
                false,
                running,
                true,
                running ? 1 : -1,
                !running,
                !running ? 5_000L : -1L,
                true,
                true,
                true);
    }

    private static LookaheadPolicy.Facts facts(
            LookaheadPolicy.Gate gate,
            LookaheadPolicy.GoalCandidate goal,
            LookaheadPolicy.ShiftCandidate shift,
            LookaheadPolicy.TeamCandidate team) {
        return new LookaheadPolicy.Facts(gate, goal, shift, team);
    }

    @Test
    void aNearEndGoalPreparesItsNextStageFirst() {
        var subject = LookaheadPolicy.decide(
                facts(gate(), goal(), shift(true), new LookaheadPolicy.TeamCandidate(true, true)));
        var stage = assertInstanceOf(LookaheadPolicy.GoalStage.class, subject);
        assertInstanceOf(LookaheadPolicy.GoalStage.class, subject);
        org.junit.jupiter.api.Assertions.assertEquals(4, stage.goalId());
        org.junit.jupiter.api.Assertions.assertEquals(11, stage.planId());
        org.junit.jupiter.api.Assertions.assertEquals(List.of("2 logs"), stage.unmet());
    }

    @Test
    void aShiftTailPreparesWhenNoGoalNeedsWork() {
        assertInstanceOf(
                LookaheadPolicy.ShiftNext.class, LookaheadPolicy.decide(facts(gate(), null, shift(true), null)));
        var idle = LookaheadPolicy.decide(facts(gate(), null, shift(false), null));
        var next = assertInstanceOf(LookaheadPolicy.ShiftNext.class, idle);
        org.junit.jupiter.api.Assertions.assertFalse(next.running());
    }

    @Test
    void aTeamWaveIsReportedLast() {
        assertInstanceOf(
                LookaheadPolicy.TeamWave.class,
                LookaheadPolicy.decide(facts(gate(), null, null, new LookaheadPolicy.TeamCandidate(true, true))));
    }

    @Test
    void onlyTheTailTriggersPreparation() {
        var early = new LookaheadPolicy.GoalCandidate(4, 11, 3, true, List.of("2 logs"), true);
        assertInstanceOf(LookaheadPolicy.None.class, LookaheadPolicy.decide(facts(gate(), early, null, null)));
        var noLivePlan = new LookaheadPolicy.GoalCandidate(4, 11, 1, false, List.of("2 logs"), true);
        assertInstanceOf(LookaheadPolicy.None.class, LookaheadPolicy.decide(facts(gate(), noLivePlan, null, null)));
    }

    @Test
    void everyGeneralGateStopsPreparation() {
        LookaheadPolicy.GoalCandidate goal = goal();
        assertInstanceOf(
                LookaheadPolicy.None.class,
                LookaheadPolicy.decide(facts(
                        new LookaheadPolicy.Gate(Initiative.PASSIVE, true, false, false, false, false, false, false),
                        goal,
                        null,
                        null)));
        assertInstanceOf(
                LookaheadPolicy.None.class,
                LookaheadPolicy.decide(facts(
                        new LookaheadPolicy.Gate(Initiative.ASSISTIVE, false, false, false, false, false, false, false),
                        goal,
                        null,
                        null)));
        assertInstanceOf(
                LookaheadPolicy.None.class,
                LookaheadPolicy.decide(facts(
                        new LookaheadPolicy.Gate(Initiative.ASSISTIVE, true, false, true, false, false, false, false),
                        goal,
                        null,
                        null)));
        assertInstanceOf(
                LookaheadPolicy.None.class,
                LookaheadPolicy.decide(facts(
                        new LookaheadPolicy.Gate(Initiative.ASSISTIVE, true, false, false, true, false, false, false),
                        goal,
                        null,
                        null)));
        assertInstanceOf(
                LookaheadPolicy.None.class,
                LookaheadPolicy.decide(facts(
                        new LookaheadPolicy.Gate(Initiative.ASSISTIVE, true, false, false, false, true, false, false),
                        goal,
                        null,
                        null)));
        assertInstanceOf(
                LookaheadPolicy.None.class,
                LookaheadPolicy.decide(facts(
                        new LookaheadPolicy.Gate(Initiative.ASSISTIVE, true, false, false, false, false, true, false),
                        goal,
                        null,
                        null)));
        assertInstanceOf(
                LookaheadPolicy.None.class,
                LookaheadPolicy.decide(facts(
                        new LookaheadPolicy.Gate(Initiative.ASSISTIVE, true, false, false, false, false, false, true),
                        goal,
                        null,
                        null)));
    }

    @Test
    void offlineWorkIsAllowedOnlyWhenTheSettingsAllowIt() {
        var allowed = new LookaheadPolicy.Gate(Initiative.ASSISTIVE, false, true, false, false, false, false, false);
        assertInstanceOf(LookaheadPolicy.GoalStage.class, LookaheadPolicy.decide(facts(allowed, goal(), null, null)));
        var denied = new LookaheadPolicy.Gate(Initiative.ASSISTIVE, false, false, false, false, false, false, false);
        assertInstanceOf(LookaheadPolicy.None.class, LookaheadPolicy.decide(facts(denied, goal(), null, null)));
    }

    @Test
    void aSpentBudgetOrOwnerWishBlocksTheShiftCandidate() {
        var spent = new LookaheadPolicy.ShiftCandidate(
                7, 12, NeedKind.UNLOAD, Executor.REFLEX, false, true, true, 1, false, -1, true, false, true);
        assertInstanceOf(LookaheadPolicy.None.class, LookaheadPolicy.decide(facts(gate(), null, spent, null)));
        var wish = new LookaheadPolicy.ShiftCandidate(
                7, 12, NeedKind.UNLOAD, Executor.REFLEX, true, true, true, 1, false, -1, true, true, true);
        assertInstanceOf(LookaheadPolicy.None.class, LookaheadPolicy.decide(facts(gate(), null, wish, null)));
        var quiet = new LookaheadPolicy.ShiftCandidate(
                7, 12, NeedKind.UNLOAD, Executor.REFLEX, false, true, true, 1, false, -1, true, true, false);
        assertInstanceOf(LookaheadPolicy.None.class, LookaheadPolicy.decide(facts(gate(), null, quiet, null)));
    }

    @Test
    void anIdleSpellOutsideItsLeadOrWithoutATemplateDoesNotPrepare() {
        var early = new LookaheadPolicy.ShiftCandidate(
                0, 0, NeedKind.UNLOAD, Executor.REFLEX, false, false, true, -1, true, 60_000L, true, true, true);
        assertInstanceOf(LookaheadPolicy.None.class, LookaheadPolicy.decide(facts(gate(), null, early, null)));
        var noTemplate = new LookaheadPolicy.ShiftCandidate(
                0, 0, NeedKind.UNLOAD, Executor.REFLEX, false, false, true, -1, true, 1_000L, false, true, true);
        assertInstanceOf(LookaheadPolicy.None.class, LookaheadPolicy.decide(facts(gate(), null, noTemplate, null)));
        var due = new LookaheadPolicy.ShiftCandidate(
                0, 0, NeedKind.UNLOAD, Executor.REFLEX, false, false, true, -1, true, 1_000L, true, true, true);
        assertInstanceOf(LookaheadPolicy.ShiftNext.class, LookaheadPolicy.decide(facts(gate(), null, due, null)));
    }

    @Test
    void teamWaveNeedsBudget() {
        assertInstanceOf(
                LookaheadPolicy.None.class,
                LookaheadPolicy.decide(facts(gate(), null, null, new LookaheadPolicy.TeamCandidate(true, false))));
    }
}
