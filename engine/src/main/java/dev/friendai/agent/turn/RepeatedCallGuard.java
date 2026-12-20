package dev.friendai.agent.turn;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.execution.tool.ToolResult;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Remembers which exact calls failed in this turn, so a model that repeats one cannot run it again and again.
 *
 * <p>A call is identified by its tool name plus its canonical arguments: object keys are sorted, arrays keep their
 * order, and every value keeps its JSON type and exact text, so {@code "1"} (a string) and {@code 1} (a number) or
 * two strings with different quotes are different calls while two spellings of the same request are one key.
 * Arguments that did not parse fall back to their raw text.
 *
 * <p>The first identical repeat still executes — a transient fault is worth one retry — and every later copy reuses
 * the recorded error with a bounded explanation. A successful call that changes the world clears the whole ledger,
 * because the previous failure may no longer describe it; a read-only observation does not, since looking again
 * does not repair a failed action. A changed argument is always a different call.
 */
public final class RepeatedCallGuard {

    /** How many times an identical failing call may execute before its recorded error is reused. */
    public static final int TRANSIENT_RETRIES = 1;

    /** The ledger is bounded so a turn with many distinct failures cannot grow without limit. */
    static final int MAX_TRACKED = 64;

    private static final int MAX_KEY_CHARS = 512;
    private static final int MAX_PRIOR_CHARS = 300;

    private final Map<String, Failure> failures = new LinkedHashMap<>();

    /**
     * The recorded result an identical call must reuse instead of executing, or empty when the call may run.
     *
     * <p>The result is still an error and keeps its place in the provider's ordered tool-result group; the content
     * says why the tool was not invoked and repeats the earlier answer.
     */
    public Optional<ToolResult> blocked(ToolCall call) {
        Failure failure = failures.get(key(call));
        if (failure == null || failure.retries() < TRANSIENT_RETRIES) {
            return Optional.empty();
        }
        return Optional.of(ToolResult.error("not run again: an identical " + call.name() + " call already failed "
                + (TRANSIENT_RETRIES + 1) + " times in this turn, so change its arguments or wait for the world to"
                + " change. Earlier result: " + bounded(failure.result().content())));
    }

    /**
     * Records one executed outcome. An error counts toward the allowance. A success clears every record only when it
     * could have changed what the failed call observed; {@code observation} is true for a read-only tool, whose
     * success leaves the world as it was.
     */
    public void record(ToolCall call, ToolResult result, boolean observation) {
        if (result == null) {
            return;
        }
        if (!result.error()) {
            if (!observation) failures.clear();
            return;
        }
        String key = key(call);
        Failure previous = failures.get(key);
        if (previous == null) {
            if (failures.size() < MAX_TRACKED) {
                failures.put(key, new Failure(result, 0));
            }
            return;
        }
        failures.put(key, new Failure(result, previous.retries() + 1));
    }

    /** Records one executed outcome as if it could change the world; kept for callers without tool metadata. */
    public void record(ToolCall call, ToolResult result) {
        record(call, result, false);
    }

    /** Starts a turn with no memory of an earlier one. */
    public void clear() {
        failures.clear();
    }

    /** How many distinct failing calls the ledger currently holds; for tests and diagnostics. */
    public int tracked() {
        return failures.size();
    }

    /**
     * Tools that only report what is already there. They are grouped together because one group's answer is not
     * evidence that a failed action elsewhere became possible; the world revision is what invalidates a failure.
     */
    private static final Set<String> OBSERVATION_TOOLS = Set.of(
            "look_around",
            "get_inventory",
            "show_inventory",
            "queue_show",
            "plan_help",
            "find_place",
            "look_at",
            "recent_chat",
            "recall",
            "known_trades",
            "team_status",
            "check_container",
            "check_containers",
            "find_trees",
            "find_blocks",
            "find_placed",
            "find_stored_item",
            "player_view",
            "describe_block",
            "survey_area",
            "survey_underground",
            "find_target",
            "find_structure",
            "search_structure",
            "known_resources",
            "read_terrain",
            "terrain_sightings",
            "owner_deaths",
            "blueprint_help",
            "list_blueprints",
            "list_skills",
            "skill_help",
            "logs_search",
            "read_log",
            "memory_overview",
            "get_food_rules",
            "find_traders",
            "inspect_trader",
            "plan_obtain",
            "plan_farm",
            "plan_trade",
            "plan_special",
            "plan_brew",
            "plan_validate");

    /** Whether one tool call only reports facts and cannot change what a failed call would act on. */
    public static boolean observesOnly(String tool) {
        return tool != null && OBSERVATION_TOOLS.contains(tool);
    }

    /**
     * The canonical identity of a call: its name plus sorted-key JSON. A short call keeps its literal text so a log or
     * a test can read it; a long one is reduced to a digest of the whole text rather than a prefix, because two long
     * plans that differ only past the prefix are different calls. Truncating there made a corrected {@code queue_add}
     * or {@code plan_patch} look identical to the failed one and swallowed the correction.
     */
    public static String key(ToolCall call) {
        StringBuilder out = new StringBuilder(64);
        out.append(call.name()).append('\u0000');
        JsonElement arguments = call.arguments();
        if (arguments != null) {
            canonical(arguments, out);
        } else {
            out.append(call.rawArguments() == null ? "" : call.rawArguments());
        }
        if (out.length() <= MAX_KEY_CHARS) {
            return out.toString();
        }
        return call.name() + '\u0000' + digest(out);
    }

    /** SHA-256 over the canonical text as hex, with its length, so a digest can never equal literal call text. */
    private static String digest(CharSequence text) {
        try {
            byte[] bytes = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(text.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(72);
            for (byte value : bytes) {
                hex.append(Character.forDigit((value >> 4) & 0xf, 16));
                hex.append(Character.forDigit(value & 0xf, 16));
            }
            return "sha256:" + hex + ":" + text.length();
        } catch (java.security.NoSuchAlgorithmException e) {
            // Every JVM ships SHA-256; one without it still has to tell two long calls apart.
            return "text:" + text;
        }
    }

    private static void canonical(JsonElement element, StringBuilder out) {
        if (element == null || element.isJsonNull()) {
            out.append("n;");
            return;
        }
        if (element.isJsonObject()) {
            JsonObject object = element.getAsJsonObject();
            var names = new java.util.ArrayList<>(object.keySet());
            java.util.Collections.sort(names);
            out.append('{');
            for (String name : names) {
                // A JSON-quoted, length-prefixed key cannot be confused with a value or with the next name.
                out.append(quoted(name)).append(':');
                canonical(object.get(name), out);
                out.append(';');
            }
            out.append('}');
            return;
        }
        if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            out.append('[');
            for (int i = 0; i < array.size(); i++) {
                canonical(array.get(i), out);
                out.append(';');
            }
            out.append(']');
            return;
        }
        var primitive = element.getAsJsonPrimitive();
        if (primitive.isBoolean()) {
            // A boolean keeps its own tag so true is never read as the string "true".
            out.append('b').append(primitive.getAsBoolean() ? '1' : '0').append(';');
            return;
        }
        if (primitive.isNumber()) {
            // The literal text is kept verbatim, so 1, 1.0 and "1" are three different values.
            out.append('d').append(primitive.getAsString()).append(';');
            return;
        }
        out.append(quoted(primitive.getAsString())).append(';');
    }

    /** A JSON-style quoted string, so an embedded quote or comma cannot merge two values into one key. */
    private static String quoted(String value) {
        StringBuilder out = new StringBuilder(value.length() + 2);
        out.append('s').append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                default -> out.append(c);
            }
        }
        out.append('"');
        return out.toString();
    }

    private static String bounded(String text) {
        String value = text == null ? "" : text.strip();
        return value.length() <= MAX_PRIOR_CHARS ? value : value.substring(0, MAX_PRIOR_CHARS) + "…";
    }

    private record Failure(ToolResult result, int retries) {}
}
