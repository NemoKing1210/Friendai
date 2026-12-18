package dev.friendai.agent.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalStage;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.execution.queue.Guard;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class PlannerInstructionTriggerTest {
    private static Goal goal(String text, GoalStage stage) {
        return new Goal(
                1, text, List.of(), GoalStatus.ACTIVE, 0, 0, List.of(), 0, false, 0, "", List.of(), null, stage);
    }

    private static PlannerInput input(Goal goal, String failure, String pending) {
        return new PlannerInput(
                goal,
                "world",
                "tools",
                "knowledge",
                Optional.of("queue"),
                List.of(),
                failure,
                Map.of(),
                Set.of(),
                List.of(),
                List.of(),
                0,
                0,
                "",
                pending);
    }

    @Test
    void carriesGoalStagePendingActionAndFailureForInstructionSelection() {
        com.google.gson.JsonObject hasItem = new com.google.gson.JsonObject();
        hasItem.addProperty("type", "has_item");
        hasItem.addProperty("item", "minecraft:diamond");
        hasItem.addProperty("count", 1);
        GoalStage realStage =
                new GoalStage("reach the nether portal", Guard.parse(hasItem).orElseThrow());
        PlannerInput input = input(goal("gather obsidian", realStage), "failed: blocked by a wall", "1/2/obtain_item");

        String trigger = PlannerInstructionTrigger.text(input);

        assertTrue(trigger.contains("gather obsidian"), trigger);
        assertTrue(trigger.contains("reach the nether portal"), trigger);
        assertTrue(trigger.contains("pending action: 1/2/obtain_item"), trigger);
        assertTrue(trigger.contains("problem: failed: blocked by a wall"), trigger);
    }

    @Test
    void boundsVeryLongDiagnosticText() {
        String trigger = PlannerInstructionTrigger.text(input(goal("g".repeat(1500), null), "f".repeat(1500), ""));
        assertEquals(PlannerInstructionTrigger.MAX_CHARS, trigger.length());
    }
}
