package dev.friendai.features.memory;

import dev.friendai.foundation.companion.CompanionId;
import java.util.UUID;

/**
 * Persistence port for companion identity, communication preferences and per-companion descriptions. A
 * {@code null} companion means the legacy owner-wide profile; a named companion falls back to the owner profile
 * description until its own description is saved.
 */
public interface CompanionProfileRepository {
    CompanionProfile profile(UUID owner);

    void save(UUID owner, CompanionProfile profile);

    /** Current in-memory revision; it changes on each profile mutation for view invalidation. */
    long revision(UUID owner);

    /** Effective description for one companion, or the owner profile description when {@code companion} is null. */
    default CompanionDescription description(CompanionId companion, UUID owner) {
        return profile(owner).description();
    }

    /** Saves the effective description without replacing the owner's name or language preferences. */
    default void saveDescription(CompanionId companion, UUID owner, CompanionDescription description) {
        CompanionProfile profile = profile(owner);
        save(
                owner,
                new CompanionProfile(
                        profile.name(),
                        java.util.Objects.requireNonNull(description, "description"),
                        profile.ownerProfile()));
    }

    /** Revision of the effective description; view streams add it to their own revision. */
    default long descriptionRevision(CompanionId companion, UUID owner) {
        return revision(owner);
    }
}
