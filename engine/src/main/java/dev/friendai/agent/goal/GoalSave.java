package dev.friendai.agent.goal;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.execution.queue.CommittedEvent;
import dev.friendai.execution.queue.Guard;
import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** JSON payload for a {@link GoalBoard}; the owner record supplies its format version. */
public final class GoalSave {
    static final int MAX_INPUT = 32 * 1024;

    private GoalSave() {}

    public static String encode(GoalBoard board) {
        JsonObject root = new JsonObject();
        root.addProperty("nextId", board.nextId());
        JsonArray array = new JsonArray();
        // Live goals first, then the kept finished ones: status already says which is which, so an older build
        // reading this record simply drops the finished tail it used to drop anyway.
        List<Goal> saved = new ArrayList<>(board.all());
        saved.addAll(board.finished());
        for (Goal goal : saved) {
            JsonObject g = new JsonObject();
            g.addProperty("id", goal.id());
            g.addProperty("text", goal.text());
            g.addProperty("status", goal.status().name());
            g.addProperty("plan", goal.planId());
            g.addProperty("replans", goal.replans());
            g.addProperty("created", goal.createdTick());
            g.addProperty("background", goal.background());
            g.addProperty("deadline", goal.deadlineTick());
            if (goal.planOwner() != null)
                g.addProperty("planOwner", goal.planOwner().toString());
            if (!goal.order().isEmpty()) g.addProperty("order", goal.order());
            if (!goal.sites().isEmpty()) {
                JsonArray sites = new JsonArray();
                for (OrderIntent.BuildNeed site : goal.sites()) {
                    JsonObject o = new JsonObject();
                    o.addProperty("structure", site.structure());
                    JsonArray parts = new JsonArray();
                    site.parts().forEach(parts::add);
                    o.add("parts", parts);
                    o.addProperty("x", site.x());
                    o.addProperty("y", site.y());
                    o.addProperty("z", site.z());
                    if (site.bindsDimension()) o.addProperty("dimension", site.dimension());
                    sites.add(o);
                }
                g.add("sites", sites);
            }
            if (goal.stage() != null) g.add("stage", goal.stage().toJson());
            JsonArray lessons = new JsonArray();
            goal.lessons().forEach(lessons::add);
            g.add("lessons", lessons);
            JsonArray criteria = new JsonArray();
            for (Criterion c : goal.criteria()) {
                JsonObject o = new JsonObject();
                o.addProperty("text", c.text());
                c.check().ifPresent(guard -> o.add("check", guard.toJson()));
                criteria.add(o);
            }
            g.add("criteria", criteria);
            array.add(g);
        }
        root.add("goals", array);
        JsonArray events = new JsonArray();
        for (var entry : board.committedEvents().entrySet()) {
            for (CommittedEvent event : entry.getValue()) {
                JsonObject row = event.toJson();
                row.addProperty("goal", entry.getKey());
                events.add(row);
            }
        }
        if (!events.isEmpty()) root.add("committed", events);
        if (!board.retainedGoalIds().isEmpty()) {
            JsonArray retained = new JsonArray();
            board.retainedGoalIds().stream().sorted().forEach(retained::add);
            root.add("retained", retained);
        }
        return root.toString();
    }

    private static List<OrderIntent.BuildNeed> readSites(JsonObject goal) {
        if (!goal.has("sites") || !goal.get("sites").isJsonArray()) return List.of();
        List<OrderIntent.BuildNeed> sites = new ArrayList<>();
        for (JsonElement element : goal.getAsJsonArray("sites")) {
            JsonObject o = element.getAsJsonObject();
            java.util.Set<String> parts = new java.util.LinkedHashSet<>();
            if (o.has("parts") && o.get("parts").isJsonArray()) {
                for (JsonElement part : o.getAsJsonArray("parts")) parts.add(part.getAsString());
            }
            sites.add(new OrderIntent.BuildNeed(
                    o.has("structure") ? o.get("structure").getAsString() : "",
                    parts,
                    o.get("x").getAsInt(),
                    o.get("y").getAsInt(),
                    o.get("z").getAsInt(),
                    // A goal saved before sites carried their world simply has no dimension.
                    o.has("dimension") && o.get("dimension").isJsonPrimitive()
                            ? o.get("dimension").getAsString()
                            : ""));
        }
        return sites;
    }

    /** The board, or empty when the text is missing, from another version, oversized or broken. */
    public static Optional<GoalBoard> decode(String saved, int maxBackground, int maxReplans) {
        if (saved == null || saved.length() > MAX_INPUT) {
            return Optional.empty();
        }
        try {
            JsonObject root = JsonParser.parseString(saved).getAsJsonObject();
            List<Goal> goals = new ArrayList<>();
            for (JsonElement element : root.getAsJsonArray("goals")) {
                JsonObject g = element.getAsJsonObject();
                List<String> lessons = new ArrayList<>();
                for (JsonElement l : g.getAsJsonArray("lessons")) {
                    lessons.add(l.getAsString());
                }
                List<Criterion> criteria = new ArrayList<>();
                for (JsonElement c : g.getAsJsonArray("criteria")) {
                    JsonObject o = c.getAsJsonObject();
                    Optional<Guard> check = o.has("check") && o.get("check").isJsonObject()
                            ? Guard.parse(o.getAsJsonObject("check"))
                            : Optional.empty();
                    criteria.add(new Criterion(o.get("text").getAsString(), check));
                }
                goals.add(new Goal(
                        g.get("id").getAsLong(),
                        g.get("text").getAsString(),
                        criteria,
                        GoalStatus.valueOf(g.get("status").getAsString()),
                        g.get("plan").getAsLong(),
                        g.get("replans").getAsInt(),
                        lessons,
                        g.get("created").getAsLong(),
                        g.get("background").getAsBoolean(),
                        // Files written before the deadline existed simply have no deadline.
                        g.has("deadline") ? g.get("deadline").getAsLong() : 0L,
                        // Files written before the original order was kept are treated as having no contract.
                        g.has("order") ? g.get("order").getAsString() : "",
                        // A goal saved before build places were recorded simply has none yet.
                        readSites(g),
                        // A goal saved before the owning companion was kept leaves the number to the acting body.
                        g.has("planOwner")
                                ? CompanionId.parse(g.get("planOwner").getAsString())
                                        .orElse(null)
                                : null,
                        // A goal saved before stages existed, or with a broken stage, simply carries no stage.
                        g.has("stage") && g.get("stage").isJsonObject()
                                ? GoalStage.fromJson(g.getAsJsonObject("stage")).orElse(null)
                                : null));
            }
            java.util.Map<Long, List<CommittedEvent>> events = new java.util.LinkedHashMap<>();
            if (root.has("committed") && root.get("committed").isJsonArray()) {
                for (JsonElement element : root.getAsJsonArray("committed")) {
                    if (!element.isJsonObject()) continue;
                    JsonObject row = element.getAsJsonObject();
                    if (!row.has("goal") || !row.get("goal").isJsonPrimitive()) continue;
                    long goal = row.get("goal").getAsLong();
                    try {
                        CommittedEvent event = new CommittedEvent(
                                CommittedEvent.Kind.valueOf(row.get("kind").getAsString()),
                                row.get("dimension").getAsString(),
                                row.get("x").getAsInt(),
                                row.get("y").getAsInt(),
                                row.get("z").getAsInt(),
                                row.get("tick").getAsLong());
                        events.computeIfAbsent(goal, ignored -> new ArrayList<>())
                                .add(event);
                    } catch (RuntimeException invalid) {
                        // One malformed record must not discard the whole goal board.
                    }
                }
            }
            java.util.Set<Long> retained = new java.util.LinkedHashSet<>();
            if (root.has("retained") && root.get("retained").isJsonArray()) {
                for (JsonElement row : root.getAsJsonArray("retained")) {
                    if (row != null && row.isJsonPrimitive()) retained.add(row.getAsLong());
                }
            }
            long nextId = root.has("nextId") ? root.get("nextId").getAsLong() : 1;
            return Optional.of(GoalBoard.restore(maxBackground, maxReplans, nextId, goals, events, retained));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }
}
