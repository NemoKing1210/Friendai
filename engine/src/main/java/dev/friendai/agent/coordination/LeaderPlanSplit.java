package dev.friendai.agent.coordination;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministically divides one simple owner-delivery acquisition plan between the owner's leader and idle teammates.
 *
 * <p>Only a flat plan that starts with one {@code obtain_item}/{@code obtain_items} step and is followed by matching
 * {@code give_items} steps is divisible. The plan's owner share is partitioned into units across the leader and the
 * available workers; retained shares stay with the leader. A worker slice obtains only its owner share and hands that
 * exact share to the owner. Anything else returns an unsplit result so the existing queue path is untouched.
 */
public final class LeaderPlanSplit {
    /** One flat queued action as the planner queued it; index is its position in the plan. */
    public record Step(int index, String tool, JsonObject args, boolean guarded, boolean dependent) {
        public Step {
            tool = tool == null ? "" : tool.strip();
            args = args == null ? new JsonObject() : args.deepCopy();
        }

        public Step(int index, String tool, JsonObject args) {
            this(index, tool, args, false, false);
        }
    }

    /** One action of the reduced leader plan, carrying the origin index it was derived from. */
    public record LeaderStep(int originIndex, JsonObject args) {
        public LeaderStep {
            args = args == null ? new JsonObject() : args.deepCopy();
        }
    }

    /** One action of one worker slice, carrying the origin index it was derived from. */
    public record WorkerStep(int originIndex, JsonObject args) {
        public WorkerStep {
            args = args == null ? new JsonObject() : args.deepCopy();
        }
    }

    /** The steps one worker receives: one acquisition followed by its owner deliveries. */
    public record WorkerSlice(List<WorkerStep> steps) {
        public WorkerSlice {
            steps = steps == null ? List.of() : List.copyOf(steps);
        }
    }

    /** The split plan; {@code split} is false and both lists are empty when the plan stays whole. */
    public record Result(boolean split, List<LeaderStep> leaderSteps, List<WorkerSlice> workerSlices) {
        public Result {
            leaderSteps = leaderSteps == null ? List.of() : List.copyOf(leaderSteps);
            workerSlices = workerSlices == null ? List.of() : List.copyOf(workerSlices);
        }

        public static Result unsplit() {
            return new Result(false, List.of(), List.of());
        }
    }

    private record Item(String id, int total, JsonObject entry) {}

    private record Give(int originIndex, String item, int count, int retain) {}

    private static final String OBTAIN_ITEM = "obtain_item";
    private static final String OBTAIN_ITEMS = "obtain_items";
    private static final String GIVE_ITEMS = "give_items";
    private static final int MAX_COUNT = 64;

    private LeaderPlanSplit() {}

    public static Result split(List<Step> steps, int availableWorkers) {
        Result unsplit = Result.unsplit();
        if (steps == null || steps.isEmpty() || availableWorkers < 1) {
            return unsplit;
        }
        for (Step step : steps) {
            if (step == null || step.guarded() || step.dependent()) {
                return unsplit;
            }
        }
        Step acquisition = steps.getFirst();
        boolean batch = OBTAIN_ITEMS.equals(acquisition.tool());
        if (!batch && !OBTAIN_ITEM.equals(acquisition.tool())) {
            return unsplit;
        }
        List<Item> items = parseItems(acquisition, batch);
        if (items == null || items.isEmpty()) {
            return unsplit;
        }
        Map<String, Item> byId = new LinkedHashMap<>();
        for (Item item : items) {
            if (byId.put(item.id(), item) != null) {
                return unsplit;
            }
        }
        Map<String, Give> gives = new LinkedHashMap<>();
        for (int i = 1; i < steps.size(); i++) {
            Step step = steps.get(i);
            if (!GIVE_ITEMS.equals(step.tool())) {
                return unsplit;
            }
            Give give = parseGive(step, byId);
            if (give == null || gives.put(give.item(), give) != null) {
                return unsplit;
            }
        }
        int ownerUnits = 0;
        for (Item item : items) {
            Give give = gives.get(item.id());
            if (give != null) ownerUnits += give.count();
        }
        if (ownerUnits < 2) {
            return unsplit;
        }
        int workerCount = Math.min(availableWorkers, Math.min(TeamAssignment.MAX_WORKERS - 1, ownerUnits - 1));
        if (workerCount < 1) {
            return unsplit;
        }
        int participants = workerCount + 1;
        // Specialisation without losing the intra-item split: when there is one requested item, every participant
        // takes an equal share of that item (the original behaviour). When several items are requested, the owner's
        // units are dealt one item at a time — item by item, round-robin inside an item — so a worker still gets a
        // tenth of a large stack but is not handed a slice of every material, which would repeat the station and tool
        // setup another worker already paid.
        Map<String, int[]> allocation = specialised(items, gives, participants, workerCount);

        List<LeaderStep> leaderSteps = leaderSteps(acquisition, batch, steps, items, gives, allocation);
        if (leaderSteps.isEmpty()) {
            return unsplit;
        }
        List<WorkerSlice> workers = new ArrayList<>(workerCount);
        for (int participant = 1; participant < participants; participant++) {
            WorkerSlice slice = workerSlice(acquisition, batch, steps, items, gives, allocation, participant);
            if (slice.steps().isEmpty()) {
                return unsplit;
            }
            workers.add(slice);
        }
        return new Result(true, leaderSteps, workers);
    }

    /**
     * How the owner's units are dealt. One requested item keeps the equal-split behaviour: every participant takes a
     * share of that item. Several items are grouped by material, so a worker is handed whole items rather than a slice
     * of each, which would make several workers repeat the same station and tool setup; the leader keeps the first
     * group so its slice is non-empty and the remaining groups go to workers round-robin. Any item that has no owner
     * delivery is left wholly on the leader, because no worker is asked to give it away.
     */
    private static Map<String, int[]> specialised(
            List<Item> items, Map<String, Give> gives, int participants, int workerCount) {
        Map<String, int[]> allocation = new LinkedHashMap<>();
        long requested =
                items.stream().filter(item -> gives.containsKey(item.id())).count();
        if (requested <= 1) {
            int unit = 0;
            for (Item item : items) {
                int[] counts = new int[participants];
                Give give = gives.get(item.id());
                if (give != null) {
                    for (int i = 0; i < give.count(); i++) {
                        counts[unit++ % participants]++;
                    }
                }
                allocation.put(item.id(), counts);
            }
            return allocation;
        }
        int group = 0;
        for (Item item : items) {
            int[] counts = new int[participants];
            Give give = gives.get(item.id());
            if (give != null) {
                // The first group is the leader's; each later group goes to one worker in turn.
                int owner = group == 0 ? 0 : 1 + (group - 1) % Math.max(1, workerCount);
                counts[owner] = give.count();
                group++;
            }
            allocation.put(item.id(), counts);
        }
        return allocation;
    }

    private static List<Item> parseItems(Step acquisition, boolean batch) {
        if (!batch) {
            String id = string(acquisition.args(), "item");
            int count = integer(acquisition.args(), "count");
            if (id.isEmpty() || id.startsWith("#") || count < 1 || count > MAX_COUNT) {
                return null;
            }
            return List.of(new Item(id, count, null));
        }
        JsonElement array = acquisition.args().get("items");
        if (array != null && array.isJsonArray()) {
            List<Item> items = new ArrayList<>();
            for (JsonElement element : array.getAsJsonArray()) {
                if (element == null || !element.isJsonObject()) {
                    return null;
                }
                JsonObject entry = element.getAsJsonObject();
                String id = string(entry, "item");
                int count = integer(entry, "count");
                if (id.isEmpty() || id.startsWith("#") || count < 1 || count > MAX_COUNT) {
                    return null;
                }
                items.add(new Item(id, count, entry.deepCopy()));
            }
            return items;
        }
        String id = string(acquisition.args(), "item");
        int count = integer(acquisition.args(), "count");
        if (id.isEmpty() || id.startsWith("#") || count < 1 || count > MAX_COUNT) {
            return null;
        }
        return List.of(new Item(id, count, null));
    }

    private static Give parseGive(Step step, Map<String, Item> items) {
        JsonObject args = step.args();
        String item = string(args, "item");
        Item acquired = items.get(item);
        if (acquired == null || item.startsWith("#")) {
            return null;
        }
        int count = integer(args, "count");
        int retain = Math.max(0, integer(args, "retain"));
        if (count < 1 || count > MAX_COUNT || retain > MAX_COUNT) {
            return null;
        }
        if (count > acquired.total() || retain > acquired.total() - count) {
            return null;
        }
        return new Give(step.index(), item, count, retain);
    }

    private static List<LeaderStep> leaderSteps(
            Step acquisition,
            boolean batch,
            List<Step> steps,
            List<Item> items,
            Map<String, Give> gives,
            Map<String, int[]> allocation) {
        Map<String, Integer> acquire = new LinkedHashMap<>();
        for (Item item : items) {
            Give give = gives.get(item.id());
            int retain = give == null ? item.total() : item.total() - give.count();
            int own = allocation.get(item.id())[0];
            int total = retain + own;
            if (total > 0) {
                acquire.put(item.id(), total);
            }
        }
        if (acquire.isEmpty()) {
            return List.of();
        }
        List<LeaderStep> out = new ArrayList<>();
        JsonObject acquireArgs = acquireArgs(acquisition, batch, items, acquire);
        if (acquireArgs == null) {
            return List.of();
        }
        out.add(new LeaderStep(acquisition.index(), acquireArgs));
        for (int i = 1; i < steps.size(); i++) {
            Step step = steps.get(i);
            Give give = gives.get(string(step.args(), "item"));
            if (give == null) {
                continue;
            }
            int own = allocation.get(give.item())[0];
            if (own <= 0) {
                continue;
            }
            int retain = items.stream()
                    .filter(item -> item.id().equals(give.item()))
                    .findFirst()
                    .map(item -> item.total() - give.count())
                    .orElse(0);
            JsonObject args = step.args().deepCopy();
            args.addProperty("count", own);
            args.addProperty("retain", retain);
            args.addProperty("strict", true);
            out.add(new LeaderStep(step.index(), args));
        }
        return out;
    }

    private static WorkerSlice workerSlice(
            Step acquisition,
            boolean batch,
            List<Step> steps,
            List<Item> items,
            Map<String, Give> gives,
            Map<String, int[]> allocation,
            int participant) {
        Map<String, Integer> acquire = new LinkedHashMap<>();
        for (Item item : items) {
            int own = allocation.get(item.id())[participant];
            if (own > 0) {
                acquire.put(item.id(), own);
            }
        }
        if (acquire.isEmpty()) {
            return new WorkerSlice(List.of());
        }
        List<WorkerStep> out = new ArrayList<>();
        JsonObject acquireArgs = acquireArgs(acquisition, batch, items, acquire);
        if (acquireArgs == null) {
            return new WorkerSlice(List.of());
        }
        out.add(new WorkerStep(acquisition.index(), acquireArgs));
        for (int i = 1; i < steps.size(); i++) {
            Step step = steps.get(i);
            Give give = gives.get(string(step.args(), "item"));
            if (give == null) {
                continue;
            }
            int own = allocation.get(give.item())[participant];
            if (own <= 0) {
                continue;
            }
            JsonObject args = step.args().deepCopy();
            args.addProperty("count", own);
            args.addProperty("retain", 0);
            args.addProperty("strict", true);
            out.add(new WorkerStep(step.index(), args));
        }
        return new WorkerSlice(out);
    }

    private static JsonObject acquireArgs(
            Step acquisition, boolean batch, List<Item> items, Map<String, Integer> counts) {
        JsonObject args = acquisition.args().deepCopy();
        if (!batch) {
            int count = counts.getOrDefault(string(args, "item"), 0);
            if (count < 1) {
                return null;
            }
            args.addProperty("count", count);
            return args;
        }
        JsonElement original = acquisition.args().get("items");
        if (original != null && original.isJsonArray()) {
            JsonArray selected = new JsonArray();
            for (Item item : items) {
                Integer count = counts.get(item.id());
                if (count == null || count < 1) {
                    continue;
                }
                JsonObject entry =
                        item.entry() == null ? new JsonObject() : item.entry().deepCopy();
                entry.addProperty("item", item.id());
                entry.addProperty("count", count);
                selected.add(entry);
            }
            if (selected.isEmpty()) {
                return null;
            }
            args.add("items", selected);
            return args;
        }
        String item = string(args, "item");
        int count = counts.getOrDefault(item, 0);
        if (count < 1) {
            return null;
        }
        args.addProperty("item", item);
        args.addProperty("count", count);
        return args;
    }

    private static String string(JsonObject object, String key) {
        if (object == null || !object.has(key)) {
            return "";
        }
        JsonElement value = object.get(key);
        if (value == null || value.isJsonNull() || !value.isJsonPrimitive()) {
            return "";
        }
        try {
            return value.getAsString().strip();
        } catch (RuntimeException invalid) {
            return "";
        }
    }

    private static int integer(JsonObject object, String key) {
        if (object == null || !object.has(key)) {
            return 0;
        }
        JsonElement value = object.get(key);
        if (value == null || value.isJsonNull() || !value.isJsonPrimitive()) {
            return 0;
        }
        try {
            return value.getAsInt();
        } catch (RuntimeException invalid) {
            return 0;
        }
    }
}
