package dev.friendai.features.knowledge.minecraft;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.features.knowledge.travel.CaveTrail;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Records one bounded shared cave descent per loaded companion: samples the companion only while the owner is nearby
 * underground, clears the trail on reaching the surface or leaving the dimension, and exposes the recorded route to
 * the cave-exit task. Per-tick work is a handful of block lookups; no chunk is loaded and no node is allocated while
 * the companion stands still.
 */
public final class CaveTrailService {
    /** How near the owner must be for a sampled position to belong to a shared descent. */
    private static final double OWNER_NEAR_DISTANCE_SQR = 24.0 * 24.0;
    /** Bound on tracked companions even if an unload callback were missed. */
    private static final int MAX_TRACKED = 64;

    private static final class State {
        private final String dimension;
        private final CaveTrail trail;
        private BlockPos lastSample;

        private State(String dimension, CaveTrail trail) {
            this.dimension = dimension;
            this.trail = trail;
        }
    }

    private final Map<CompanionEntity, State> states = new WeakHashMap<>();

    public void tick(MinecraftServer server) {
        if (server == null) return;
        if (states.size() > MAX_TRACKED) {
            states.keySet().removeIf(companion -> companion == null || companion.isRemoved());
            if (states.size() > MAX_TRACKED) states.clear();
        }
        for (CompanionEntity companion : CompanionManager.get(server).all()) {
            sample(companion);
        }
    }

    /** Samples one companion's current position when the owner is nearby underground. */
    public void sample(CompanionEntity companion) {
        if (companion == null
                || companion.isRemoved()
                || !(companion.level() instanceof ServerLevel level)
                || companion.ownerUuid() == null) {
            return;
        }
        ServerPlayer owner = companion.owner().orElse(null);
        if (owner == null
                || owner.level() != level
                || companion.position().distanceToSqr(owner.position()) > OWNER_NEAR_DISTANCE_SQR) {
            return;
        }
        BlockPos pos = companion.blockPosition();
        if (!level.hasChunkAt(pos)) return;
        int surface = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, pos.getX(), pos.getZ());
        boolean underground = pos.getY() < surface - 1 || !level.canSeeSky(pos);
        State state = states.get(companion);
        if (!underground || pos.getY() >= surface) {
            if (state != null) states.remove(companion);
            return;
        }
        String dimension = level.dimension().identifier().toString();
        if (state == null || !state.dimension.equals(dimension)) {
            state = new State(dimension, new CaveTrail(Math.max(surface, pos.getY() + 2)));
            states.put(companion, state);
        }
        if (pos.equals(state.lastSample)) return;
        state.lastSample = pos.immutable();
        state.trail.sample(new CaveTrail.Cell(pos.getX(), pos.getY(), pos.getZ()), true, true);
    }

    /** The recorded descent for this companion in its current dimension, when one exists. */
    public Optional<CaveTrail> trail(CompanionEntity companion) {
        if (companion == null || !(companion.level() instanceof ServerLevel level)) return Optional.empty();
        State state = states.get(companion);
        if (state == null) return Optional.empty();
        String dimension = level.dimension().identifier().toString();
        return state.dimension.equals(dimension) ? Optional.of(state.trail) : Optional.empty();
    }

    /** Forgets the current descent after a reached exit or when a new one should start clean. */
    public void clear(CompanionEntity companion) {
        if (companion != null) states.remove(companion);
    }
}
