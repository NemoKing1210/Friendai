package dev.friendai.features.construction;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Validates the optional build {@code generator} argument before a plan or task starts.
 *
 * <p>The supported wire form is a JSON string holding one JSON object (for example
 * {@code "{\"type\":\"platform\",\"width\":3,\"depth\":3}"}); a raw JSON object is normalized to the same string
 * form. Malformed JSON, a scalar, an array, a number, a blank string or a missing value object is a repairable
 * argument error instead of a queued job that blocks at activation. Pure and shared by the tool normalizer and
 * {@code BlueprintResolver} so both paths name the same problem.
 */
public final class GeneratorArg {
    /** The single repairable message every invalid generator shape produces. */
    public static final String ERROR = "generator must be a JSON object";

    private GeneratorArg() {}

    /**
     * Returns a copy of the tool arguments with a valid generator kept in the supported JSON-string form or a raw
     * object encoded to it. Throws {@link IllegalArgumentException} with {@link #ERROR} for an invalid payload.
     */
    public static JsonObject normalize(JsonObject args) {
        JsonObject result = args == null ? new JsonObject() : args.deepCopy();
        if (!result.has("generator") || result.get("generator").isJsonNull()) {
            return result;
        }
        JsonElement value = result.get("generator");
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            if (parseObject(value.getAsString()) == null) {
                throw new IllegalArgumentException(ERROR);
            }
            return result;
        }
        if (value.isJsonObject()) {
            result.addProperty("generator", value.toString());
            return result;
        }
        throw new IllegalArgumentException(ERROR);
    }

    /** Parses a generator JSON string into its object, or null when it is malformed or not one JSON object. */
    public static JsonObject parseObject(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(raw);
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (RuntimeException malformed) {
            return null;
        }
    }
}
