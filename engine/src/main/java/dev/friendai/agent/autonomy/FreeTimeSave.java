package dev.friendai.agent.autonomy;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** JSON payload for a {@link FreeTime}; the owner record supplies its format version. */
public final class FreeTimeSave {
    static final int MAX_INPUT = 32 * 1024;

    private FreeTimeSave() {}

    public static String encode(FreeTime state) {
        JsonObject root = new JsonObject();
        root.addProperty("on", state.on());
        root.addProperty("origin", state.origin().name());
        root.addProperty("wish", state.wish());
        root.addProperty("since", state.sinceMillis());
        root.addProperty("awaiting", state.awaitingChoice());
        root.addProperty("nextShift", state.nextShiftId());
        if (state.shift() != null) {
            root.add("shift", shift(state.shift()));
        }
        if (!state.companionShifts().isEmpty()) {
            JsonArray shifts = new JsonArray();
            for (Shift active : state.companionShifts().values()) {
                shifts.add(shift(active));
            }
            root.add("shifts", shifts);
        }
        if (!state.awaitingCompanions().isEmpty()) {
            JsonArray awaiting = new JsonArray();
            for (CompanionId companion : state.awaitingCompanions()) {
                awaiting.add(companion.toString());
            }
            root.add("awaitingCompanions", awaiting);
        }
        JsonArray history = new JsonArray();
        for (ShiftRecord r : state.history()) {
            JsonObject o = new JsonObject();
            o.addProperty("id", r.id());
            o.addProperty("goal", r.goal());
            o.addProperty("need", r.need().name());
            o.addProperty("success", r.success());
            o.addProperty("summary", r.summary());
            o.addProperty("ended", r.endedMillis());
            o.addProperty("stops", r.stopWhen().name());
            history.add(o);
        }
        root.add("history", history);
        root.add("lessons", strings(state.lessons()));
        JsonObject cooldowns = new JsonObject();
        state.cooldownUntil().forEach((need, until) -> cooldowns.addProperty(need.name(), until));
        root.add("cooldowns", cooldowns);
        JsonObject companionCooldowns = new JsonObject();
        state.companionCooldowns().forEach((companion, needs) -> {
            JsonObject body = new JsonObject();
            needs.forEach((need, until) -> body.addProperty(need.name(), until));
            companionCooldowns.add(companion.toString(), body);
        });
        root.add("companionCooldowns", companionCooldowns);
        JsonObject development = new JsonObject();
        state.development().forEach((companion, milestone) -> {
            JsonObject row = new JsonObject();
            row.addProperty("id", milestone.milestoneId());
            row.addProperty("started", milestone.startedMillis());
            row.addProperty("next", milestone.nextStep());
            row.addProperty("blocker", milestone.blocker());
            development.add(companion.toString(), row);
        });
        if (!development.isEmpty()) root.add("development", development);
        if (state.priority() != FreeTimePriority.NONE) {
            root.addProperty("priority", state.priority().name());
        }
        root.add("away", strings(state.away()));
        return root.toString();
    }

    /** The state, or empty when the text is missing, from another version, oversized or broken. */
    public static Optional<FreeTime> decode(String saved) {
        if (saved == null || saved.length() > MAX_INPUT) {
            return Optional.empty();
        }
        try {
            JsonObject root = JsonParser.parseString(saved).getAsJsonObject();
            List<ShiftRecord> history = new ArrayList<>();
            for (JsonElement e : root.getAsJsonArray("history")) {
                // One malformed history row drops only itself; the rest of the free-time state still restores.
                try {
                    if (!e.isJsonObject()) continue;
                    JsonObject o = e.getAsJsonObject();
                    history.add(new ShiftRecord(
                            o.get("id").getAsLong(),
                            o.get("goal").getAsString(),
                            NeedKind.valueOf(o.get("need").getAsString()),
                            o.get("success").getAsBoolean(),
                            o.get("summary").getAsString(),
                            o.get("ended").getAsLong(),
                            o.has("stops")
                                    ? ShiftStopWhen.valueOf(o.get("stops").getAsString())
                                    : ShiftStopWhen.DONE));
                } catch (RuntimeException badRow) {
                    // Skip this row only.
                }
            }
            Map<NeedKind, Long> cooldowns = new EnumMap<>(NeedKind.class);
            for (Map.Entry<String, JsonElement> e :
                    root.getAsJsonObject("cooldowns").entrySet()) {
                try {
                    cooldowns.put(NeedKind.valueOf(e.getKey()), e.getValue().getAsLong());
                } catch (RuntimeException badRow) {
                    // Skip this row only.
                }
            }
            Map<CompanionId, Map<NeedKind, Long>> companionCooldowns = new java.util.LinkedHashMap<>();
            if (root.has("companionCooldowns") && root.get("companionCooldowns").isJsonObject()) {
                for (Map.Entry<String, JsonElement> entry :
                        root.getAsJsonObject("companionCooldowns").entrySet()) {
                    CompanionId companion = CompanionId.parse(entry.getKey()).orElse(null);
                    if (companion == null || !entry.getValue().isJsonObject()) continue;
                    Map<NeedKind, Long> needs = new EnumMap<>(NeedKind.class);
                    for (Map.Entry<String, JsonElement> e :
                            entry.getValue().getAsJsonObject().entrySet()) {
                        try {
                            needs.put(NeedKind.valueOf(e.getKey()), e.getValue().getAsLong());
                        } catch (RuntimeException badRow) {
                            // Skip this row only.
                        }
                    }
                    companionCooldowns.put(companion, needs);
                }
            }
            Map<CompanionId, Shift> shifts = new java.util.LinkedHashMap<>();
            if (root.has("shifts") && root.get("shifts").isJsonArray()) {
                for (JsonElement element : root.getAsJsonArray("shifts")) {
                    if (element != null && element.isJsonObject()) {
                        try {
                            Shift active = shift(element.getAsJsonObject());
                            if (active.companion() != null) shifts.put(active.companion(), active);
                        } catch (RuntimeException badRow) {
                            // Skip this shift only; the owner-level state is unaffected.
                        }
                    }
                }
            }
            java.util.Set<CompanionId> awaitingCompanions = new java.util.LinkedHashSet<>();
            if (root.has("awaitingCompanions") && root.get("awaitingCompanions").isJsonArray()) {
                for (JsonElement element : root.getAsJsonArray("awaitingCompanions")) {
                    if (element != null
                            && element.isJsonPrimitive()
                            && element.getAsJsonPrimitive().isString()) {
                        CompanionId.parse(element.getAsString()).ifPresent(awaitingCompanions::add);
                    }
                }
            }
            Map<CompanionId, DevelopmentPlan.State> development = new java.util.LinkedHashMap<>();
            if (root.has("development") && root.get("development").isJsonObject()) {
                for (Map.Entry<String, JsonElement> entry :
                        root.getAsJsonObject("development").entrySet()) {
                    CompanionId companion = CompanionId.parse(entry.getKey()).orElse(null);
                    if (companion == null || !entry.getValue().isJsonObject()) continue;
                    try {
                        JsonObject row = entry.getValue().getAsJsonObject();
                        DevelopmentPlan.State state = new DevelopmentPlan.State(
                                row.get("id").getAsString(),
                                row.get("started").getAsLong(),
                                row.has("next") ? row.get("next").getAsString() : "",
                                row.has("blocker") ? row.get("blocker").getAsString() : "");
                        if (state.active()) development.put(companion, state);
                    } catch (RuntimeException badRow) {
                        // Skip this milestone only; the rest of the free-time state still restores.
                    }
                }
            }
            FreeTimePriority priority = FreeTimePriority.NONE;
            if (root.has("priority") && root.get("priority").isJsonPrimitive()) {
                priority = FreeTimePriority.parse(root.get("priority").getAsString())
                        .orElse(FreeTimePriority.NONE);
            }
            return Optional.of(new FreeTime(
                    root.get("on").getAsBoolean(),
                    FreeTime.Origin.valueOf(root.get("origin").getAsString()),
                    root.get("wish").getAsString(),
                    root.get("since").getAsLong(),
                    root.has("shift") ? shift(root.getAsJsonObject("shift")) : null,
                    root.get("awaiting").getAsBoolean(),
                    root.get("nextShift").getAsLong(),
                    history,
                    strings(root.getAsJsonArray("lessons")),
                    cooldowns,
                    strings(root.getAsJsonArray("away")),
                    shifts,
                    awaitingCompanions,
                    companionCooldowns,
                    development,
                    priority));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private static JsonObject shift(Shift s) {
        JsonObject o = new JsonObject();
        o.addProperty("id", s.id());
        o.addProperty("goal", s.goal());
        o.add("criteria", strings(s.criteria()));
        o.addProperty("why", s.why());
        o.addProperty("plan", s.planId());
        if (s.companion() != null) o.addProperty("companion", s.companion().toString());
        o.addProperty("started", s.startedMillis());
        o.addProperty("deadline", s.deadlineMillis());
        o.addProperty("reflex", s.reflex());
        o.addProperty("need", s.need().name());
        o.addProperty("purpose", s.purpose());
        o.addProperty("budget", s.budget());
        o.addProperty("stops", s.stopWhen().name());
        return o;
    }

    private static Shift shift(JsonObject o) {
        NeedKind need = NeedKind.valueOf(o.get("need").getAsString());
        long started = o.get("started").getAsLong();
        long deadline = o.get("deadline").getAsLong();
        return new Shift(
                o.get("id").getAsLong(),
                o.get("goal").getAsString(),
                strings(o.getAsJsonArray("criteria")),
                o.get("why").getAsString(),
                o.get("plan").getAsLong(),
                started,
                deadline,
                o.get("reflex").getAsBoolean(),
                need,
                o.has("purpose") ? o.get("purpose").getAsString() : ShiftContract.purpose(need),
                o.has("budget") ? o.get("budget").getAsString() : ShiftContract.budget(started, deadline),
                o.has("stops") ? ShiftStopWhen.valueOf(o.get("stops").getAsString()) : ShiftStopWhen.DONE,
                o.has("companion")
                        ? CompanionId.parse(o.get("companion").getAsString()).orElseThrow()
                        : null);
    }

    private static JsonArray strings(List<String> values) {
        JsonArray array = new JsonArray();
        values.forEach(array::add);
        return array;
    }

    private static List<String> strings(JsonArray array) {
        List<String> out = new ArrayList<>();
        for (JsonElement e : array) {
            if (e != null && e.isJsonPrimitive()) out.add(e.getAsString());
        }
        return out;
    }
}
