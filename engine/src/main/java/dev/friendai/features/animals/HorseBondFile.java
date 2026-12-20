package dev.friendai.features.animals;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.friendai.foundation.persistence.UnsupportedStoreVersionException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Versioned JSON shape for one owner's companion horse bond. A file newer than {@link #CURRENT_VERSION} is preserved
 * as unsupported; an older, malformed or multi-bond file is corruption because the model allows one horse.
 */
public final class HorseBondFile {
    public static final int CURRENT_VERSION = HorseBond.FORMAT_VERSION;
    public static final int MAX_BYTES = 64 * 1024;
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();

    private int version;
    private List<Record> bonds;

    private HorseBondFile() {}

    HorseBondFile(List<Record> bonds) {
        this.version = CURRENT_VERSION;
        this.bonds = new ArrayList<>(bonds);
    }

    public static HorseBondFile encode(List<HorseBond.Bond> bonds) {
        List<Record> rows = new ArrayList<>();
        for (HorseBond.Bond bond : bonds == null ? List.<HorseBond.Bond>of() : bonds) {
            rows.add(Record.of(bond));
        }
        return new HorseBondFile(rows);
    }

    public static List<HorseBond.Bond> decode(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("A horse bond file cannot be empty.");
        }
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new IllegalArgumentException("A horse bond file exceeds " + MAX_BYTES + " bytes.");
        }
        HorseBondFile parsed;
        try {
            parsed = GSON.fromJson(json, HorseBondFile.class);
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException("A horse bond file is not valid JSON.", failure);
        }
        if (parsed == null) {
            throw new IllegalArgumentException("A horse bond file cannot be empty.");
        }
        return parsed.validated();
    }

    private List<HorseBond.Bond> validated() {
        if (version <= 0 || version > CURRENT_VERSION) {
            if (version > CURRENT_VERSION) throw new UnsupportedStoreVersionException();
            throw new IllegalArgumentException("A horse bond file needs a supported version.");
        }
        if (bonds == null) {
            throw new IllegalArgumentException("A horse bond file needs a bonds list.");
        }
        if (bonds.size() > HorseBond.MAX_BONDS) {
            throw new IllegalArgumentException(
                    "A horse bond file holds " + bonds.size() + " bonds, max " + HorseBond.MAX_BONDS + ".");
        }
        List<HorseBond.Bond> parsed = new ArrayList<>(bonds.size());
        for (Record row : bonds) {
            if (row == null) {
                throw new IllegalArgumentException("A horse bond file holds a null record.");
            }
            parsed.add(row.toBond());
        }
        return List.copyOf(parsed);
    }

    public String toJson() {
        return GSON.toJson(this);
    }

    public long estimatedEncodedBytes() {
        long bytes = 128;
        if (bonds == null) return bytes;
        for (Record row : bonds) {
            if (row == null) continue;
            bytes += 256 + textBytes(row.entity) + textBytes(row.owner) + textBytes(row.dimension);
        }
        return bytes;
    }

    private static long textBytes(String text) {
        return text == null ? 4L : 2L + 6L * text.length();
    }

    private static UUID parseUuid(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Horse bond " + field + " is required.");
        }
        try {
            return UUID.fromString(raw.strip());
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("Horse bond " + field + " is not a UUID: " + raw, failure);
        }
    }

    private static String checkDimension(String raw) {
        String dimension = raw == null ? "" : raw.strip();
        if (dimension.length() > 128) {
            throw new IllegalArgumentException("Horse bond dimension is too long.");
        }
        return dimension;
    }

    /** One stored horse bond; field order mirrors the JSON shape. */
    public static final class Record {
        private String entity;
        private String owner;
        private String dimension;
        private int x;
        private int y;
        private int z;
        private boolean saddled;
        private long updated;

        private Record() {}

        static Record of(HorseBond.Bond bond) {
            Record row = new Record();
            row.entity = bond.entityUuid().toString();
            row.owner = bond.owner().toString();
            row.dimension = bond.dimension();
            row.x = bond.x();
            row.y = bond.y();
            row.z = bond.z();
            row.saddled = bond.saddled();
            row.updated = bond.updatedAtMillis();
            return row;
        }

        HorseBond.Bond toBond() {
            if (updated < 0) {
                throw new IllegalArgumentException("Horse bond updated time cannot be negative.");
            }
            return new HorseBond.Bond(
                    parseUuid(entity, "entity"),
                    parseUuid(owner, "owner"),
                    checkDimension(dimension),
                    x,
                    y,
                    z,
                    saddled,
                    updated);
        }
    }
}
