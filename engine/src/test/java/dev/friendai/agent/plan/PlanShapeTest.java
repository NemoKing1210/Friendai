package dev.friendai.agent.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.QueuedStep;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlanShapeTest {
    private static QueuedStep step(String place) {
        JsonObject args = new JsonObject();
        args.addProperty("name", place);
        return new QueuedStep("go_to_place", args, null, List.of(), GuardAction.WAIT, null, 1, List.of());
    }

    private static PlanDefinition nested() {
        return new PlanDefinition(List.of(new PlanNode.Conditional(
                new Guard.HasItem("minecraft:oak_log", 2), List.of(), List.of(new PlanNode.Action(step("home"))))));
    }

    @Test
    void aFlatReplacementCannotCommitATree() {
        assertTrue(PlanShape.ACTIONS.admits(new PlanDefinition(List.of(new PlanNode.Action(step("home"))))));
        assertFalse(PlanShape.ACTIONS.admits(nested()), "a conditional cannot be committed in place");
        assertTrue(PlanShape.ACTIONS.refusal(nested()).orElseThrow().contains("flat actions only"));
        assertTrue(PlanShape.ACTIONS.refusal(nested()).orElseThrow().contains("conditional"));
    }

    @Test
    void aNewPlanOrAWholeTreeKeepsTheFullGrammar() {
        assertTrue(PlanShape.TREE.admits(nested()));
        assertTrue(PlanShape.TREE.refusal(nested()).isEmpty());
    }

    @Test
    void onlyTheNarrowShapeWarnsThePlannerInItsPrompt() {
        assertTrue(PlanShape.TREE.promptLine().isEmpty(), "the full grammar needs no extra rule");
        assertTrue(PlanShape.ACTIONS.promptLine().contains("flat steps array"), PlanShape.ACTIONS.promptLine());
        assertTrue(
                PlannerPrompt.system(PlannerInput.promptOnly(
                                        new dev.friendai.agent.goal.Goal(
                                                0,
                                                "",
                                                List.of(),
                                                dev.friendai.agent.goal.GoalStatus.ACTIVE,
                                                0,
                                                0,
                                                List.of(),
                                                0,
                                                false),
                                        "",
                                        "",
                                        "",
                                        java.util.Optional.empty(),
                                        List.of(),
                                        "")
                                .withShape(PlanShape.ACTIONS))
                        .contains("flat steps array"),
                "the narrow shape reaches the system prompt");
        assertFalse(PlannerPrompt.system(PlannerInput.promptOnly(
                                new dev.friendai.agent.goal.Goal(
                                        0,
                                        "",
                                        List.of(),
                                        dev.friendai.agent.goal.GoalStatus.ACTIVE,
                                        0,
                                        0,
                                        List.of(),
                                        0,
                                        false),
                                "",
                                "",
                                "",
                                java.util.Optional.empty(),
                                List.of(),
                                "")
                        .withShape(PlanShape.TREE))
                .contains("flat steps array"));
        assertEquals(PlanShape.TREE, new PlannerInput(null, "", "", "", null, null, null, null, null).shape());
    }
}
