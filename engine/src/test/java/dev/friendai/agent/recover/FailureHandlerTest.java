package dev.friendai.agent.recover;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.goal.Criterion;
import dev.friendai.agent.goal.GoalBoard;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.agent.verify.LoopMetrics;
import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.GuardFacts;
import dev.friendai.foundation.companion.CompanionId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class FailureHandlerTest {
    private static final String MISSING = "missing materials: 3 × minecraft:iron_ingot";
    private final LoopMetrics metrics = new LoopMetrics();
    private final FailureHandler handler = new FailureHandler(new RecoveryAdvisor(), metrics);

    private static GuardFacts logs(int count) {
        return new GuardFacts() {
            @Override
            public int countItems(String id) {
                return count;
            }

            @Override
            public int emptySlots() {
                return 5;
            }

            @Override
            public float healthFraction() {
                return 1f;
            }

            @Override
            public int ownerDistance() {
                return 0;
            }

            @Override
            public int countBlocks(String id, int radius) {
                return 0;
            }

            @Override
            public String dimension() {
                return "minecraft:overworld";
            }
        };
    }

    private static GoalBoard boardWithPlan(int maxReplans, long plan) {
        GoalBoard board = new GoalBoard(3, maxReplans);
        long id = board.set("armor", List.of(), false, 1).value().id();
        board.linkPlan(id, plan);
        return board;
    }

    @Test
    void failureCarriesFactsAndDiagnosis() {
        GoalBoard board = boardWithPlan(3, 7);
        String extra = handler.onFailure(board, 7, "build_structure", MISSING, "facts: -3 minecraft:cobblestone");
        assertTrue(extra.contains("facts: -3 minecraft:cobblestone"), extra);
        assertTrue(
                extra.contains(
                        "diagnosis: MISSING_ITEM missing 3 minecraft:iron_ingot; try: obtain_item minecraft:iron_ingot"),
                extra);
        assertFalse(extra.contains("replan budget spent"), extra);
    }

    @Test
    void aSuccessRetiresTheAdviceSoTheSameRemedyIsOfferedAgain() {
        GoalBoard board = new GoalBoard(3, 3);
        long id = board.set(
                        "armor",
                        List.of(new Criterion("3 iron", Optional.of(new Guard.HasItem("minecraft:iron_ingot", 3)))),
                        false,
                        1)
                .value()
                .id();
        board.linkPlan(id, 7);
        handler.onFailure(board, 7, "build_structure", MISSING, "");

        String extra = handler.onSuccess(board, 7, "", logs(3));
        assertTrue(extra.contains("all criteria confirmed"), extra);

        // The remedy worked once; a later identical failure must be able to suggest it again.
        String again = handler.onFailure(board, 7, "build_structure", MISSING, "");
        assertTrue(again.contains("try: obtain_item"), again);
    }

    @Test
    void repeatedFailureDoesNotRepeatTheSameRemedyAndAddsLessons() {
        GoalBoard board = boardWithPlan(3, 7);
        handler.onFailure(board, 7, "build_structure", MISSING, "");
        String second = handler.onFailure(board, 7, "build_structure", MISSING, "");
        assertFalse(second.contains("try: obtain_item minecraft:iron_ingot"), second);
        assertTrue(second.contains("ask the player for help"), second);
        List<String> lessons = board.primary().orElseThrow().lessons();
        assertTrue(lessons.contains("missing 3 minecraft:iron_ingot"), lessons.toString());
        assertTrue(lessons.contains("tried: obtain_item minecraft:iron_ingot"), lessons.toString());
        assertEquals(2, lessons.size(), "a repeated failure adds each lesson once");
    }

    @Test
    void aRepeatedRemedyIncrementsTheLoopCounterOncePerRepeat() {
        GoalBoard board = boardWithPlan(3, 7);
        handler.onFailure(board, 7, "build_structure", MISSING, "");
        assertTrue(metrics.summary().contains("0 repeated remedies"), metrics.summary());

        handler.onFailure(board, 7, "build_structure", MISSING, "");
        assertTrue(metrics.summary().contains("1 repeated remedies"), metrics.summary());

        handler.onFailure(board, 7, "build_structure", MISSING, "");
        assertTrue(metrics.summary().contains("2 repeated remedies"), "each repeat counts: " + metrics.summary());
    }

    @Test
    void aBuildRemedyStoredAsALessonIsCountedWhenOfferedAgain() {
        GoalBoard board = boardWithPlan(3, 7);
        String place = "4 65 -7 is inside the house place \"home\" (r=8)";
        String first = handler.onFailure(board, 7, "build_structure", place, "");
        assertTrue(first.contains("try: build outside home"), first);
        assertTrue(metrics.summary().contains("0 repeated remedies"), metrics.summary());

        String second = handler.onFailure(board, 7, "build_structure", place, "");
        assertFalse(second.contains("try: build outside home"), "the same build is not offered twice: " + second);
        assertTrue(second.contains("ask the player for help"), second);
        assertTrue(metrics.summary().contains("1 repeated remedies"), metrics.summary());
    }

    @Test
    void budgetSpentBlocksTheGoalAndAsksThePlayer() {
        GoalBoard board = boardWithPlan(1, 7);
        String first = handler.onFailure(board, 7, "go_to", "can't reach 1 2 3", "");
        assertFalse(first.contains(FailureHandler.BUDGET_SPENT), first);
        String second = handler.onFailure(board, 7, "go_to", "can't reach 1 2 3", "");
        assertTrue(second.contains(FailureHandler.BUDGET_SPENT), second);
        assertTrue(
                second.contains("blocker: target not reachable (can't reach 1 2 3)"),
                "the exhausted budget names the blocker and the place: " + second);
        assertEquals(GoalStatus.BLOCKED, board.primary().orElseThrow().status());

        String third = handler.onFailure(board, 7, "go_to", "can't reach 4 5 6", "");
        assertTrue(third.contains(FailureHandler.BUDGET_SPENT), "a blocked goal never replans again: " + third);
        assertTrue(third.contains("blocker: target not reachable"), "a blocked goal still names its blocker: " + third);
        assertEquals(
                1,
                board.primary().orElseThrow().lessons().size(),
                "a blocked goal learns nothing new and its unproven remedy is not recorded: "
                        + board.primary().orElseThrow().lessons());
    }

    @Test
    void eachFailedPlanChargesOneReplanEvenAfterTheGoalIsReleased() {
        GoalBoard board = boardWithPlan(3, 7);
        long id = board.primary().orElseThrow().id();
        handler.onTerminal(board, 7, "go_to", TaskDisposition.FAILED, "can't reach 1 2 3", "");
        assertEquals(1, board.primary().orElseThrow().replans(), "the failed attempt charges the goal once");

        board.releasePlan(7);
        board.linkPlan(id, 8);
        handler.onTerminal(board, 8, "go_to", TaskDisposition.FAILED, "can't reach 4 5 6", "");

        assertEquals(2, board.primary().orElseThrow().replans(), "the next failed plan charges exactly one more");
        assertEquals(8, board.primary().orElseThrow().planId(), "the goal follows its new plan");
    }

    @Test
    void directTaskFailureHasNoBudgetAndNeverTouchesTheBoard() {
        GoalBoard board = boardWithPlan(0, 7);
        String extra = handler.onFailure(board, 0, "go_to", "can't reach 1 2 3", "");
        assertTrue(extra.contains("diagnosis: UNREACHABLE"), extra);
        assertEquals(GoalStatus.ACTIVE, board.primary().orElseThrow().status());
    }

    @Test
    void aStopOrCancelIsNotAFailureAndSpendsNothing() {
        GoalBoard board = boardWithPlan(1, 7);
        for (String text : new String[] {"stopped by request", "cancelled by the LLM", "Cancelled", "stopped"}) {
            assertTrue(FailureHandler.isCancellation(text), text);
            assertEquals(
                    "facts: -1 minecraft:stick",
                    handler.onFailure(board, 7, "plan", text, "facts: -1 minecraft:stick"));
        }
        assertEquals(0, board.primary().orElseThrow().replans());
        assertTrue(board.primary().orElseThrow().lessons().isEmpty());
        assertEquals(GoalStatus.ACTIVE, board.primary().orElseThrow().status());
        assertFalse(FailureHandler.isCancellation("can't reach 1 2 3"));
        assertFalse(FailureHandler.isCancellation("the bridge collapsed and the stop sign fell"));
        assertFalse(FailureHandler.isCancellation(null));
    }

    @Test
    void typedCancellationNeverConsumesRepairBudgetRegardlessOfSummary() {
        GoalBoard board = boardWithPlan(1, 7);
        String extra = handler.onTerminal(
                board,
                7,
                "mine_blocks",
                TaskDisposition.CANCELLED,
                "owner cleared the queue",
                "facts: +2 minecraft:oak_log");

        assertEquals("facts: +2 minecraft:oak_log", extra);
        assertEquals(0, board.primary().orElseThrow().replans());
        assertEquals(GoalStatus.ACTIVE, board.primary().orElseThrow().status());
    }

    @Test
    void unknownFailureAddsNoDiagnosisAndNoLesson() {
        GoalBoard board = boardWithPlan(3, 7);
        String extra = handler.onFailure(board, 7, "stay", "gremlins", "");
        assertEquals("", extra);
        assertTrue(board.primary().orElseThrow().lessons().isEmpty());
    }

    @Test
    void successListsUnmetCriteriaOrConfirmsAll() {
        GoalBoard board = new GoalBoard(3, 3);
        long id = board.set(
                        "wood",
                        List.of(new Criterion("12 logs", Optional.of(new Guard.HasItem("minecraft:oak_log", 12)))),
                        false,
                        1)
                .value()
                .id();
        board.linkPlan(id, 9);
        assertEquals(
                "facts: +5 minecraft:oak_log; unmet: 12 logs",
                handler.onSuccess(board, 9, "facts: +5 minecraft:oak_log", logs(5)));
        assertEquals("all criteria confirmed: call finish_goal", handler.onSuccess(board, 9, "", logs(12)));
    }

    @Test
    void successWithoutALinkedGoalOnlyEchoesFacts() {
        GoalBoard board = new GoalBoard(3, 3);
        assertEquals("facts: +1 minecraft:stick", handler.onSuccess(board, 4, "facts: +1 minecraft:stick", logs(0)));
    }

    @Test
    void anOfferedRemedyIsNotTriedUntilAFailureProvesItRan() {
        GoalBoard board = boardWithPlan(3, 7);

        String first = handler.onFailure(board, 7, "build_structure", MISSING, "");
        assertTrue(first.contains("try: obtain_item minecraft:iron_ingot"), first);
        assertTrue(
                board.primary().orElseThrow().lessons().stream().noneMatch(l -> l.startsWith("tried: ")),
                "an unexecuted recommendation is not recorded as tried: "
                        + board.primary().orElseThrow().lessons());

        // The same failure again: now the advice is proven spent and may not be offered again.
        String second = handler.onFailure(board, 7, "build_structure", MISSING, "");
        assertFalse(second.contains("try: obtain_item minecraft:iron_ingot"), second);
        assertTrue(second.contains("ask the player for help"), second);
        assertTrue(
                board.primary().orElseThrow().lessons().contains("tried: obtain_item minecraft:iron_ingot"),
                board.primary().orElseThrow().lessons().toString());
    }

    @Test
    void aChangedPrerequisiteMakesAProvenRemedyUsefulAgain() {
        GoalBoard board = boardWithPlan(3, 7);

        handler.onFailure(board, 7, "go_to", "can't reach 1 2 3", "");
        handler.onFailure(board, 7, "go_to", "can't reach 1 2 3", "");
        String third = handler.onFailure(board, 7, "go_to", "can't reach 1 2 3", "");
        assertFalse(third.contains("try:"), "the same failure no longer offers the tried remedy: " + third);

        // The tool that failed changed: the same remedy now applies to a genuinely different situation.
        String elsewhere = handler.onFailure(board, 7, "excavate", "can't reach 9 9 9", "");
        assertTrue(
                elsewhere.contains("try: go_to a closer open spot first"),
                "a different situation may offer the remedy again: " + elsewhere);
    }

    @Test
    void aFailureAboutAnotherCauseLeavesTheAdviceUnspent() {
        GoalBoard board = boardWithPlan(3, 7);

        handler.onFailure(board, 7, "build_structure", MISSING, "");
        // A different cause, so the missing-material remedy was never proven to fail.
        String unrelated =
                handler.onFailure(board, 7, "build_structure", "4 65 -7 is inside the house place \"home\"", "");
        assertTrue(unrelated.contains("try: build outside home"), unrelated);

        String back = handler.onFailure(board, 7, "build_structure", MISSING, "");
        assertTrue(
                back.contains("try: obtain_item minecraft:iron_ingot"),
                "the first remedy is still available because it was never proven: " + back);
    }

    @Test
    void aRepeatedRealFailureSpendsTheExistingBudgetAndMetricsOnce() {
        GoalBoard board = boardWithPlan(3, 7);

        handler.onFailure(board, 7, "go_to", "can't reach 1 2 3", "");
        assertTrue(metrics.summary().contains("0 repeated remedies"), metrics.summary());
        handler.onFailure(board, 7, "go_to", "can't reach 1 2 3", "");
        assertTrue(
                metrics.summary().contains("2 repeated remedies"),
                "the two remedies offered the first time are both withheld now: " + metrics.summary());
        assertFalse(
                handler.onFailure(board, 7, "go_to", "can't reach 1 2 3", "").contains("try: go_to"),
                "a proven remedy is never offered a third time for the same cause");
        assertEquals(
                3,
                board.primary().orElseThrow().lessons().size(),
                "the diagnosis and the two remedies proven by the repeated failure: "
                        + board.primary().orElseThrow().lessons());
    }

    @Test
    void adviceIsNotSpentWhenTheGoalAlreadyHadSpentItsBudget() {
        GoalBoard board = boardWithPlan(1, 7);
        handler.onFailure(board, 7, "go_to", "can't reach 1 2 3", "");
        List<String> afterFirst = board.primary().orElseThrow().lessons();

        String blocked = handler.onFailure(board, 7, "go_to", "can't reach 1 2 3", "");
        assertTrue(blocked.contains(FailureHandler.BUDGET_SPENT), blocked);
        assertEquals(
                afterFirst,
                board.primary().orElseThrow().lessons(),
                "a blocked goal learns nothing new and the remedy stays unproven");
    }

    @Test
    void twoSiblingsWithTheSamePlanIdChargeOnlyTheirOwnGoal() {
        CompanionId a = CompanionId.create();
        CompanionId b = CompanionId.create();
        GoalBoard board = new GoalBoard(3, 5);
        // B is the primary (first on the board), so a scanner that picks the first goal with the matching plan id
        // would charge B; the failure comes from A and must charge A only.
        long goalB = board.set("B digs", List.of(), false, 1).value().id();
        long goalA = board.set("A digs", List.of(), true, 1).value().id();
        board.linkPlan(goalA, 3, List.of(), a);
        board.linkPlan(goalB, 3, List.of(), b);

        handler.onFailure(board, 3, a, "build_structure", MISSING, "");

        assertEquals(1, board.find(goalA).orElseThrow().replans(), "only A spent its replan");
        assertEquals(0, board.find(goalB).orElseThrow().replans(), "B's count is untouched");
        assertTrue(
                board.find(goalA).orElseThrow().lessons().contains("missing 3 minecraft:iron_ingot"),
                "A learned the lesson");
        assertTrue(board.find(goalB).orElseThrow().lessons().isEmpty(), "B learned nothing");
    }

    @Test
    void aLegacyGoalWithoutAnOwnerStillMatches() {
        GoalBoard board = boardWithPlan(3, 7);
        // The link was recorded before owners were kept, so it names none; the acting companion may still take it.
        handler.onFailure(board, 7, CompanionId.create(), "build_structure", MISSING, "");
        assertEquals(1, board.primary().orElseThrow().replans());
    }
}
