package dev.friendai.server.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.plan.PlanProposal;
import dev.friendai.execution.queue.PlanCodec;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.infrastructure.config.ServerConfig;
import org.junit.jupiter.api.Test;

/** An owner-order repair with a planner-written {@code explore:false} is normalized before it costs a tick. */
class RepairExploreNormalizationTest {
    private static PlanProposal repairWith(JsonArray steps, long targetPlanId) {
        PlanDefinition plan = PlanCodec.fromJson(steps);
        return new PlanProposal(plan, steps, "", "", targetPlanId, "fingerprint");
    }

    private static boolean firstExplore(JsonArray steps) {
        return steps.get(0)
                .getAsJsonObject()
                .getAsJsonObject("args")
                .get("explore")
                .getAsBoolean();
    }

    @Test
    void repairObtainStepGetsExploreEnabled() {
        JsonArray steps = JsonParser.parseString(
                        "[{\"tool\":\"obtain_item\",\"args\":{\"item\":\"minecraft:cobblestone\",\"count\":36,"
                                + "\"explore\":false}}]")
                .getAsJsonArray();
        PlanProposal normalized = PlannerFacade.normalizeRepairExplore(repairWith(steps, 1), new ServerConfig());

        assertTrue(firstExplore(normalized.stepsJson()), "repair steps must leave explore on");
        assertTrue(
                normalized
                        .plan()
                        .executableActions()
                        .getFirst()
                        .args()
                        .get("explore")
                        .getAsBoolean(),
                "the bound repair plan must carry the normalized argument too");
    }

    @Test
    void replacedTreeNormalizesNestedAcquisitionSteps() {
        JsonArray steps = JsonParser.parseString(
                        "[{\"when\":{\"type\":\"has_item\",\"item\":\"minecraft:oak_log\",\"count\":1},"
                                + "\"then\":[{\"tool\":\"obtain_items\","
                                + "\"args\":{\"items\":[{\"item\":\"minecraft:cobblestone\",\"count\":4}],"
                                + "\"explore\":false}}]}]")
                .getAsJsonArray();
        PlanProposal normalized = PlannerFacade.normalizeRepairExplore(repairWith(steps, 7), new ServerConfig());

        JsonObject action = normalized
                .stepsJson()
                .get(0)
                .getAsJsonObject()
                .getAsJsonArray("then")
                .get(0)
                .getAsJsonObject();
        assertTrue(action.getAsJsonObject("args").get("explore").getAsBoolean(), "nested repair action");
    }

    @Test
    void newOrderAndExplicitExpeditionDisableAreLeftAlone() {
        JsonArray fresh = JsonParser.parseString(
                        "[{\"tool\":\"obtain_item\",\"args\":{\"item\":\"minecraft:cobblestone\",\"explore\":false}}]")
                .getAsJsonArray();
        assertEquals(
                fresh,
                PlannerFacade.normalizeRepairExplore(repairWith(fresh, 0), new ServerConfig())
                        .stepsJson(),
                "a new owner order keeps the planner's own arguments");

        ServerConfig config = new ServerConfig();
        config.tasks.resources.allowExpeditions = false;
        JsonArray expedition = JsonParser.parseString(
                        "[{\"tool\":\"obtain_item\",\"args\":{\"item\":\"minecraft:quartz\","
                                + "\"scope\":\"expedition\",\"explore\":false}}]")
                .getAsJsonArray();
        assertEquals(
                expedition,
                PlannerFacade.normalizeRepairExplore(repairWith(expedition, 1), config)
                        .stepsJson(),
                "an expedition with expeditions switched off keeps explore off");
        assertFalse(firstExplore(expedition), "expedition argument stays as written");
    }
}
