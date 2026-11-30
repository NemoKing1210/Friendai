package dev.friendai.execution.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonObject;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlanDefinitionActionsTest {
    private static boolean named(QueuedStep step, String name) {
        return name.equals(step.args().get("name").getAsString());
    }

    private static QueuedStep step(String name) {
        JsonObject args = new JsonObject();
        args.addProperty("name", name);
        return new QueuedStep("go_to_place", args, null, List.of(), GuardAction.WAIT, null, 1, List.of());
    }

    @Test
    void aFlatPlanReadsItsActionsInOrder() {
        PlanDefinition plan =
                new PlanDefinition(List.of(new PlanNode.Action(step("home")), new PlanNode.Action(step("mine"))));

        List<QueuedStep> actions = plan.executableActions();

        assertEquals(2, actions.size());
        assertEquals("home", actions.get(0).args().get("name").getAsString());
        assertEquals("mine", actions.get(1).args().get("name").getAsString());
    }

    @Test
    void bothArmsOfAConditionalAreExecutableWork() {
        PlanDefinition plan = new PlanDefinition(List.of(new PlanNode.Conditional(
                new Guard.Nighttime(),
                List.of(new PlanNode.Action(step("shelter"))),
                List.of(new PlanNode.Action(step("mine"))))));

        List<QueuedStep> actions = plan.executableActions();

        assertEquals(2, actions.size(), "the executor may take either arm");
        assertEquals("shelter", actions.get(0).args().get("name").getAsString());
        assertEquals("mine", actions.get(1).args().get("name").getAsString());
    }

    @Test
    void aRepeatBodyIsExecutableWorkAndNestingIsReached() {
        PlanDefinition plan = new PlanDefinition(List.of(
                new PlanNode.Action(step("home")),
                new PlanNode.Repeat(
                        List.of(new PlanNode.Conditional(
                                new Guard.Nighttime(), List.of(new PlanNode.Action(step("shelter"))), List.of())),
                        new Guard.HasItem("minecraft:oak_log", 8),
                        3)));

        List<QueuedStep> actions = plan.executableActions();

        assertEquals(
                List.of("home", "shelter"),
                actions.stream()
                        .map(action -> action.args().get("name").getAsString())
                        .toList(),
                "every branch and repeat body is reached once, in plan order");
    }
}
