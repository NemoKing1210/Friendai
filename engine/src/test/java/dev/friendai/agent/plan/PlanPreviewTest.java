package dev.friendai.agent.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    @Test
    void aConditionalAndRepeatPreviewShowTheirStructure() {
        PlanNode.Conditional branch = new PlanNode.Conditional(
                new dev.friendai.execution.queue.Guard.HasItem("minecraft:oak_log", 4),
                List.of(new PlanNode.Action(step("craft_item", "{\"item\":\"minecraft:oak_planks\"}"))),
                List.of(new PlanNode.Action(step("fell_tree", "{\"item\":\"minecraft:oak_log\",\"count\":1}"))));
        PlanNode.Repeat repeat = new PlanNode.Repeat(
                List.of(new PlanNode.Action(step("mine_blocks", "{\"item\":\"minecraft:stone\",\"count\":8}"))),
                new dev.friendai.execution.queue.Guard.HasItem("minecraft:cobblestone", 8),
                3);
        PlanDefinition plan = new PlanDefinition(List.of(branch, repeat));

        String preview = PlanPreview.summarize(new PlanProposal(plan, new JsonArray(), "", ""));

        assertTrue(preview.contains("if 4 minecraft:oak_log then"), preview);
        assertTrue(preview.contains("else"), preview);
        assertTrue(preview.contains("craft_item minecraft:oak_planks"), preview);
        assertTrue(preview.contains("fell_tree minecraft:oak_log x1"), preview);
        assertTrue(preview.contains("repeat until 8 minecraft:cobblestone (max 3)"), preview);
        assertTrue(preview.contains("mine_blocks minecraft:stone x8"), preview);
        assertTrue(preview.length() <= 480, "the preview stays bounded: " + preview.length());
    }

    @Test
    void anActionOnlyPreviewIsUnchanged() {
        PlanDefinition plan =
                new PlanDefinition(List.of(new PlanNode.Action(step("jump", "{\"x\":1,\"y\":2,\"z\":3}"))));
        assertEquals("Preview: jump at 1 2 3", PlanPreview.summarize(new PlanProposal(plan, new JsonArray(), "", "")));
    }
}
