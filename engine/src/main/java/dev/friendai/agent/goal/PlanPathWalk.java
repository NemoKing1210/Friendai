package dev.friendai.agent.goal;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.QueuedStep;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Reads one item's delivery out of a plan along its executable paths. Pure and bounded: every node is visited once,
 * and the plan depth is already bounded by the parser.
 *
 * <p>A conditional has two arms and the executor takes one, so the plan delivers what even the poorer arm delivers.
 * Work after a conditional belongs to every path through it. A repeat checks {@code until} before its body, so the
 * body may run zero times and is never counted as guaranteed work.
 */
final class PlanPathWalk {
    /** What one item's reading yields: the least every path delivers the owner, and the most it promises to keep. */
    record Reading(int owner, int companion) {
        static final Reading NONE = new Reading(0, 0);
    }

    private final String item;
    private final Set<String> producers;

    private PlanPathWalk(String item, Set<String> producers) {
        this.item = item;
        this.producers = producers;
    }

    /** How one item is delivered by this plan over every executable path. */
    static Reading read(List<PlanNode> nodes, String item, Set<String> producers) {
        return new PlanPathWalk(item, producers).from(nodes, 0);
    }

    /** The reading of the sequence from this index on, over every path it can take. */
    private Reading from(List<PlanNode> nodes, int index) {
        if (index >= nodes.size()) return Reading.NONE;
        PlanNode node = nodes.get(index);
        Reading rest = from(nodes, index + 1);
        if (node instanceof PlanNode.Action action) {
            return combine(action(action.step()), rest);
        }
        if (node instanceof PlanNode.Conditional branch) {
            // The rest of the sequence runs on either arm, so each path is its arm followed by the rest.
            Reading thenPath = combine(from(branch.thenNodes(), 0), rest);
            Reading elsePath = combine(from(branch.elseNodes(), 0), rest);
            return meet(thenPath, elsePath);
        }
        // A repeat evaluates `until` before the body: the body may run zero times, so only the rest is guaranteed.
        return rest;
    }

    private Reading action(QueuedStep step) {
        JsonObject args = step.args();
        if (step.tool().equals("give_items")) {
            int owner = ownerCountIn(args);
            // A retained share is a floor after this hand-over, never a gain on top of another hand-over's floor.
            return new Reading(owner, retainIn(args));
        }
        if (producers.contains(step.tool())) {
            // What a producer adds beyond this path's owner deliveries is the most the companion can be promised.
            return new Reading(0, Math.max(0, plannedCount(args) - ownerCountIn(args)));
        }
        return Reading.NONE;
    }

    /** Work along one path: deliveries add, but a retained floor and a surplus are both maxima, not sums. */
    private static Reading combine(Reading a, Reading b) {
        return new Reading(a.owner() + b.owner(), Math.max(a.companion(), b.companion()));
    }

    /** Two alternative paths: the plan delivers what even the poorer of them delivers. */
    private static Reading meet(Reading a, Reading b) {
        return new Reading(Math.min(a.owner(), b.owner()), Math.max(a.companion(), b.companion()));
    }

    private String itemArg(JsonObject args) {
        return args.has("item") && args.get("item").isJsonPrimitive()
                ? args.get("item").getAsString()
                : "";
    }

    /** How many of this item the step plans to obtain, including a batched {@code items} array. */
    private int plannedCount(JsonObject args) {
        if (itemArg(args).equals(item)) return intArg(args, "count", 1);
        int total = 0;
        for (JsonObject row : rows(args)) {
            if (itemArg(row).equals(item)) total += intArg(row, "count", 1);
        }
        return total;
    }

    /** The owner quantity of this item in a single or batched give step. */
    private int ownerCountIn(JsonObject args) {
        if (itemArg(args).equals(item)) return intArg(args, "count", 1);
        int total = 0;
        for (JsonObject row : rows(args)) {
            if (itemArg(row).equals(item)) total += intArg(row, "count", 1);
        }
        return total;
    }

    /** The retained share of this item in a single or batched give step. */
    private int retainIn(JsonObject args) {
        if (itemArg(args).equals(item)) return intArg(args, "retain", 0);
        int best = 0;
        for (JsonObject row : rows(args)) {
            if (itemArg(row).equals(item)) best = Math.max(best, intArg(row, "retain", 0));
        }
        return best;
    }

    private static List<JsonObject> rows(JsonObject args) {
        if (!args.has("items") || !args.get("items").isJsonArray()) return List.of();
        List<JsonObject> rows = new ArrayList<>();
        for (JsonElement element : args.getAsJsonArray("items")) {
            if (element.isJsonObject()) rows.add(element.getAsJsonObject());
        }
        return rows;
    }

    private static int intArg(JsonObject args, String name, int fallback) {
        return args.has(name) && args.get(name).isJsonPrimitive()
                ? args.get(name).getAsInt()
                : fallback;
    }
}
