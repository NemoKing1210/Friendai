package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LeaderPlanSplitTest {

    @Test
    void splitsOwnerSharesOfStoneToolsWhileKeepingRetainedStockOnTheLeader() {
        JsonObject batch = new JsonObject();
        JsonArray items = new JsonArray();
        for (String item : List.of(
                "minecraft:stone_pickaxe", "minecraft:stone_axe", "minecraft:stone_shovel", "minecraft:stone_sword")) {
            items.add(entry(item, 2));
        }
        batch.add("items", items);
        batch.addProperty("use_containers", false);
        batch.addProperty("explore", false);
        batch.addProperty("scope", "local");
        List<LeaderPlanSplit.Step> steps = new java.util.ArrayList<>();
        steps.add(new LeaderPlanSplit.Step(0, "obtain_items", batch));
        for (String item : List.of(
                "minecraft:stone_pickaxe", "minecraft:stone_axe", "minecraft:stone_shovel", "minecraft:stone_sword")) {
            JsonObject give = new JsonObject();
            give.addProperty("item", item);
            give.addProperty("count", 1);
            give.addProperty("retain", 1);
            give.addProperty("strict", true);
            steps.add(new LeaderPlanSplit.Step(steps.size(), "give_items", give));
        }

        LeaderPlanSplit.Result result = LeaderPlanSplit.split(steps, 3);

        assertTrue(result.split(), "four owner tools split across three idle teammates");
        assertEquals(3, result.workerSlices().size());
        assertEquals(2, result.leaderSteps().size(), "leader obtains its share and retained stock, then delivers");
        JsonObject leaderAcquire = result.leaderSteps().getFirst().args();
        assertEquals(4, leaderAcquire.getAsJsonArray("items").size(), "leader keeps every retained tool");
        assertFalse(leaderAcquire.get("use_containers").getAsBoolean());
        JsonObject leaderGive = result.leaderSteps().get(1).args();
        assertEquals(1, leaderGive.get("count").getAsInt());
        assertEquals(1, leaderGive.get("retain").getAsInt());
        assertTrue(leaderGive.get("strict").getAsBoolean());
        for (var element : leaderAcquire.getAsJsonArray("items")) {
            JsonObject entry = element.getAsJsonObject();
            int expected = entry.get("item")
                            .getAsString()
                            .equals(leaderGive.get("item").getAsString())
                    ? 2
                    : 1;
            assertEquals(expected, entry.get("count").getAsInt());
        }
        List<String> delivered = new java.util.ArrayList<>();
        delivered.add(leaderGive.get("item").getAsString());
        for (LeaderPlanSplit.WorkerSlice slice : result.workerSlices()) {
            assertEquals(2, slice.steps().size());
            JsonObject acquire = slice.steps().getFirst().args();
            JsonObject give = slice.steps().get(1).args();
            assertEquals(1, acquire.getAsJsonArray("items").size());
            assertEquals(
                    1,
                    acquire.getAsJsonArray("items")
                            .get(0)
                            .getAsJsonObject()
                            .get("count")
                            .getAsInt());
            assertEquals(
                    acquire.getAsJsonArray("items")
                            .get(0)
                            .getAsJsonObject()
                            .get("item")
                            .getAsString(),
                    give.get("item").getAsString());
            assertEquals(1, give.get("count").getAsInt());
            assertEquals(0, give.get("retain").getAsInt());
            assertTrue(give.get("strict").getAsBoolean());
            assertFalse(acquire.get("use_containers").getAsBoolean());
            delivered.add(give.get("item").getAsString());
        }
        assertEquals(4, delivered.stream().distinct().count(), "each tool is delivered once");
    }

    @Test
    void splitsCountsWithinOneItemAcrossWorkers() {
        JsonObject obtain = new JsonObject();
        obtain.addProperty("item", "minecraft:bread");
        obtain.addProperty("count", 4);
        JsonObject give = new JsonObject();
        give.addProperty("item", "minecraft:bread");
        give.addProperty("count", 4);
        List<LeaderPlanSplit.Step> steps = List.of(
                new LeaderPlanSplit.Step(0, "obtain_item", obtain), new LeaderPlanSplit.Step(1, "give_items", give));

        LeaderPlanSplit.Result result = LeaderPlanSplit.split(steps, 4);

        assertTrue(result.split());
        assertEquals(3, result.workerSlices().size(), "four units make at most three workers plus the leader");
        assertEquals(1, result.leaderSteps().getFirst().args().get("count").getAsInt());
        assertEquals(1, result.leaderSteps().get(1).args().get("count").getAsInt());
        int total = result.leaderSteps().get(1).args().get("count").getAsInt()
                + result.workerSlices().stream()
                        .mapToInt(slice ->
                                slice.steps().get(1).args().get("count").getAsInt())
                        .sum();
        assertEquals(4, total);
    }

    @Test
    void leavesUnrequestedOwnerItemsOnTheLeaderAndRefusesWithoutOwnerDelivery() {
        JsonObject batch = new JsonObject();
        JsonArray items = new JsonArray();
        items.add(entry("minecraft:oak_log", 2));
        items.add(entry("minecraft:stick", 3));
        batch.add("items", items);
        JsonObject give = new JsonObject();
        give.addProperty("item", "minecraft:oak_log");
        give.addProperty("count", 2);
        List<LeaderPlanSplit.Step> steps = List.of(
                new LeaderPlanSplit.Step(0, "obtain_items", batch), new LeaderPlanSplit.Step(1, "give_items", give));

        LeaderPlanSplit.Result split = LeaderPlanSplit.split(steps, 1);
        assertTrue(split.split());
        assertEquals(2, split.leaderSteps().size());
        assertEquals(
                3,
                split.leaderSteps()
                        .getFirst()
                        .args()
                        .getAsJsonArray("items")
                        .get(1)
                        .getAsJsonObject()
                        .get("count")
                        .getAsInt());

        JsonObject noGive = new JsonObject();
        noGive.add("items", items);
        assertFalse(LeaderPlanSplit.split(List.of(new LeaderPlanSplit.Step(0, "obtain_items", noGive)), 3)
                .split());
    }

    @Test
    void refusesGuardedMismatchedOrSingleOwnerUnitPlans() {
        JsonObject batch = new JsonObject();
        JsonArray items = new JsonArray();
        items.add(entry("minecraft:oak_log", 1));
        items.add(entry("minecraft:birch_log", 1));
        batch.add("items", items);
        JsonObject give = new JsonObject();
        give.addProperty("item", "minecraft:oak_log");
        give.addProperty("count", 1);
        List<LeaderPlanSplit.Step> oneUnit = List.of(
                new LeaderPlanSplit.Step(0, "obtain_items", batch), new LeaderPlanSplit.Step(1, "give_items", give));
        assertFalse(LeaderPlanSplit.split(oneUnit, 2).split(), "one owner unit cannot be split");
        assertFalse(
                LeaderPlanSplit.split(
                                List.of(
                                        new LeaderPlanSplit.Step(0, "obtain_items", batch, true, false),
                                        new LeaderPlanSplit.Step(1, "give_items", give)),
                                2)
                        .split(),
                "a guarded step stays on the ordinary path");
        assertFalse(
                LeaderPlanSplit.split(
                                List.of(
                                        new LeaderPlanSplit.Step(0, "obtain_items", batch),
                                        new LeaderPlanSplit.Step(1, "give_items", give),
                                        new LeaderPlanSplit.Step(2, "go_to", new JsonObject())),
                                2)
                        .split(),
                "an unrelated step is not split");
        assertFalse(LeaderPlanSplit.split(oneUnit, 0).split(), "no workers means no split");
    }

    @Test
    void severalMaterialsGoWholeToDifferentWorkers() {
        // Two requested materials, each with its own owner delivery: a worker must get a whole material, not a slice
        // of both, so the station and tool setup is not repeated across workers.
        JsonArray batchItems = new JsonArray();
        batchItems.add(entry("minecraft:oak_log", 4));
        batchItems.add(entry("minecraft:stick", 4));
        JsonObject batch = new JsonObject();
        batch.add("items", batchItems);
        List<LeaderPlanSplit.Step> steps = new ArrayList<>();
        steps.add(new LeaderPlanSplit.Step(0, "obtain_items", batch));
        steps.add(new LeaderPlanSplit.Step(1, "give_items", entry("minecraft:oak_log", 4)));
        steps.add(new LeaderPlanSplit.Step(2, "give_items", entry("minecraft:stick", 4)));

        LeaderPlanSplit.Result result = LeaderPlanSplit.split(steps, 1);

        assertTrue(result.split(), "a three-material order is divisible");
        // Each participant's acquisition carries only whole materials: no worker's obtain has a partial stack of more
        // than one distinct item.
        for (LeaderPlanSplit.WorkerSlice slice : result.workerSlices()) {
            JsonArray obtained = slice.steps().getFirst().args().getAsJsonArray("items");
            int nonEmpty = 0;
            for (var element : obtained) {
                if (element.getAsJsonObject().get("count").getAsInt() > 0) nonEmpty++;
            }
            assertEquals(1, nonEmpty, "one worker receives exactly one material, not a slice of each: " + slice);
        }
    }

    private static JsonObject entry(String item, int count) {
        JsonObject obj = new JsonObject();
        obj.addProperty("item", item);
        obj.addProperty("count", count);
        return obj;
    }
}
