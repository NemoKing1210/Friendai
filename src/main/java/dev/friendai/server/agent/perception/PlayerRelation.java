package dev.friendai.server.agent.perception;

import dev.friendai.features.memory.minecraft.tool.TrustAccess;
import java.util.UUID;

/** The relationship word shown beside a nearby player: owner, trusted, guest or stranger. */
@FunctionalInterface
public interface PlayerRelation {
    /** Fallback when no access service was supplied: only the owner is recognized. */
    PlayerRelation UNKNOWN = (owner, player) -> owner != null && owner.equals(player) ? "owner" : "stranger";

    /** Relationship of {@code player} to the companion's {@code owner}. */
    String relation(UUID owner, UUID player);

    /** Reads relationship from the existing access service: owner, trusted, known guest, else stranger. */
    static PlayerRelation of(TrustAccess trust) {
        if (trust == null) {
            return UNKNOWN;
        }
        return (owner, player) -> {
            if (owner == null || player == null) {
                return "stranger";
            }
            if (owner.equals(player)) {
                return "owner";
            }
            if (trust.isTrusted(owner, player)) {
                return "trusted";
            }
            return trust.isKnown(owner, player) ? "guest" : "stranger";
        };
    }
}
