package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.foundation.companion.CompanionId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ObjectiveSaveTest {
    private static JsonObject args(String item, int count) {
        JsonObject args = new JsonObject();
        args.addProperty("item", item);
        args.addProperty("count", count);
        return args;
    }

    @Test
    void objectiveRoundTripsBranchesDependenciesAndBlockers() {
        UUID gatherId = UUID.randomUUID();
        UUID buildId = UUID.randomUUID();
        CompanionId worker = CompanionId.create();
        var saved = new ObjectiveSave.Objective(
                "gather and place",
                "team-token",
                false,
                List.of(
                        new ObjectiveSave.Branch(
                                gatherId,
                                TeamObjective.Role.GATHER,
                                "gather logs",
                                "",
                                "obtain_item",
                                args("minecraft:oak_log", 2),
                                List.of(),
                                2,
                                2,
                                TeamObjective.State.VERIFIED,
                                "",
                                worker,
                                12L),
                        new ObjectiveSave.Branch(
                                buildId,
                                TeamObjective.Role.BUILD,
                                "place logs",
                                "Builder",
                                "place_block",
                                args("minecraft:oak_log", 1),
                                List.of(0),
                                0,
                                0,
                                TeamObjective.State.BLOCKED,
                                "no eligible worker available",
                                null,
                                0L)),
                Map.of(1, 2));

        var decoded = ObjectiveSave.decode(ObjectiveSave.encode(saved)).orElseThrow();

        assertEquals("gather and place", decoded.objective());
        assertEquals("team-token", decoded.team());
        assertEquals(2, decoded.branches().size());
        assertEquals(gatherId, decoded.branches().getFirst().id());
        assertEquals(2, decoded.branches().getFirst().verified());
        assertEquals(worker, decoded.branches().getFirst().worker());
        assertEquals(List.of(0), decoded.branches().get(1).prerequisites());
        assertEquals("no eligible worker available", decoded.branches().get(1).blocker());
        assertEquals(Map.of(1, 2), decoded.retries());
        assertEquals(args("minecraft:oak_log", 2), decoded.branches().getFirst().args());
    }

    @Test
    void malformedAndOversizedObjectivePayloadsAreRefused() {
        String valid = ObjectiveSave.encode(new ObjectiveSave.Objective(
                "one",
                "team",
                true,
                List.of(new ObjectiveSave.Branch(
                        UUID.randomUUID(),
                        TeamObjective.Role.CRAFT,
                        "craft",
                        "",
                        "craft_item",
                        args("minecraft:oak_planks", 4),
                        List.of(),
                        4,
                        0,
                        TeamObjective.State.PENDING,
                        "",
                        null,
                        0L)),
                Map.of()));

        assertTrue(ObjectiveSave.decode(null).isEmpty());
        assertFalse(ObjectiveSave.decode(valid).isEmpty());
        assertTrue(ObjectiveSave.decode(valid.replace("\"version\":1", "\"version\":2"))
                .isEmpty());
        assertTrue(ObjectiveSave.decode(valid.replace("\"craft_item\"", "\"\"")).isEmpty());
        assertTrue(ObjectiveSave.decode("x".repeat(ObjectiveSave.MAX_INPUT + 1)).isEmpty());
        // A prerequisite cannot point to itself or a later branch.
        assertTrue(ObjectiveSave.decode(valid.replace("\"prerequisites\":[]", "\"prerequisites\":[0]"))
                .isEmpty());
    }
}
