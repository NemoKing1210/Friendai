package dev.friendai.server.agent;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.friendai.features.acquisition.ObtainPlan;
import dev.friendai.features.acquisition.ObtainStep;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Free-time searches must not start or retry while the companion is unsheltered at night. */
class FreeTimePlanGateNightTest {
    private static JsonArray plan(Object... nodes) {
        JsonArray steps = new JsonArray();
        for (Object node : nodes) {
            if (node instanceof JsonObject object) {
                steps.add(object);
            } else {
                steps.add((JsonArray) node);
            }
        }
        return steps;
    }

    private static JsonObject action(String tool) {
        JsonObject node = new JsonObject();
        node.addProperty("tool", tool);
        node.add("args", new JsonObject());
        return node;
    }

    private static JsonArray nested(String wrapper, JsonArray body) {
        JsonObject node = new JsonObject();
        node.add(wrapper, body);
        JsonArray array = new JsonArray();
        array.add(node);
        return array;
    }

    @Test
    void scoutActionsInsideNestedNodesAreRecognised() {
        assertTrue(FreeTimePlanGate.hasSearchAction(plan(action("search_resource"))));
        assertTrue(FreeTimePlanGate.hasSearchAction(plan(action("find_target"))));
        assertTrue(FreeTimePlanGate.hasSearchAction(nested("then", plan(action("find_trees")))));

        JsonObject repeat = new JsonObject();
        JsonObject repeatBody = new JsonObject();
        repeatBody.add("steps", plan(action("explore")));
        repeat.add("repeat", repeatBody);
        JsonArray repeated = new JsonArray();
        repeated.add(repeat);
        assertTrue(FreeTimePlanGate.hasSearchAction(repeated));
    }

    @Test
    void localCraftingAndMiningAreNotSearchActions() {
        assertFalse(FreeTimePlanGate.hasSearchAction(plan(action("mine_blocks"), action("craft_item"))));
        assertFalse(FreeTimePlanGate.hasSearchAction(plan(action("place_block"))));
        assertFalse(FreeTimePlanGate.hasSearchAction(new JsonArray()));
    }

    @Test
    void anObtainPlanWhyExploreStepCountsAsSearch() {
        ObtainPlan explore = new ObtainPlan(List.of(new ObtainStep.Explore("#minecraft:logs", false, 0)), Map.of(), 1);
        assertTrue(FreeTimePlanGate.planSearches(explore));

        ObtainPlan empty = new ObtainPlan(List.of(), Map.of(), 0);
        assertFalse(FreeTimePlanGate.planSearches(empty));
    }
}
