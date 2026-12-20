package dev.friendai.features.knowledge.minecraft;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.knowledge.ResourceObservation;
import dev.friendai.features.knowledge.TerrainReading;
import dev.friendai.perception.resource.ResourceCandidates;
import dev.friendai.world.biome.BiomeLookup;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Builds the bounded local {@link TerrainReading.Sample} from facts already sampled inside the sight budget: the
 * companion's biome, heightmap surface, known direct-sight observations and cave-entrance observations. It never
 * loads a chunk or scans hidden blocks.
 */
public final class TerrainReadingBuilder {
    private static final int SIGHT_RADIUS = 16;
    private static final int MAX_NEARBY = 6;
    private static final int SLOPE_DISTANCE = 4;

    private TerrainReadingBuilder() {}

    public static TerrainReading.Sample sample(CompanionEntity companion, ResourceCandidates resources) {
        if (companion == null || !(companion.level() instanceof ServerLevel level)) {
            return null;
        }
        BlockPos pos = companion.blockPosition();
        boolean loaded = level.hasChunkAt(pos);
        String biome = loaded ? BiomeLookup.idAt(level, pos) : "";
        int surfaceY = loaded
                ? level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, pos.getX(), pos.getZ())
                : pos.getY();
        boolean underground = !loaded || pos.getY() < surfaceY - 1 || !level.canSeeSky(pos);
        List<ResourceObservation> recent =
                resources == null ? List.of() : resources.confirmedDirectSight(companion, SIGHT_RADIUS);
        boolean water = loaded
                && (level.getBlockState(pos).is(Blocks.WATER)
                        || recent.stream()
                                .anyMatch(observation -> observation.blockId().equals("minecraft:water")));
        boolean caveOpening =
                resources != null && !resources.observedCaveEntrances(companion).isEmpty();
        Set<String> nearby = new LinkedHashSet<>();
        for (ResourceObservation observation : recent) {
            if (nearby.size() >= MAX_NEARBY) break;
            nearby.add(shortName(observation.blockId()));
        }
        int slopeDx = slope(level, pos, SLOPE_DISTANCE, 0);
        int slopeDz = slope(level, pos, 0, SLOPE_DISTANCE);
        return new TerrainReading.Sample(
                pos.getX(),
                pos.getY(),
                pos.getZ(),
                biome,
                surfaceY,
                water,
                caveOpening,
                underground,
                slopeDx,
                slopeDz,
                new ArrayList<>(nearby));
    }

    public static String text(CompanionEntity companion, ResourceCandidates resources) {
        return TerrainReading.format(sample(companion, resources));
    }

    private static int slope(ServerLevel level, BlockPos origin, int dx, int dz) {
        BlockPos a = origin.offset(dx, 0, dz);
        BlockPos b = origin.offset(-dx, 0, -dz);
        if (!level.hasChunkAt(a) || !level.hasChunkAt(b)) return 0;
        int ha = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, a.getX(), a.getZ());
        int hb = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, b.getX(), b.getZ());
        int delta = ha - hb;
        return Math.abs(delta) < 2 ? 0 : delta / 2;
    }

    private static String shortName(String blockId) {
        int colon = blockId.indexOf(':');
        return colon >= 0 ? blockId.substring(colon + 1) : blockId;
    }
}
