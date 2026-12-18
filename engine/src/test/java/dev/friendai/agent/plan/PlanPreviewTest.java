package dev.friendai.agent.plan;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.QueuedStep;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlanPreviewTest {
    private static QueuedStep step(String tool, String args) {
        return new QueuedStep(
                tool,
                com.google.gson.JsonParser.parseString(args).getAsJsonObject(),
                0,
                List.of(),
                GuardAction.WAIT,
                null,
                1,
                List.of());
    }

    @Test
    void aBuildPreviewNamesItsSitePartsAndSourceChest() {
        PlanDefinition plan = new PlanDefinition(List.of(
                new PlanNode.Action(step(
                        "build_structure",
                        "{\"structure\":\"house\",\"x\":10,\"y\":64,\"z\":-3,"
                                + "\"parts\":[\"floor\",\"walls\",\"entrance\"]}")),
                new PlanNode.Action(step(
                        "take_items", "{\"item\":\"minecraft:oak_planks\",\"count\":16,\"x\":2,\"y\":64,\"z\":5}"))));
        PlanProposal proposal = new PlanProposal(plan, new JsonArray(), "", "");

        String preview = PlanPreview.summarize(proposal);

        assertTrue(preview.contains("build_structure at 10 64 -3"), preview);
        assertTrue(preview.contains("entrance"), preview);
        assertTrue(preview.contains("excluding roof"), preview);
        assertTrue(preview.contains("take_items minecraft:oak_planks x16 source chest at 2 64 5"), preview);
    }

    @Test
    void aReversiblePlanStillGetsAContainedSummary() {
        JsonObject args = com.google.gson.JsonParser.parseString("{\"x\":1,\"y\":2,\"z\":3}")
                .getAsJsonObject();
        PlanDefinition plan = new PlanDefinition(List.of(
                new PlanNode.Action(new QueuedStep("jump", args, 0, List.of(), GuardAction.WAIT, null, 1, List.of()))));

        String preview = PlanPreview.summarize(new PlanProposal(plan, new JsonArray(), "", ""));

        assertTrue(preview.startsWith("Preview: jump at 1 2 3"), preview);
        assertTrue(preview.length() <= 480, "preview stays bounded");
    }
}
