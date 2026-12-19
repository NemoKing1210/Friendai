package dev.friendai.server.agent.coordination;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.core.BlockPos;

/**
 * Live, non-persisted block claims derived from siblings' active and parked work plus their station leases, in the
 * same dimension. A claim exists while the sibling task or lease still has the work and disappears as soon as the
 * task ends, is stopped, the body unloads or dies; nothing here is saved.
 */
public final class SiblingWorkClaims {
    /** Most block claims one derivation returns; a tree or planned pass stays bounded and the query stays cheap. */
    private static final int MAX_CLAIMED_POSITIONS = 1024;

    private SiblingWorkClaims() {}

    /** Positions claimed by loaded siblings of {@code self} in its dimension; empty for another dimension. */
    public static Set<BlockPos> claimedBySiblings(CompanionEntity self) {
        if (self == null || self.ownerUuid() == null || self.level() == null) {
            return Set.of();
        }
        CompanionManager manager = CompanionManager.get(self.level().getServer());
        if (manager == null) {
            return Set.of();
        }
        java.util.List<CompanionEntity> siblings = manager.loadedForOwner(self.ownerUuid());
        boolean anySibling = false;
        for (CompanionEntity sibling : siblings) {
            if (sibling != self && sibling.isAlive() && sibling.level() == self.level()) {
                anySibling = true;
                break;
            }
        }
        if (!anySibling) return Set.of();
        Set<BlockPos> positions = new HashSet<>();
        for (CompanionEntity sibling : siblings) {
            if (sibling == self || !sibling.isAlive() || sibling.level() != self.level()) {
                continue;
            }
            addClaims(positions, sibling);
        }
        return positions.isEmpty() ? Set.of() : Set.copyOf(positions);
    }

    /**
     * Adds one body's live claims, bounded. A placed station leased by a working sibling is reserved for that batch
     * until its grace ends, so another worker neither mines nor rebuilds it while the owner of the batch still expects
     * to use it.
     */
    private static void addClaims(Set<BlockPos> positions, CompanionEntity body) {
        for (BlockPos claim : body.executionCoordinator().workClaims()) {
            if (positions.size() >= MAX_CLAIMED_POSITIONS) {
                return;
            }
            positions.add(claim);
        }
        long now = body.level().getGameTime();
        for (var lease : body.stationLease().snapshot()) {
            if (lease.deadline() > now) {
                if (positions.size() >= MAX_CLAIMED_POSITIONS) {
                    return;
                }
                positions.add(BlockPos.of(lease.posKey()));
            }
        }
    }
}
