package dev.friendai.agent.goal;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.companion.CompanionId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GoalRevisionTest {
    private static Goal goal(long planId, String text) {
        return new Goal(
                3,
                text,
                List.of(new Criterion("2 logs", java.util.Optional.empty())),
                GoalStatus.ACTIVE,
                planId,
                0,
                List.of(),
                10,
                false,
                0,
                "",
                List.of(),
                new CompanionId(UUID.fromString("00000000-0000-0000-0000-000000000009")));
    }

    @Test
    void theLivePlanLinkIsNotPartOfTheRevision() {
        assertTrue(GoalRevision.same(goal(7, "gather logs"), goal(0, "gather logs")));
    }

    @Test
    void changedWorkIsADifferentRevision() {
        assertFalse(GoalRevision.same(goal(7, "gather logs"), goal(0, "gather stone")));
        Goal blocked = goal(7, "gather logs").withStatus(GoalStatus.BLOCKED);
        assertFalse(GoalRevision.same(goal(7, "gather logs"), blocked));
    }

    @Test
    void aStageAdvanceAloneIsNotADifferentRevisionWhenTheStageIsIgnored() {
        Goal before = goal(7, "gather logs");
        Goal staged = before.withStage(
                new GoalStage("carry 4 logs", new dev.friendai.execution.queue.Guard.HasItem("minecraft:oak_log", 4)));
        Goal advanced = staged.withStage(
                new GoalStage("carry 8 logs", new dev.friendai.execution.queue.Guard.HasItem("minecraft:oak_log", 8)));

        assertFalse(GoalRevision.same(staged, advanced), "the full revision sees the stage change");
        assertTrue(
                GoalRevision.sameIgnoringStage(staged, advanced),
                "a prepared next-stage plan is not stale merely because the boundary advanced the stage");
    }

    @Test
    void aRealChangeStillRejectsAPreparedPlanEvenIgnoringTheStage() {
        Goal prepared = goal(0, "gather logs");
        Goal changed = goal(0, "gather stone");
        assertFalse(GoalRevision.sameIgnoringStage(prepared, changed), "changed work is still stale");
        Goal otherOwner = prepared.withPlan(0, new CompanionId(UUID.randomUUID()));
        assertFalse(
                GoalRevision.sameIgnoringStage(prepared, otherOwner), "a different owning companion is a real change");
    }
}
