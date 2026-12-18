package dev.friendai.features.instructions;

import com.google.gson.*;
import java.util.*;

/** Portable editable fields only. Metadata supplied by imports is discarded. */
public final class SkillTransfer {
    private static final Gson GSON = new Gson();

    private SkillTransfer() {}

    public static SkillDraft read(String json) {
        if (json == null) throw new IllegalArgumentException("skill input is missing.");
        if (json.length() > 32768) {
            throw new IllegalArgumentException("skill input is too large (at most 32768 characters).");
        }
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(json);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("skill input must be valid JSON.");
        }
        if (parsed == null || !parsed.isJsonObject()) {
            throw new IllegalArgumentException("skill input must be a JSON object.");
        }
        JsonObject o = parsed.getAsJsonObject();
        return new SkillDraft(
                string(o, "name"),
                string(o, "description"),
                string(o, "body"),
                !o.has("enabled") || bool(o, "enabled"),
                o.has("alwaysOn") && bool(o, "alwaysOn"),
                kinds(o),
                strings(o, "triggers"),
                strings(o, "tags"),
                o.has("includeProfile") && bool(o, "includeProfile"));
    }

    public static String write(InstructionSkill skill) {
        return write(skill.draft());
    }

    /** Portable, flat representation of an editable draft; re-read through {@link #read(String)}. */
    public static String write(SkillDraft draft) {
        return GSON.toJson(draft);
    }

    private static String string(JsonObject o, String name) {
        if (!o.has(name) || o.get(name).isJsonNull()) return "";
        JsonElement value = o.get(name);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(name + " must be a string.");
        }
        return value.getAsString();
    }

    private static boolean bool(JsonObject o, String name) {
        JsonElement value = o.get(name);
        if (value == null || value.isJsonNull()) return false;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException(name + " must be true or false.");
        }
        return value.getAsBoolean();
    }

    private static List<String> strings(JsonObject o, String name) {
        if (!o.has(name) || o.get(name).isJsonNull()) return List.of();
        JsonElement value = o.get(name);
        if (!value.isJsonArray()) {
            throw new IllegalArgumentException(name + " must be an array of strings.");
        }
        JsonArray a = value.getAsJsonArray();
        if (a.size() > 12) {
            throw new IllegalArgumentException(name + " may contain at most 12 entries.");
        }
        List<String> result = new ArrayList<>();
        for (JsonElement element : a) {
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException(name + " entries must be strings.");
            }
            result.add(element.getAsString());
        }
        return result;
    }

    private static Set<InstructionSkill.Kind> kinds(JsonObject o) {
        if (!o.has("turnKinds") || o.get("turnKinds").isJsonNull()) return Set.of();
        JsonElement value = o.get("turnKinds");
        if (!value.isJsonArray()) {
            throw new IllegalArgumentException("turnKinds must be an array of strings.");
        }
        JsonArray a = value.getAsJsonArray();
        if (a.size() > 6) {
            throw new IllegalArgumentException("turnKinds may contain at most 6 values.");
        }
        Set<InstructionSkill.Kind> result = EnumSet.noneOf(InstructionSkill.Kind.class);
        for (JsonElement element : a) {
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("turnKinds entries must be strings.");
            }
            try {
                result.add(InstructionSkill.Kind.valueOf(element.getAsString().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException unknown) {
                throw new IllegalArgumentException("turnKinds contains an unknown kind; allowed: "
                        + Arrays.toString(InstructionSkill.Kind.values()));
            }
        }
        return result;
    }
}
