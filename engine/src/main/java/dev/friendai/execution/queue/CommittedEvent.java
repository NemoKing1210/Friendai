package dev.friendai.execution.queue;

import com.google.gson.JsonObject;
import java.util.Locale;

/**
 * One irreversible event a task observed the world commit, recorded once at the moment it happened so a reloaded
 * objective can recognize it without repeating the effect. The coordinates and dimension are part of its identity:
 * the same point in another world is a different event.
 */
public record CommittedEvent(Kind kind, String dimension, int x, int y, int z, long tick) {
    public enum Kind {
        PORTAL_ACTIVATED,
        DRAGON_DEFEATED
    }

    public static final int MAX_DIMENSION = 128;

    public CommittedEvent {
        if (kind == null) throw new IllegalArgumentException("event kind");
        dimension = dimension == null ? "" : dimension.strip().toLowerCase(Locale.ROOT);
        if (dimension.isBlank() || dimension.length() > MAX_DIMENSION) {
            throw new IllegalArgumentException("event dimension");
        }
        if (x < -30_000_000 || x > 30_000_000 || y < -2048 || y > 2048 || z < -30_000_000 || z > 30_000_000) {
            throw new IllegalArgumentException("event position");
        }
        if (tick < 0) throw new IllegalArgumentException("event tick");
    }

    public boolean matches(Kind kind, String dimension, int x, int y, int z) {
        return this.kind == kind && this.dimension.equals(dimension) && this.x == x && this.y == y && this.z == z;
    }

    public JsonObject toJson() {
        JsonObject json = new JsonObject();
        json.addProperty("kind", kind.name());
        json.addProperty("dimension", dimension);
        json.addProperty("x", x);
        json.addProperty("y", y);
        json.addProperty("z", z);
        json.addProperty("tick", tick);
        return json;
    }

    public static CommittedEvent fromJson(JsonObject json) {
        return new CommittedEvent(
                Kind.valueOf(json.get("kind").getAsString()),
                json.get("dimension").getAsString(),
                json.get("x").getAsInt(),
                json.get("y").getAsInt(),
                json.get("z").getAsInt(),
                json.get("tick").getAsLong());
    }
}
