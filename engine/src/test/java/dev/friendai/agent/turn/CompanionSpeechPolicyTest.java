package dev.friendai.agent.turn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.autonomy.NeedKind;
import dev.friendai.agent.autonomy.Shift;
import dev.friendai.agent.autonomy.ShiftRecord;
import dev.friendai.agent.autonomy.ShiftStopWhen;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CompanionSpeechPolicyTest {
    @Test
    void outcomeOnlyTurnStaysSilentButAnOwedReplyCanSpeak() {
        BrainEvent.SkillOutcome outcome = new BrainEvent.SkillOutcome(
                "shift:1", dev.friendai.foundation.teaching.TeachingContext.OutcomeKind.SHIFT_FAILURE, "failed");

        assertFalse(CompanionSpeechPolicy.maySpeak(List.of(outcome), false));
        assertTrue(CompanionSpeechPolicy.maySpeak(List.of(outcome), true));
        assertTrue(CompanionSpeechPolicy.maySpeak(List.of(new BrainEvent.IdleNudge()), false));
    }

    @Test
    void anIntermediatePlanStepIsQuietAndThePlanTerminalSpeaks() {
        BrainEvent step = new BrainEvent.TaskFinished(4, 9, 0, "mine_blocks", true, "mined 3", "", Optional.empty());
        BrainEvent direct = new BrainEvent.TaskFinished(5, 0, 0, "mine_blocks", true, "mined 3", "", Optional.empty());
        BrainEvent failedStep =
                new BrainEvent.TaskFinished(6, 9, 0, "mine_blocks", false, "blocked", "", Optional.empty());
        BrainEvent plan = new BrainEvent.PlanFinished(9, "shelter", true, "built");

        assertFalse(CompanionSpeechPolicy.maySpeak(List.of(step), false), "a plan step is not the outcome");
        assertTrue(CompanionSpeechPolicy.maySpeak(List.of(direct), false), "a direct task speaks once");
        assertFalse(CompanionSpeechPolicy.maySpeak(List.of(failedStep), false), "a routine failed step stays quiet");
        assertTrue(
                CompanionSpeechPolicy.maySpeak(
                        List.of(new BrainEvent.TaskFinished(7, 0, 0, "mine_blocks", false, "blocked", "")), false),
                "a direct failed outcome speaks once");
        assertFalse(
                CompanionSpeechPolicy.maySpeak(
                        List.of(new BrainEvent.PlanBlocked(9, "shelter", 7, "build", "missing", 1)), false),
                "an automatic repair turn stays quiet");
        assertTrue(CompanionSpeechPolicy.maySpeak(List.of(plan), false), "the plan's terminal result speaks");
        assertTrue(CompanionSpeechPolicy.maySpeak(List.of(step), true), "a player line always earns a reply");
    }

    @Test
    void quietCrewStillAnswersQuestionsAndReportsBlockers() {
        var complete = new BrainEvent.PlanFinished(9, "shelter", true, "built");
        var blocked = new BrainEvent.PlanBlocked(9, "shelter", 7, "build", "missing a door", 1);
        var smallTalk = new BrainEvent.SocialOpening(
                BrainEvent.SocialOpening.Urgency.ORDINARY, List.of(), "What should we build?", true);
        var urgent = new BrainEvent.SocialOpening(
                BrainEvent.SocialOpening.Urgency.HIGH, List.of("you died to a creeper"), "", false);

        assertFalse(CompanionSpeechPolicy.maySpeak(List.of(complete, smallTalk), false, false));
        assertTrue(CompanionSpeechPolicy.maySpeak(List.of(blocked), false, false));
        assertTrue(
                CompanionSpeechPolicy.maySpeak(
                        List.of(new BrainEvent.PlanFinished(9, "shelter", false, "blocked")), false, false),
                "a final failed outcome speaks");
        assertTrue(CompanionSpeechPolicy.maySpeak(List.of(urgent), false, false));
        assertTrue(CompanionSpeechPolicy.maySpeak(List.of(complete), true, false));
    }

    @Test
    void autonomyNoticesRespectQuietRoutineChatterButKeepImportantFailures() {
        var started = new BrainEvent.AutonomyNotice(BrainEvent.AutonomyNotice.Kind.FREE_TIME_STARTED, "", "");
        var done =
                new BrainEvent.AutonomyNotice(BrainEvent.AutonomyNotice.Kind.ROUTINE_DONE, "morning", "mined 2 logs");
        var refused = new BrainEvent.AutonomyNotice(
                BrainEvent.AutonomyNotice.Kind.WISH_REFUSED, "build", "planner timed out");
        var failed = new BrainEvent.AutonomyNotice(BrainEvent.AutonomyNotice.Kind.ROUTINE_FAILED, "morning", "blocked");
        var away = new BrainEvent.AwayReport(List.of("routine \"morning\" failed"));
        var team = new BrainEvent.TeamNotice(BrainEvent.TeamNotice.Kind.CREW_ORDER_STARTED, "tree felling", "");

        assertTrue(CompanionSpeechPolicy.maySpeak(List.of(started), false, true));
        assertFalse(CompanionSpeechPolicy.maySpeak(List.of(done), false, false), "routine done stays quiet");
        assertTrue(CompanionSpeechPolicy.maySpeak(List.of(refused), false, false), "a refused wish still speaks");
        assertTrue(CompanionSpeechPolicy.maySpeak(List.of(failed), false, false), "a failure still speaks");
        assertTrue(CompanionSpeechPolicy.maySpeak(List.of(away), false, false), "the return summary speaks");
        assertTrue(CompanionSpeechPolicy.maySpeak(List.of(team), false, false), "a crew order ack speaks");
        assertTrue(CompanionSpeechPolicy.needsModelTurn(started));
        assertTrue(CompanionSpeechPolicy.needsModelTurn(away));
        assertTrue(CompanionSpeechPolicy.needsModelTurn(team));
    }

    @Test
    void cancelledTaskKeepsItsTraceWithoutStartingAModelTurn() {
        BrainEvent event = new BrainEvent.TaskCancelled(3, "mine_blocks", "stopped");
        assertFalse(CompanionSpeechPolicy.needsModelTurn(event));
        BrainEvent failure = new BrainEvent.TaskFinished(3, "mine_blocks", false, "blocked");
        assertTrue(CompanionSpeechPolicy.needsModelTurn(failure));
    }

    @Test
    void authorityQuestionsUseACooldownAndDoNotReopenOnClockRollback() {
        BrainEvent.PlanBlocked blocker = new BrainEvent.PlanBlocked(8, "shelter", 2, "build", "missing materials", 3);

        assertFalse(CompanionSpeechPolicy.mayAskAuthorityQuestion(blocker, 1_000, 1));
        assertTrue(CompanionSpeechPolicy.mayAskAuthorityQuestion(
                blocker, 1 + CompanionSpeechPolicy.AUTHORITY_QUESTION_COOLDOWN_MILLIS, 1));
        assertFalse(CompanionSpeechPolicy.mayAskAuthorityQuestion(blocker, 0, 1));
    }

    @Test
    void authorityQuestionKeyNormalizesToolAndReason() {
        var first = new BrainEvent.PlanBlocked(1, "g", 2, " Mine_Blocks ", " Missing   Scaffold ", 3);
        var second = new BrainEvent.PlanBlocked(9, "other", 4, "mine_blocks", "missing scaffold", 1);
        assertEquals(
                CompanionSpeechPolicy.authorityQuestionKey(first), CompanionSpeechPolicy.authorityQuestionKey(second));
        assertNotEquals(
                CompanionSpeechPolicy.authorityQuestionKey(first),
                CompanionSpeechPolicy.authorityQuestionKey(
                        new BrainEvent.PlanBlocked(1, "g", 2, "mine_blocks", "other reason", 3)));
    }

    @Test
    void shiftEndReportIsOnlyForANewFailure() {
        Shift current = shift(2, NeedKind.GEAR);
        List<ShiftRecord> history = List.of(
                record(2, NeedKind.GEAR, false, "missing scaffold"),
                record(1, NeedKind.GEAR, false, "  MISSING   scaffold "));

        assertFalse(CompanionSpeechPolicy.shouldReportShiftFailure(
                current, "missing scaffold", ShiftStopWhen.DONE, history));
        assertTrue(
                CompanionSpeechPolicy.shouldReportShiftFailure(current, "no food nearby", ShiftStopWhen.DONE, history));
        assertFalse(CompanionSpeechPolicy.shouldReportShiftFailure(
                shift(3, NeedKind.FOOD), "missing scaffold", ShiftStopWhen.DONE, history));
        assertTrue(CompanionSpeechPolicy.shouldReportShiftFailure(
                current,
                "missing scaffold",
                ShiftStopWhen.DONE,
                List.of(record(2, NeedKind.GEAR, true, "missing scaffold"))));
        assertFalse(CompanionSpeechPolicy.shouldReportShiftFailure(
                shift(3, NeedKind.FOOD), "the owner came back", ShiftStopWhen.OWNER_BACK, history));
    }

    @Test
    void theSameBlockerOnAnotherTreeIsNotReportedAgain() {
        Shift current = shift(3, NeedKind.STOCK);
        List<ShiftRecord> history = List.of(record(
                2,
                NeedKind.STOCK,
                false,
                "no clear side to climb the spruce tree at -1 80 46: "
                        + "minecraft:dirt blocks the climb at -7 76 41 in 2 ticks"));

        assertFalse(CompanionSpeechPolicy.shouldReportShiftFailure(
                current,
                "no clear side to climb the spruce tree at -30 70 12: "
                        + "minecraft:dirt blocks the climb at -31 63 11 in 41 ticks",
                ShiftStopWhen.DONE,
                history));
        assertTrue(CompanionSpeechPolicy.shouldReportShiftFailure(
                current,
                "-5 84 31 needs a block at -5 79 31 that the blueprint does not provide in 3 ticks",
                ShiftStopWhen.DONE,
                history));
    }

    private static Shift shift(long id, NeedKind need) {
        return new Shift(id, "activity", List.of(), "", 10, 0, 100, false, need);
    }

    private static ShiftRecord record(long id, NeedKind need, boolean success, String summary) {
        return new ShiftRecord(id, "activity", need, success, summary, id);
    }
}
