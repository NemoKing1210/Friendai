package dev.friendai.infrastructure.config;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/** Production config schemas and their reviewed upgrade paths. Other ConfigStore users remain version-strict. */
public final class ConfigStores {
    // Additive transitions are explicit: field initializers supply missing values after the complete chain runs.
    private static final Consumer<JsonObject> ADDITIVE = json -> {};
    private static final ConfigMigration SERVER = new ConfigMigration(
            3,
            List.of(
                    ADDITIVE, // 3 -> 4: pathing
                    ADDITIVE, // 4 -> 5: chunk loading
                    ADDITIVE, // 5 -> 6: tree felling
                    ADDITIVE, // 6 -> 7: queue limits
                    ADDITIVE, // 7 -> 8: structures and resource expeditions; retain explicit permission choices
                    ADDITIVE, // 8 -> 9: agent
                    ADDITIVE, // 9 -> 10: observation radius; retain explicit radius choices
                    ADDITIVE, // 10 -> 11: places and trading
                    ADDITIVE, // 11 -> 12: autonomy
                    ConfigStores::renamePersona, // 12 -> 13: description and instruction skills
                    ADDITIVE, // 13 -> 14: search escort
                    ADDITIVE, // 14 -> 15: planner attempts
                    ADDITIVE, // 15 -> 16: free-time watchdog
                    ADDITIVE, // 16 -> 17: build pace
                    ADDITIVE, // 17 -> 18: mining drop protection
                    ADDITIVE, // 18 -> 19: transcript retention and memory compaction
                    ADDITIVE, // 19 -> 20: ambient speech, enabled by default
                    ADDITIVE, // 20 -> 21: logging, normal by default
                    ADDITIVE, // 21 -> 22: lexical memory retrieval, off by default
                    ConfigStores::plannerModeAndTimeout, // 22 -> 23: planner mode and a 20 s timeout
                    ADDITIVE, // 23 -> 24: companions per owner, ten by default
                    ADDITIVE, // 24 -> 25: per-profile context window override, automatic by default
                    ADDITIVE, // 25 -> 26: opt-in conversation memory extraction, off by default
                    ADDITIVE, // 26 -> 27: per-profile reasoning effort and opt-in local control intents, off by default
                    ADDITIVE, // 27 -> 28: approved autonomous places and travel limit, unrestricted by default
                    ADDITIVE, // 28 -> 29: autonomous spending floors, empty by default
                    ADDITIVE, // 29 -> 30: opt-in review of inferred conversation facts, off by default
                    ADDITIVE, // 30 -> 31: optional OpenRouter upstream provider preferences, absent by default
                    ConfigStores::renameInitiativeAndFreeTime)); // 31 -> 32: initiative and free-time names
    private static final ConfigMigration CLIENT = new ConfigMigration(
            1,
            List.of(
                    ADDITIVE, // 1 -> 2: optional synthesis, disabled by default
                    ConfigStores::unifyVoice, // 2 -> 3: both historical speech shapes
                    ADDITIVE, // 3 -> 4: movement overlay, disabled by default
                    ADDITIVE, // 4 -> 5: companion outline and mood mark, enabled by default
                    ADDITIVE, // 5 -> 6: streamed replies, enabled by default
                    ConfigStores::disableOutlineByDefault, // 6 -> 7: the outline is off unless asked for
                    ADDITIVE, // 7 -> 8: client logging, normal by default
                    ADDITIVE, // 8 -> 9: hands-free wake word, disabled by default
                    ConfigStores::removeSocialOutline, // 9 -> 10: the outline is stored with the companion
                    ADDITIVE)); // 10 -> 11: speech playback backend, automatic by default

    private ConfigStores() {}

    public static ConfigStore<ServerConfig> server(Path file) {
        return new ConfigStore<>(
                file, ServerConfig.class, ServerConfig::defaults, ServerConfig.VERSION, SERVER, ServerConfig::validate);
    }

    public static ConfigStore<ClientConfig> client(Path file) {
        return new ConfigStore<>(
                file,
                ClientConfig.class,
                ClientConfig::defaults,
                ClientConfig.CURRENT_VERSION,
                CLIENT,
                ClientConfig::validate);
    }

    private static void renamePersona(JsonObject json) {
        JsonObject companion = object(json, "companion");
        move(companion, "persona", companion, "description");
    }

    /**
     * Adds the planner mode and moves the planner timeout from its old 60 s default to the version-23 default of
     * 40. Every stored 60 is rewritten, because the file cannot tell the old default from a deliberate 60; a missing
     * key takes the current default from the field initializer.
     */
    private static void plannerModeAndTimeout(JsonObject json) {
        JsonObject agent = object(json, "agent");
        if (!agent.has("plannerMode")) agent.addProperty("plannerMode", "auto");
        JsonElement timeout = agent.get("plannerTimeoutSec");
        if (timeout != null
                && timeout.isJsonPrimitive()
                && timeout.getAsJsonPrimitive().isNumber()
                && timeout.getAsInt() == 60) {
            agent.addProperty("plannerTimeoutSec", 40);
        }
    }

    /**
     * Drops the stored outline so the new default applies. Version 5 introduced the switch already on, so an older
     * file cannot tell a player's own choice from that old default; the mood mark keeps its own value.
     */
    private static void disableOutlineByDefault(JsonObject json) {
        object(json, "social").remove("outline");
    }

    /** The outline moved into the world's companion preferences, so the client-wide copy is dropped. */
    private static void removeSocialOutline(JsonObject json) {
        object(json, "social").remove("outline");
    }

    private static void unifyVoice(JsonObject json) {
        JsonObject voice = object(json, "voice");
        JsonObject stt = object(voice, "stt");
        for (String field : List.of("enabled", "language", "inputDevice", "maxRecordSec")) {
            move(voice, field, stt, field);
        }
        move(voice, "whisperModel", object(stt, "local"), "model");
        JsonObject tts = object(voice, "tts");
        JsonObject cloud = object(tts, "cloud");
        for (String provider : List.of("openai", "elevenlabs", "yandex")) {
            move(tts, provider, cloud, provider);
        }
        JsonObject local = object(tts, "local");
        JsonElement voiceId = local.get("voice");
        if (voiceId != null
                && voiceId.isJsonPrimitive()
                && voiceId.getAsJsonPrimitive().isString()) {
            String id = voiceId.getAsString();
            if (id.startsWith("vits-piper-")) local.addProperty("voice", id.substring("vits-piper-".length()));
        }
    }

    /**
     * Renames {@code agent.autonomy} to {@code agent.initiative} and the {@code autonomy} section to {@code freeTime};
     * the travel limit under it loses its redundant prefix too. A new name wins conflicts, while unknown fields inside
     * a moved section stay where they are.
     */
    private static void renameInitiativeAndFreeTime(JsonObject json) {
        JsonObject agent = object(json, "agent");
        move(agent, "autonomy", agent, "initiative");
        JsonElement legacy = json.remove("autonomy");
        JsonObject freeTime;
        if (json.has("freeTime")) {
            freeTime = object(json, "freeTime");
        } else if (legacy != null && !legacy.isJsonNull()) {
            freeTime = legacy.getAsJsonObject();
            json.add("freeTime", freeTime);
        } else {
            freeTime = object(json, "freeTime");
        }
        move(freeTime, "freeTimeTravelLimitBlocks", freeTime, "travelLimitBlocks");
    }

    /** A new name wins conflicts; the replaced name is removed so later saves cannot revive it. */
    private static void move(JsonObject from, String oldName, JsonObject to, String newName) {
        JsonElement value = from.remove(oldName);
        if (value != null && !to.has(newName)) to.add(newName, value);
    }

    private static JsonObject object(JsonObject parent, String name) {
        JsonElement value = parent.get(name);
        if (value == null || value.isJsonNull()) {
            JsonObject result = new JsonObject();
            parent.add(name, result);
            return result;
        }
        // Unexpected field types reject the upgrade rather than silently dropping the owner's settings.
        return value.getAsJsonObject();
    }
}
