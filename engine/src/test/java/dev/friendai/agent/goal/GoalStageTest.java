package dev.friendai.agent.goal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.execution.queue.Guard;
import org.junit.jupiter.api.Test;

class GoalStageTest {
    @Test
    void aStageRoundTripsThroughJson() {
        GoalStage stage = new GoalStage("smelt three iron ingots", new Guard.HasItem("minecraft:iron_ingot", 3));

        JsonObject json = stage.toJson();

        assertEquals(stage, GoalStage.fromJson(json).orElseThrow());
        assertEquals("smelt three iron ingots", json.get("objective").getAsString());
        assertTrue(json.getAsJsonObject("done_when").has("item"));
    }

    @Test
    void onlyLiveFactsCanProveAStage() {
        assertEquals(
                new Guard.InDimension("minecraft:the_nether"),
                GoalStage.fromJson(JsonParser.parseString(
                                        "{\"objective\":\"reach the nether\",\"done_when\":{\"type\":\"dimension\","
                                                + "\"dimension\":\"minecraft:the_nether\"}}")
                                .getAsJsonObject())
                        .orElseThrow()
                        .doneWhen());
        assertTrue(
                GoalStage.fromJson(JsonParser.parseString(
                                        "{\"objective\":\"have wood\",\"done_when\":{\"type\":\"all_of\",\"conditions\":["
                                                + "{\"type\":\"has_item\",\"item\":\"minecraft:oak_log\",\"count\":1},"
                                                + "{\"type\":\"not\",\"condition\":{\"type\":\"inventory_space\","
                                                + "\"slots\":1}}]}}")
                                .getAsJsonObject())
                        .isPresent(),
                "combinators of live facts are accepted");
    }

    @Test
    void aPlanOrGoalReferenceOrMissingCheckIsRefused() {
        assertFalse(GoalStage.fromJson(JsonParser.parseString(
                                "{\"objective\":\"queued\",\"done_when\":{\"type\":\"plan_done\",\"plan\":4}}")
                        .getAsJsonObject())
                .isPresent());
        assertFalse(GoalStage.fromJson(JsonParser.parseString(
                                "{\"objective\":\"met\",\"done_when\":{\"type\":\"goal_met\",\"goal\":4}}")
                        .getAsJsonObject())
                .isPresent());
        assertFalse(GoalStage.fromJson(JsonParser.parseString(
                                "{\"objective\":\"later\",\"done_when\":{\"type\":\"time_elapsed\",\"ticks\":20}}")
                        .getAsJsonObject())
                .isPresent());
        assertFalse(GoalStage.fromJson(
                        JsonParser.parseString("{\"objective\":\"no check\"}").getAsJsonObject())
                .isPresent());
        assertFalse(GoalStage.fromJson(JsonParser.parseString(
                                "{\"objective\":\"  \",\"done_when\":{\"type\":\"dimension\",\"dimension\":\"minecraft:overworld\"}}")
                        .getAsJsonObject())
                .isPresent());
    }

    @Test
    void aLongObjectiveIsBounded() {
        GoalStage stage =
                new GoalStage("x".repeat(GoalStage.MAX_OBJECTIVE + 50), new Guard.InDimension("minecraft:overworld"));
        assertEquals(GoalStage.MAX_OBJECTIVE, stage.objective().length());
    }
}
