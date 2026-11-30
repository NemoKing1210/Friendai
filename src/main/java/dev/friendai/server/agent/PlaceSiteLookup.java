package dev.friendai.server.agent;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.agent.autonomy.WorkConflict;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.places.minecraft.PlaceService;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceNames;
import java.util.Optional;

/**
 * Where one companion's job arguments point in the world, read from that companion's own place book.
 *
 * <p>The duplicate guard compares two owners' work, and a place name only means something inside one owner's book.
 * This lookup gives the block behind a job — a {@code go_to_place} name, a tool's {@code place} argument, a
 * {@code near: place:<name>} search origin or an explicit x/y/z triple — so "my home" and "your home" are compared by
 * where they are rather than by what they are called. It reads only the owner's place records and the companion's
 * current dimension; a name that resolves nowhere yields {@code null} and the guard falls back to text.
 */
final class PlaceSiteLookup implements WorkConflict.SiteLookup {
    private final PlaceService places;
    private final CompanionEntity companion;

    PlaceSiteLookup(PlaceService places, CompanionEntity companion) {
        this.places = places;
        this.companion = companion;
    }

    @Override
    public WorkConflict.Site siteOf(String tool, JsonObject args) {
        if (args == null || companion == null) return null;
        Optional<Place> place = namedPlace(args);
        if (place.isPresent()) {
            Place found = place.get();
            return new WorkConflict.Site(
                    found.dimension(),
                    found.anchor().x(),
                    found.anchor().y(),
                    found.anchor().z());
        }
        Coordinates coordinates = coordinates(args);
        return coordinates == null
                ? null
                : new WorkConflict.Site(dimension(), coordinates.x, coordinates.y, coordinates.z);
    }

    private Optional<Place> namedPlace(JsonObject args) {
        String name = text(args, "name");
        if (name.isEmpty()) name = text(args, "place");
        if (name.isEmpty()) {
            name = PlaceNames.fromNear(text(args, "near")).orElse("");
        }
        if (name.isEmpty()) return Optional.empty();
        return places.book(companion).find(name, dimension());
    }

    /** An explicit x/y/z triple, which names a block without any place record. */
    private static Coordinates coordinates(JsonObject args) {
        Integer x = integer(args, "x");
        Integer y = integer(args, "y");
        Integer z = integer(args, "z");
        return x == null || y == null || z == null ? null : new Coordinates(x, y, z);
    }

    private static Integer integer(JsonObject args, String key) {
        JsonElement value = args.get(key);
        if (value == null || value.isJsonNull() || !value.isJsonPrimitive()) return null;
        return value.getAsJsonPrimitive().isNumber() ? value.getAsInt() : null;
    }

    private static String text(JsonObject args, String key) {
        JsonElement value = args.get(key);
        return value == null || value.isJsonNull() || !value.isJsonPrimitive()
                ? ""
                : value.getAsString().strip();
    }

    private String dimension() {
        return companion.level().dimension().identifier().toString();
    }

    private record Coordinates(int x, int y, int z) {}
}
