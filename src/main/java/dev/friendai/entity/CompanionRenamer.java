package dev.friendai.entity;

import dev.friendai.foundation.companion.CompanionName;
import dev.friendai.features.memory.CompanionProfile;
import dev.friendai.features.memory.CompanionProfileRepository;
import dev.friendai.foundation.companion.CompanionId;
import java.util.Optional;
import java.util.UUID;

/** The one place a companion is renamed, shared by the {@code set_name} tool and the companion menu. */
public final class CompanionRenamer {
    public enum Outcome {
        RENAMED,
        INVALID_NAME,
        NO_OWNER,
        NAME_TAKEN
    }

    /** {@code name} is the cleaned name when {@code outcome} is {@link Outcome#RENAMED}, otherwise null. */
    public record Result(Outcome outcome, String name) {}

    private CompanionRenamer() {}

    /**
     * Renames a companion through the roster, so the address chat and commands match is the one that changed and a
     * sibling's name is never taken. The owner book and the name tag follow for the primary, the same body the
     * legacy reading means.
     *
     * <p>A body with no roster row (a world whose import did not run) keeps the old book-and-tag path rather than
     * failing a rename the player asked for.
     */
    public static Result rename(CompanionProfileRepository profiles, CompanionEntity companion, String raw) {
        Optional<String> parsed = CompanionName.parse(raw);
        if (parsed.isEmpty()) {
            return new Result(Outcome.INVALID_NAME, null);
        }
        UUID owner = companion.ownerUuid();
        if (owner == null) {
            return new Result(Outcome.NO_OWNER, null);
        }
        String name = parsed.get();
        CompanionId id = companion.companionId().orElse(null);
        var server = companion.level().getServer();
        if (id != null && server != null) {
            CompanionControlResult result = CompanionManager.get(server).rename(owner, id, name);
            return switch (result) {
                case CompanionControlResult.Ok ignored -> new Result(Outcome.RENAMED, name);
                case CompanionControlResult.NameTaken ignored -> new Result(Outcome.NAME_TAKEN, null);
                case CompanionControlResult.InvalidName ignored -> new Result(Outcome.INVALID_NAME, null);
                // The roster does not know this body: fall through to the book-only path below.
                default -> bookAndTag(profiles, companion, name);
            };
        }
        return bookAndTag(profiles, companion, name);
    }

    private static Result bookAndTag(CompanionProfileRepository profiles, CompanionEntity companion, String name) {
        apply(profiles, companion, name);
        return new Result(Outcome.RENAMED, name);
    }

    /**
     * Applies a name the roster already admitted to the owner's book and the body's name tag.
     *
     * <p>The owner profile still carries one name for compatibility, so a legacy single-companion world reads and
     * writes it exactly as before; the roster beside it is the authority for an owner with several companions.
     */
    public static void apply(CompanionProfileRepository profiles, CompanionEntity companion, String name) {
        if (companion.ownerUuid() == null) {
            return;
        }
        var profile = profiles.profile(companion.ownerUuid());
        profiles.save(companion.ownerUuid(), new CompanionProfile(name, profile.description(), profile.ownerProfile()));
        companion.applyName(name);
    }

    /** Shows the name on the body without touching the owner's book; a sibling's rename lives in the roster only. */
    public static void applyToBody(CompanionEntity companion, String name) {
        companion.applyName(name);
    }
}
