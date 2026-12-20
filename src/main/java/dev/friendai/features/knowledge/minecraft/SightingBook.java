package dev.friendai.features.knowledge.minecraft;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.knowledge.TerrainReading;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Per-owner bounded memory of cave and ore sightings the companion actually observed. Each sighting keeps the
 * vantage point it was seen from, is invalidated when the target block is gone in a loaded chunk, and is selected
 * nearest-first per dimension. It is bounded by {@link TerrainReading#MAX_SIGHTINGS} and never loads a chunk.
 */
public final class SightingBook {
    public enum TargetState {
        PRESENT,
        GONE,
        UNLOADED
    }

    private final Map<UUID, List<TerrainReading.Sighting>> byOwner = new HashMap<>();

    private static UUID scope(CompanionEntity companion) {
        UUID owner = companion == null ? null : companion.ownerUuid();
        return owner != null ? owner : companion == null ? null : companion.getUUID();
    }

    public void remember(CompanionEntity companion, TerrainReading.Sighting sighting) {
        UUID owner = scope(companion);
        if (owner == null || sighting == null) return;
        byOwner.put(owner, TerrainReading.remember(byOwner.get(owner), sighting));
    }

    public List<TerrainReading.Sighting> all(CompanionEntity companion) {
        UUID owner = scope(companion);
        if (owner == null) return List.of();
        return byOwner.getOrDefault(owner, List.of());
    }

    public Optional<TerrainReading.Sighting> byId(CompanionEntity companion, String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        for (TerrainReading.Sighting sighting : all(companion)) {
            if (sighting.id().equals(id)) return Optional.of(sighting);
        }
        return Optional.empty();
    }

    /** Re-checks targets in the companion's current dimension and returns the refreshed bounded list. */
    public List<TerrainReading.Sighting> refresh(CompanionEntity companion) {
        UUID owner = scope(companion);
        if (owner == null || !(companion.level() instanceof ServerLevel level)) return all(companion);
        String dimension = level.dimension().identifier().toString();
        List<TerrainReading.Sighting> current = byOwner.getOrDefault(owner, List.of());
        if (current.isEmpty()) return List.of();
        List<TerrainReading.Sighting> updated = new ArrayList<>(current.size());
        boolean changed = false;
        for (TerrainReading.Sighting sighting : current) {
            if (!sighting.dimension().equals(dimension)) {
                updated.add(sighting);
                continue;
            }
            TargetState state = check(level, sighting);
            if (state == TargetState.UNLOADED) {
                updated.add(sighting);
                continue;
            }
            boolean present = state == TargetState.PRESENT;
            if (present == sighting.targetStillPresent()) {
                updated.add(sighting);
                continue;
            }
            changed = true;
            updated.add(new TerrainReading.Sighting(
                    sighting.id(),
                    sighting.kind(),
                    sighting.dimension(),
                    sighting.vantageX(),
                    sighting.vantageY(),
                    sighting.vantageZ(),
                    sighting.targetX(),
                    sighting.targetY(),
                    sighting.targetZ(),
                    sighting.label(),
                    present));
        }
        if (changed) byOwner.put(owner, List.copyOf(updated));
        return List.copyOf(updated);
    }

    /** Picks the nearest valid sighting of the requested kind (blank kind matches any) in the current dimension. */
    public Optional<TerrainReading.Sighting> nearest(CompanionEntity companion, String kind, int maxDistance) {
        refresh(companion);
        if (!(companion.level() instanceof ServerLevel level)) return Optional.empty();
        String dimension = level.dimension().identifier().toString();
        BlockPos pos = companion.blockPosition();
        return TerrainReading.select(all(companion), dimension, kind, pos.getX(), pos.getZ(), maxDistance);
    }

    /** Whether the target block is still present; an unloaded target is unknown, never disproved. */
    public TargetState check(CompanionEntity companion, TerrainReading.Sighting sighting) {
        if (companion == null
                || sighting == null
                || !(companion.level() instanceof ServerLevel level)
                || !sighting.dimension().equals(level.dimension().identifier().toString())) {
            return TargetState.UNLOADED;
        }
        return check(level, sighting);
    }

    /** Updates a sighting's stored present flag after a re-observation on arrival. */
    public void recordCheck(CompanionEntity companion, TerrainReading.Sighting sighting, TargetState state) {
        if (companion == null || sighting == null || state == TargetState.UNLOADED) return;
        boolean present = state == TargetState.PRESENT;
        remember(
                companion,
                new TerrainReading.Sighting(
                        sighting.id(),
                        sighting.kind(),
                        sighting.dimension(),
                        sighting.vantageX(),
                        sighting.vantageY(),
                        sighting.vantageZ(),
                        sighting.targetX(),
                        sighting.targetY(),
                        sighting.targetZ(),
                        sighting.label(),
                        present));
    }

    /** Forgets every sighting for the companion's owner (used on session cleanup and tests). */
    public void clear(CompanionEntity companion) {
        UUID owner = scope(companion);
        if (owner != null) byOwner.remove(owner);
    }

    private static TargetState check(ServerLevel level, TerrainReading.Sighting sighting) {
        BlockPos target = new BlockPos(sighting.targetX(), sighting.targetY(), sighting.targetZ());
        if (!level.hasChunkAt(target)) return TargetState.UNLOADED;
        BlockState state = level.getBlockState(target);
        String kind = sighting.kind().strip().toLowerCase(java.util.Locale.ROOT);
        if (kind.equals("cave")) {
            return state.isAir() || state.canBeReplaced() ? TargetState.PRESENT : TargetState.GONE;
        }
        Identifier wanted = Identifier.tryParse(normalize(kind));
        if (wanted == null) return TargetState.GONE;
        Identifier actual = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return actual.equals(wanted) ? TargetState.PRESENT : TargetState.GONE;
    }

    private static String normalize(String kind) {
        return kind.contains(":") ? kind : "minecraft:" + kind;
    }
}
