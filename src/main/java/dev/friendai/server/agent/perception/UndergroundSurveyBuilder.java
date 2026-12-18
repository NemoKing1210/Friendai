package dev.friendai.server.agent.perception;

import dev.friendai.agent.perception.UndergroundSurvey;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.world.movement.Sight;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Measures one bounded {@link UndergroundSurvey.Snapshot} from the live level: a single cube scan for exposed ores,
 * lava and water, then sight rays only for the nearest candidates. Server thread only.
 */
public final class UndergroundSurveyBuilder {
    public static final int DEFAULT_RADIUS = 8;
    public static final int MAX_RADIUS = 10;
    private static final int MIN_RADIUS = 4;
    /** Visible entries kept per kind; the pure renderer shows the first few and counts the rest. */
    private static final int WANTED_ORES = 8;

    private static final int WANTED_FLUIDS = 4;
    /** Bound on sight rays even in a dense vein or lake. */
    private static final int MAX_SIGHT_CHECKS = 24;

    private record Candidate(BlockPos pos, String name, double dx, double dy, double dz, double distanceSq) {}

    private UndergroundSurveyBuilder() {}

    public static String text(CompanionEntity companion, int requestedRadius) {
        return UndergroundSurvey.text(snapshot(companion, requestedRadius));
    }

    public static UndergroundSurvey.Snapshot snapshot(CompanionEntity companion, int requestedRadius) {
        int radius = Math.clamp(requestedRadius, MIN_RADIUS, MAX_RADIUS);
        ServerLevel level = (ServerLevel) companion.level();
        BlockPos origin = companion.blockPosition();
        List<Candidate> ores = new ArrayList<>();
        List<Candidate> fluids = new ArrayList<>();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos neighbor = new BlockPos.MutableBlockPos();
        double radiusSq = (double) radius * radius;
        double originX = companion.getX();
        double originY = companion.getY();
        double originZ = companion.getZ();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -radius; dy <= radius; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (dx * dx + dy * dy + dz * dz > radiusSq) {
                        continue;
                    }
                    int x = origin.getX() + dx;
                    int y = origin.getY() + dy;
                    int z = origin.getZ() + dz;
                    cursor.set(x, y, z);
                    if (!level.hasChunkAt(cursor)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(cursor);
                    boolean ore = state.is(BlockTags.ORES);
                    boolean fluid = state.is(Blocks.LAVA) || state.is(Blocks.WATER);
                    if (!ore && !fluid) {
                        continue;
                    }
                    if (!exposed(level, cursor, neighbor)) {
                        continue;
                    }
                    BlockPos pos = cursor.immutable();
                    String name = shortName(BuiltInRegistries.BLOCK.getKey(state.getBlock()));
                    double centreX = x + 0.5 - originX;
                    double centreY = y + 0.5 - originY;
                    double centreZ = z + 0.5 - originZ;
                    Candidate candidate = new Candidate(
                            pos,
                            name,
                            centreX,
                            centreY,
                            centreZ,
                            centreX * centreX + centreY * centreY + centreZ * centreZ);
                    if (ore) {
                        ores.add(candidate);
                    } else {
                        fluids.add(candidate);
                    }
                }
            }
        }
        Comparator<Candidate> nearest = Comparator.comparingDouble(Candidate::distanceSq)
                .thenComparingInt(candidate -> candidate.pos().getY())
                .thenComparingInt(candidate -> candidate.pos().getX())
                .thenComparingInt(candidate -> candidate.pos().getZ())
                .thenComparing(Candidate::name);
        ores.sort(nearest);
        fluids.sort(nearest);
        boolean overworld = level.dimension().equals(Level.OVERWORLD);
        int depth = overworld
                ? Math.max(
                        0,
                        level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, origin.getX(), origin.getZ())
                                - origin.getY())
                : 0;
        return new UndergroundSurvey.Snapshot(
                origin.getX(),
                origin.getY(),
                origin.getZ(),
                companion.getYRot(),
                level.getMaxLocalRawBrightness(origin),
                companion.getHealth(),
                companion.getMaxHealth(),
                companion.hunger().food(),
                !level.canSeeSky(origin),
                depth,
                radius,
                visible(level, companion, ores, WANTED_ORES, origin),
                visible(level, companion, fluids, WANTED_FLUIDS, origin));
    }

    private static List<UndergroundSurvey.Sighting> visible(
            ServerLevel level, CompanionEntity companion, List<Candidate> sorted, int wanted, BlockPos origin) {
        List<UndergroundSurvey.Sighting> found = new ArrayList<>();
        int checked = 0;
        for (Candidate candidate : sorted) {
            if (checked++ >= MAX_SIGHT_CHECKS || found.size() >= wanted) {
                break;
            }
            if (!Sight.canSee(level, companion, candidate.pos())) {
                continue;
            }
            int distance = (int) Math.max(1, Math.round(Math.sqrt(candidate.distanceSq())));
            int dy = candidate.pos().getY() - origin.getY();
            found.add(new UndergroundSurvey.Sighting(candidate.name(), distance, candidate.dx(), candidate.dz(), dy));
        }
        return found;
    }

    /** Whether any of the six neighbours has no collision shape, so a sight ray could reach this cell. */
    private static boolean exposed(ServerLevel level, BlockPos pos, BlockPos.MutableBlockPos neighbor) {
        for (Direction side : Direction.values()) {
            neighbor.set(pos.getX() + side.getStepX(), pos.getY() + side.getStepY(), pos.getZ() + side.getStepZ());
            if (level.hasChunkAt(neighbor)
                    && level.getBlockState(neighbor)
                            .getCollisionShape(level, neighbor)
                            .isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static String shortName(Identifier id) {
        return id.getNamespace().equals("minecraft") ? id.getPath() : id.toString();
    }
}
