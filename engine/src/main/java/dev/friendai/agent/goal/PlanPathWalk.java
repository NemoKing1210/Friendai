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
 * <p>A conditional has two arms and the executor takes one, so the plan delivers what even the poorer arm delivers
 * and leaves the stock the poorer arm leaves. Work after a conditional belongs to every path through it. A repeat
 * checks {@code until} before its body, so the body may run zero times and is never counted as guaranteed work.
 */
final class PlanPathWalk {
    /**
     * What one item's reading yields on one executable path: how much it hands the owner and how many of the item
     * the companion is guaranteed to still hold when every step of that path has run.
     */
    record Reading(int delivered, int stock) {
        static final Reading NONE = new Reading(0, 0);
    }

    /** A step's own effect on one item: items produced, items handed over, and a retained floor on the stock. */
    private record Step(int produced, int given, int retain) {}

    /** What a sequence promises at its end: deliveries add, and the stock is spent and floored in plan order. */
    private record Outcome(int delivered, int stock) {}

    private final String item;
    private final Set<String> producers;

    private PlanPathWalk(String item, Set<String> producers) {
        this.item = item;
        this.producers = producers;
    }

    /** How one item is delivered by this plan over every executable path. */
    static Reading read(List<PlanNode> nodes, String item, Set<String> producers) {
        Outcome end = new PlanPathWalk(item, producers).run(nodes);
        return new Reading(end.delivered(), end.stock());
    }

    /**
     * The item's end state when this sequence has run: the deliveries add up and every hand-over spends the stock
     * and applies its retained floor in plan order. A conditional executes one arm, so the plan promises the poorer
     * of the two end states; the rest of the sequence then runs on that end state.
     */
    private Outcome run(List<PlanNode> nodes) {
        int delivered = 0;
        int stock = 0;
        for (PlanNode node : nodes) {
            switch (node) {
                case PlanNode.Action action -> {
                    Step step = step(action.step());
                    delivered += step.given();
                    stock = Math.max(0, stock + step.produced() - step.given());
                    // The retained share is a floor on what is left, exactly as GiveItemsTask gives at most
                    // `available - retain`; two floors therefore never stack into a larger promise.
                    if (step.retain() > 0) stock = Math.max(stock, step.retain());
                }
                case PlanNode.Conditional branch -> {
                    Outcome thenRun = run(branch.thenNodes());
                    Outcome elseRun = run(branch.elseNodes());
                    delivered += Math.min(thenRun.delivered(), elseRun.delivered());
                    stock += Math.min(thenRun.stock(), elseRun.stock());
                }
                // A repeat evaluates `until` before the body: the body may run zero times, so it adds nothing.
                case PlanNode.Repeat repeat -> {}
            }
        }
        return new Outcome(delivered, stock);
    }

    private Step step(QueuedStep step) {
        JsonObject args = step.args();
        if (step.tool().equals("give_items")) {
            return new Step(0, ownerCountIn(args), retainIn(args));
        }
        if (producers.contains(step.tool())) {
            return new Step(plannedCount(args), 0, 0);
        }
        return new Step(0, 0, 0);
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
