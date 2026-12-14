package dev.friendai.entity;

import dev.friendai.foundation.companion.CompanionId;
import java.util.Optional;

/**
 * The outcome of an explicit companion creation, as a typed value every caller can render without guessing.
 *
 * <p>The variants are exhaustive on purpose: a command, the menu and a test each need to tell "the quota is full"
 * apart from "the world refused insertion" without reading a log line, and a refusal must never look like a body.
 * {@link #body()} is present only for {@link Created}, which is the only outcome in which a companion exists in the
 * world.
 */
public sealed interface CompanionCreateResult
        permits CompanionCreateResult.Created,
                CompanionCreateResult.Refused,
                CompanionCreateResult.UnsafeSpawn,
                CompanionCreateResult.InsertionFailed {

    /** The new companion's name, for every outcome. */
    String name();

    /** The newly spawned body, present only when the creation succeeded. */
    Optional<CompanionEntity> body();

    /** Why nothing was created; empty on success. */
    Optional<String> reason();

    default boolean created() {
        return body().isPresent();
    }

    record Created(CompanionId id, CompanionEntity spawned, String name) implements CompanionCreateResult {
        @Override
        public Optional<CompanionEntity> body() {
            return Optional.of(spawned);
        }

        @Override
        public Optional<String> reason() {
            return Optional.empty();
        }
    }

    /**
     * The creation was refused before any body existed. The slot and the name reservation were rolled back, or were
     * never taken, so the owner's quota and name index are exactly what they were.
     */
    record Refused(CompanionId id, Kind kind, String name) implements CompanionCreateResult {
        public enum Kind {
            LIMIT,
            NAME_TAKEN,
            INVALID_NAME,
            ID_EXISTS,
            READ_ONLY,
            UNAVAILABLE
        }

        @Override
        public Optional<CompanionEntity> body() {
            return Optional.empty();
        }

        @Override
        public Optional<String> reason() {
            return Optional.of(kind.name().toLowerCase(java.util.Locale.ROOT));
        }
    }

    /** The reservation succeeded but no safe standing cell existed, so the slot and name were rolled back. */
    record UnsafeSpawn(CompanionId id, String name) implements CompanionCreateResult {
        @Override
        public Optional<CompanionEntity> body() {
            return Optional.empty();
        }

        @Override
        public Optional<String> reason() {
            return Optional.of("unsafe-spawn");
        }
    }

    /** The world rejected {@code addFreshEntity}; the reservation was rolled back and nothing exists. */
    record InsertionFailed(CompanionId id, String name) implements CompanionCreateResult {
        @Override
        public Optional<CompanionEntity> body() {
            return Optional.empty();
        }

        @Override
        public Optional<String> reason() {
            return Optional.of("insertion-failed");
        }
    }
}
