package dev.friendai.agent.goal;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.execution.queue.Guard;
import java.util.Optional;

/**
 * One bounded stage of an owner goal: what the stage is meant to achieve and the live world fact that proves it done.
 *
 * <p>A stage only advances on a fact the world can check: the guard is restricted to inventory, block, dimension and
 * hand-over conditions, so a model's claim or a finished plan can never complete a stage on its own.
 */
public record GoalStage(String objective, Guard doneWhen) {
    public static final int MAX_OBJECTIVE = 160;

    public GoalStage {
        objective = clean(objective);
        if (objective.isEmpty()) throw new IllegalArgumentException("a stage needs an objective");
        if (doneWhen == null) throw new IllegalArgumentException("a stage needs a done_when check");
        if (!liveCheckable(doneWhen)) throw new IllegalArgumentException("a stage done_when must be a live fact");
    }

    /** The JSON shape shared by goal saves and planner replies. */
    public JsonObject toJson() {
        JsonObject json = new JsonObject();
        json.addProperty("objective", objective);
        json.add("done_when", doneWhen.toJson());
        return json;
    }

    /** The stage in one JSON object, or empty when it names no objective or no live-checkable done condition. */
    public static Optional<GoalStage> fromJson(JsonObject json) {
        if (json == null) return Optional.empty();
        JsonElement objective = json.get("objective");
        JsonElement doneWhen = json.get("done_when");
        if (objective == null
                || !objective.isJsonPrimitive()
                || !objective.getAsJsonPrimitive().isString()
                || doneWhen == null
                || !doneWhen.isJsonObject()) {
            return Optional.empty();
        }
        String text = clean(objective.getAsString());
        if (text.isEmpty()) return Optional.empty();
        Optional<Guard> guard = Guard.parse(doneWhen.getAsJsonObject());
        if (guard.isEmpty() || !liveCheckable(guard.get())) return Optional.empty();
        return Optional.of(new GoalStage(text, guard.get()));
    }

    /** Whether the guard is decided from live inventory, block, dimension or hand-over facts. */
    public static boolean liveCheckable(Guard guard) {
        if (guard == null) return false;
        return switch (guard) {
            case Guard.HasItem ignored -> true;
            case Guard.InventorySpace ignored -> true;
            case Guard.HandedOver ignored -> true;
            case Guard.PickedUp ignored -> true;
            case Guard.Possesses ignored -> true;
            case Guard.OwnerHasAtLeast ignored -> true;
            case Guard.BlockAt ignored -> true;
            case Guard.BlockWithin ignored -> true;
            case Guard.Committed ignored -> true;
            case Guard.InDimension ignored -> true;
            case Guard.AllOf all -> all.conditions().stream().allMatch(GoalStage::liveCheckable);
            case Guard.AnyOf any -> any.conditions().stream().allMatch(GoalStage::liveCheckable);
            case Guard.Not not -> liveCheckable(not.condition());
            default -> false;
        };
    }

    private static String clean(String text) {
        String single = text == null ? "" : text.strip().replaceAll("\\s+", " ");
        return single.length() > MAX_OBJECTIVE ? single.substring(0, MAX_OBJECTIVE) : single;
    }
}
