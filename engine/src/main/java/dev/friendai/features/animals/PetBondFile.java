package dev.friendai.features.animals;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.persistence.UnsupportedStoreVersionException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Versioned JSON shape for one owner's companion pet bonds. A file newer than {@link #CURRENT_VERSION} is preserved
 * as unsupported; an older, malformed or duplicate-kind file is corruption. One bond per cat, dog and parrot is the
 * structural cap, so a file with more or with two rows of one kind is rejected rather than silently pruned.
 */
public final class PetBondFile {
    public static final int CURRENT_VERSION = PetBonds.FORMAT_VERSION;
    public static final int MAX_BYTES = 64 * 1024;
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();

    private int version;
    private List<Record> bonds;

    private PetBondFile() {}

    PetBondFile(List<Record> bonds) {
        this.version = CURRENT_VERSION;
        this.bonds = new ArrayList<>(bonds);
    }

    public static PetBondFile encode(List<PetBonds.Bond> bonds) {
        List<Record> rows = new ArrayList<>();
        for (PetBonds.Bond bond : bonds == null ? List.<PetBonds.Bond>of() : bonds) {
            rows.add(Record.of(bond));
        }
        return new PetBondFile(rows);
    }

    /** Decodes one owner's file strictly; a null or blank file is never a valid document. */
    public static List<PetBonds.Bond> decode(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("A pet bond file cannot be empty.");
        }
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new IllegalArgumentException("A pet bond file exceeds " + MAX_BYTES + " bytes.");
        }
        PetBondFile parsed;
        try {
            parsed = GSON.fromJson(json, PetBondFile.class);
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException("A pet bond file is not valid JSON.", failure);
        }
        if (parsed == null) {
            throw new IllegalArgumentException("A pet bond file cannot be empty.");
        }
        return parsed.validated();
    }

    private List<PetBonds.Bond> validated() {
        if (version <= 0 || version > CURRENT_VERSION) {
            if (version > CURRENT_VERSION) throw new UnsupportedStoreVersionException();
            throw new IllegalArgumentException("A pet bond file needs a supported version.");
        }
        if (bonds == null) {
            throw new IllegalArgumentException("A pet bond file needs a bonds list.");
        }
        if (bonds.size() > PetBonds.MAX_PER_OWNER) {
            throw new IllegalArgumentException(
                    "A pet bond file holds " + bonds.size() + " bonds, max " + PetBonds.MAX_PER_OWNER + ".");
        }
        List<PetBonds.Bond> parsed = new ArrayList<>(bonds.size());
        Set<PetBonds.Kind> kinds = new HashSet<>();
        for (Record row : bonds) {
            if (row == null) {
                throw new IllegalArgumentException("A pet bond file holds a null record.");
            }
            PetBonds.Bond bond = row.toBond();
            if (!kinds.add(bond.kind())) {
                throw new IllegalArgumentException("Duplicate pet bond for kind " + bond.kind() + ".");
            }
            parsed.add(bond);
        }
        return List.copyOf(parsed);
    }

    public String toJson() {
        return GSON.toJson(this);
    }

    /** Conservative worst-case UTF-8 size for one snapshot, for the owner store capture budget. */
    public long estimatedEncodedBytes() {
        long bytes = 128;
        if (bonds == null) return bytes;
        for (Record row : bonds) {
            if (row == null) continue;
            bytes += 256
                    + textBytes(row.kind)
                    + textBytes(row.entity)
                    + textBytes(row.owner)
                    + textBytes(row.companion)
                    + textBytes(row.dimension)
                    + textBytes(row.state);
        }
        return bytes;
    }

    private static long textBytes(String text) {
        return text == null ? 4L : 2L + 6L * text.length();
    }

    private static String stateName(PetBonds.State state) {
        return state.name().toLowerCase(Locale.ROOT);
    }

    private static PetBonds.Kind parseKind(String raw) {
        try {
            return PetBonds.Kind.parse(raw);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("Unknown pet kind: " + raw, failure);
        }
    }

    private static PetBonds.State parseState(String raw) {
        if (raw == null || raw.isBlank()) return PetBonds.State.FOLLOW;
        try {
            return PetBonds.State.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("Unknown pet state: " + raw, failure);
        }
    }

    private static UUID parseUuid(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Pet bond " + field + " is required.");
        }
        try {
            return UUID.fromString(raw.strip());
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("Pet bond " + field + " is not a UUID: " + raw, failure);
        }
    }

    private static String checkDimension(String raw) {
        String dimension = raw == null ? "" : raw.strip();
        if (dimension.length() > 128) {
            throw new IllegalArgumentException("Pet bond dimension is too long.");
        }
        return dimension;
    }

    /** One stored pet bond; field order mirrors the JSON shape. */
    public static final class Record {
        private String kind;
        private String entity;
        private String owner;
        private String companion;
        private String dimension;
        private int x;
        private int y;
        private int z;
        private String state;
        private long updated;

        private Record() {}

        static Record of(PetBonds.Bond bond) {
            Record row = new Record();
            row.kind = bond.kind().name().toLowerCase(Locale.ROOT);
            row.entity = bond.entityUuid().toString();
            row.owner = bond.owner().toString();
            row.companion = bond.companionId() == null
                    ? null
                    : bond.companionId().value().toString();
            row.dimension = bond.dimension();
            row.x = bond.x();
            row.y = bond.y();
            row.z = bond.z();
            row.state = stateName(bond.state());
            row.updated = bond.updatedAtMillis();
            return row;
        }

        PetBonds.Bond toBond() {
            if (updated < 0) {
                throw new IllegalArgumentException("Pet bond updated time cannot be negative.");
            }
            CompanionId companionId = null;
            if (companion != null && !companion.isBlank()) {
                companionId = CompanionId.parse(companion)
                        .orElseThrow(
                                () -> new IllegalArgumentException("Pet bond companion is not a UUID: " + companion));
            }
            return new PetBonds.Bond(
                    parseKind(kind),
                    parseUuid(entity, "entity"),
                    parseUuid(owner, "owner"),
                    companionId,
                    checkDimension(dimension),
                    x,
                    y,
                    z,
                    parseState(state),
                    updated);
        }
    }
}
