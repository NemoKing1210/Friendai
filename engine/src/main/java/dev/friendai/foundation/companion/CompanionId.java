package dev.friendai.foundation.companion;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

/**
 * The permanent logical identity of one registered companion.
 *
 * <p>It is created once when the companion is registered and outlives every body the companion ever has: a
 * respawn, a dimension change and a dismiss-then-recreate all keep or retire it without reusing it. It is
 * deliberately distinct from the owner's UUID (which identifies the roster and the shared books) and from the
 * vanilla entity UUID (which identifies one loaded body and changes on every replacement).
 *
 * <p>Pure on purpose: the engine, the protocol codecs and the Minecraft adapters all need this type, and the
 * engine may not import {@code net.minecraft}.
 */
public record CompanionId(UUID value) implements Comparable<CompanionId> {
    public CompanionId {
        Objects.requireNonNull(value, "value");
    }

    /**
     * The identity a companion imported from a pre-roster save keeps forever.
     *
     * <p>Older worlds keyed everything by the owner UUID and allowed exactly one companion per owner. This
     * derivation turns that one body into a stable logical identity so that body NBT, anchors, carry, profile
     * and every later restart resolve the same companion regardless of which of them loads first, or in which
     * order.
     */
    public static CompanionId legacy(UUID ownerUuid) {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        return new CompanionId(
                UUID.nameUUIDFromBytes(("friendai:legacy-companion:" + ownerUuid).getBytes(StandardCharsets.UTF_8)));
    }

    /** A fresh identity for a newly created companion. */
    public static CompanionId create() {
        return new CompanionId(UUID.randomUUID());
    }

    /** Parses a stored id, empty when the text is not a UUID. */
    public static java.util.Optional<CompanionId> parse(String stored) {
        if (stored == null || stored.isBlank()) {
            return java.util.Optional.empty();
        }
        try {
            return java.util.Optional.of(new CompanionId(UUID.fromString(stored)));
        } catch (IllegalArgumentException notAnId) {
            return java.util.Optional.empty();
        }
    }

    @Override
    public int compareTo(CompanionId other) {
        return value.compareTo(other.value);
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
