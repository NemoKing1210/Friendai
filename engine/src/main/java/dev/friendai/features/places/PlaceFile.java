package dev.friendai.features.places;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.friendai.features.construction.base.BasePlan;
import dev.friendai.foundation.persistence.UnsupportedStoreVersionException;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.foundation.places.PlaceLimits;
import dev.friendai.foundation.places.PlaceNames;
import dev.friendai.foundation.places.PlaceSource;
import dev.friendai.foundation.spatial.Pos;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Versioned persistence DTO for one owner's places. {@link #decode} routes every record through the
 * {@link Place} constructor, so a loaded place passes exactly the checks a live one does, and then rejects the
 * structural damage a constructor cannot see: a wrong version, duplicate ids, a non-monotonic {@code nextId} and
 * a name or alias claimed by two places of the same dimension. A violation is an
 * {@link IllegalArgumentException}; the store backs the file up and starts empty.
 */
public final class PlaceFile {
    public static final int CURRENT_VERSION = 3;

    private static final Gson GSON = new GsonBuilder().serializeNulls().create();

    private int version;
    private long nextId;
    private long nextBaseId;
    private List<Record> places;
    private List<BasePlan> bases;

    private PlaceFile() {}

    PlaceFile(long nextId, List<Record> places) {
        this(nextId, 1, places, List.of());
    }

    PlaceFile(long nextId, long nextBaseId, List<Record> places, List<BasePlan> bases) {
        this.version = CURRENT_VERSION;
        this.nextId = nextId;
        this.nextBaseId = nextBaseId;
        this.places = new ArrayList<>(places);
        this.bases = new ArrayList<>(bases);
    }

    /** The file for {@code registry}, in id order. */
    public static PlaceFile encode(PlaceRegistry registry) {
        return Objects.requireNonNull(registry, "registry").snapshot();
    }

    /** Decodes one owner's file, bounded and validated; never returns a partially loaded registry. */
    public static PlaceRegistry decode(String json, PlaceLimits limits) {
        Objects.requireNonNull(limits, "limits");
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("A place file cannot be empty.");
        }
        if (json.getBytes(StandardCharsets.UTF_8).length > limits.maxFileBytes()) {
            throw new IllegalArgumentException("A place file exceeds " + limits.maxFileBytes() + " bytes.");
        }
        PlaceFile parsed;
        try {
            parsed = GSON.fromJson(json, PlaceFile.class);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("A place file is not valid JSON.", e);
        }
        if (parsed == null) {
            throw new IllegalArgumentException("A place file cannot be empty.");
        }
        return decode(parsed, limits);
    }

    /** Restores a registry from an in-memory snapshot, validating it exactly like a file. */
    public static PlaceRegistry decode(PlaceFile file, PlaceLimits limits) {
        return PlaceRegistry.restore(file, limits);
    }

    public String toJson() {
        return GSON.toJson(this);
    }

    /** Conservative worst-case UTF-8 JSON size for one places snapshot. */
    public long estimatedEncodedBytes() {
        long bytes = 128;
        if (places == null) return bytes;
        for (Record record : places) {
            if (record == null) continue;
            bytes += 256
                    + textBytes(record.name)
                    + textBytes(record.kind)
                    + textBytes(record.label)
                    + textBytes(record.dimension)
                    + textBytes(record.source)
                    + textBytes(record.author)
                    + textBytes(record.note);
            if (record.aliases != null) {
                for (String alias : record.aliases) bytes += textBytes(alias) + 2;
            }
        }
        return bytes;
    }

    private static long textBytes(String text) {
        return text == null ? 4L : 2L + 6L * text.length();
    }

    public void validate(PlaceLimits limits) {
        validated(limits);
    }

    long nextId() {
        return nextId;
    }

    /** Validates every record and materializes it as a {@link Place}. */
    List<Place> validated(PlaceLimits limits) {
        Objects.requireNonNull(limits, "limits");
        if (version <= 0 || version < 2) {
            throw new IllegalArgumentException("A place file needs a supported version.");
        }
        if (version > CURRENT_VERSION) {
            throw new UnsupportedStoreVersionException();
        }
        if (version == 2) {
            nextBaseId = 1;
            bases = List.of();
        }
        if (places == null) {
            throw new IllegalArgumentException("A place file needs a places list.");
        }
        if (places.size() > limits.maxPlaces()) {
            throw new IllegalArgumentException(
                    "A place file holds " + places.size() + " places, max " + limits.maxPlaces() + ".");
        }
        if (nextId < 1) {
            throw new IllegalArgumentException("A place file needs a positive nextId.");
        }
        List<Place> parsed = new ArrayList<>(places.size());
        Set<Long> ids = new HashSet<>();
        Map<String, Long> keys = new LinkedHashMap<>();
        long largestId = 0;
        for (Record record : places) {
            if (record == null) {
                throw new IllegalArgumentException("A place file holds a null record.");
            }
            Place place = record.toPlace();
            if (!ids.add(place.id())) {
                throw new IllegalArgumentException("Duplicate place id [" + place.id() + "].");
            }
            checkLimits(place, limits);
            if (place.createdTick() < 0
                    || place.updatedTick() < place.createdTick()
                    || place.lastVisitTick() < 0
                    || place.visits() < 0) {
                throw new IllegalArgumentException("Place #" + place.id() + " has invalid ticks or visits.");
            }
            claim(keys, place.name(), place);
            for (String alias : place.aliases()) {
                claim(keys, alias, place);
            }
            largestId = Math.max(largestId, place.id());
            parsed.add(place);
        }
        if (nextId <= largestId) {
            throw new IllegalArgumentException(
                    "nextId " + nextId + " must exceed the largest place id " + largestId + ".");
        }
        return List.copyOf(parsed);
    }

    long nextBaseId() {
        return nextBaseId;
    }

    /** Validates stored base plans; version 2 files carry none and migrate to an empty list. */
    List<BasePlan> validatedBases(PlaceLimits limits) {
        if (bases == null) return List.of();
        if (bases.size() > limits.maxPlaces()) {
            throw new IllegalArgumentException(
                    "A place file holds " + bases.size() + " bases, max " + limits.maxPlaces() + ".");
        }
        if (nextBaseId < 1) throw new IllegalArgumentException("A place file needs a positive nextBaseId.");
        List<BasePlan> parsed = new ArrayList<>(bases.size());
        Set<Long> ids = new HashSet<>();
        long largest = 0;
        for (BasePlan base : bases) {
            if (base == null) throw new IllegalArgumentException("A place file holds a null base.");
            if (base.id() < 1 || !ids.add(base.id())) {
                throw new IllegalArgumentException("Duplicate or invalid base id [" + base.id() + "].");
            }
            if (base.name().isBlank() || base.dimension().isBlank()) {
                throw new IllegalArgumentException("Base #" + base.id() + " needs a name and dimension.");
            }
            if (base.radius() < 1 || base.radius() > 512) {
                throw new IllegalArgumentException("Base #" + base.id() + " has an invalid radius.");
            }
            Set<String> facilityNames = new HashSet<>();
            for (BasePlan.Facility facility : base.facilities()) {
                if (facility == null || facility.name().isBlank()) {
                    throw new IllegalArgumentException("Base #" + base.id() + " has an unnamed facility.");
                }
                if (!facilityNames.add(facility.name().toLowerCase(java.util.Locale.ROOT))) {
                    throw new IllegalArgumentException("Base #" + base.id() + " repeats facility " + facility.name());
                }
            }
            largest = Math.max(largest, base.id());
            parsed.add(base);
        }
        if (nextBaseId <= largest) {
            throw new IllegalArgumentException(
                    "nextBaseId " + nextBaseId + " must exceed the largest base id " + largest + ".");
        }
        return List.copyOf(parsed);
    }

    private static void claim(Map<String, Long> keys, String name, Place place) {
        String key = PlaceNames.key(name, place.dimension());
        Long owner = keys.putIfAbsent(key, place.id());
        if (owner != null && owner.longValue() != place.id()) {
            throw new IllegalArgumentException("'" + name + "' names places [" + owner + "] and [" + place.id()
                    + "] in " + place.dimension() + ".");
        }
    }

    private static void checkLimits(Place place, PlaceLimits limits) {
        if (place.name().length() > limits.maxNameChars()) {
            throw new IllegalArgumentException(
                    "Place #" + place.id() + " has a name longer than " + limits.maxNameChars() + " chars.");
        }
        if (place.label().length() > PlaceLimits.LABEL_MAX) {
            throw new IllegalArgumentException(
                    "Place #" + place.id() + " has a label longer than " + PlaceLimits.LABEL_MAX + " chars.");
        }
        if (place.aliases().size() > limits.maxAliases()) {
            throw new IllegalArgumentException(
                    "Place #" + place.id() + " has more than " + limits.maxAliases() + " aliases.");
        }
        for (String alias : place.aliases()) {
            if (alias.length() > limits.maxNameChars()) {
                throw new IllegalArgumentException(
                        "Place #" + place.id() + " has an alias longer than " + limits.maxNameChars() + " chars.");
            }
        }
        if (place.note().length() > limits.maxNoteChars()) {
            throw new IllegalArgumentException(
                    "Place #" + place.id() + " has a note longer than " + limits.maxNoteChars() + " chars.");
        }
    }

    /** One stored place; field names and order mirror the file format. */
    public static final class Record {
        private long id;
        private String name;
        private String kind;
        private String label;
        private String dimension;
        private int x;
        private int y;
        private int z;
        private int radius;
        private Integer below;
        private Integer above;
        private List<String> aliases;
        private String source;
        private String author;
        private long created;
        private long updated;
        private long lastVisit;
        private int visits;
        private String note;

        public Record() {}

        private Record(Place place) {
            this.id = place.id();
            this.name = place.name();
            this.kind = place.kind().name();
            this.label = place.label();
            this.dimension = place.dimension();
            this.x = place.anchor().x();
            this.y = place.anchor().y();
            this.z = place.anchor().z();
            this.radius = place.radius();
            this.below = place.below();
            this.above = place.above();
            this.aliases = new ArrayList<>(place.aliases());
            this.source = place.source().name();
            this.author = place.author() == null ? null : place.author().toString();
            this.created = place.createdTick();
            this.updated = place.updatedTick();
            this.lastVisit = place.lastVisitTick();
            this.visits = place.visits();
            this.note = place.note();
        }

        static Record of(Place place) {
            return new Record(place);
        }

        Place toPlace() {
            int bandBelow = below == null ? Place.defaultBelow(radius) : below;
            int bandAbove = above == null ? Place.defaultAbove(radius) : above;
            return new Place(
                    id,
                    name,
                    kind(),
                    label,
                    dimension,
                    new Pos(x, y, z),
                    radius,
                    aliases == null ? Set.of() : new LinkedHashSet<>(aliases),
                    source(),
                    author(),
                    created,
                    updated,
                    lastVisit,
                    visits,
                    note,
                    bandBelow,
                    bandAbove);
        }

        private PlaceKind kind() {
            if (kind == null) {
                throw new IllegalArgumentException("A place needs a kind.");
            }
            try {
                return PlaceKind.valueOf(kind.strip());
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Unknown place kind: " + kind + ".", e);
            }
        }

        private PlaceSource source() {
            if (source == null) {
                throw new IllegalArgumentException("A place needs a source.");
            }
            try {
                return PlaceSource.valueOf(source.strip());
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Unknown place source: " + source + ".", e);
            }
        }

        private UUID author() {
            if (author == null) {
                return null;
            }
            try {
                return UUID.fromString(author.strip());
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Invalid place author: " + author + ".", e);
            }
        }
    }
}
