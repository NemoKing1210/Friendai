package dev.friendai.world.block;

import java.util.Optional;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * The open-water shape a fishing bobber and a water source need, plus a bounded nearest-first search for it.
 *
 * <p>The search only reads loaded chunks and stops as soon as the remaining offsets cannot be closer than the best
 * candidate already accepted, so a water block far from the origin does not cost a cube scan when something nearer
 * qualifies.
 */
public final class OpenWater {
    /** How far above and below the origin the search looks. */
    public static final int VERTICAL = 4;
    /** The largest horizontal radius the shared offset table knows. */
    public static final int MAX_RADIUS = 16;

    /** Half the diagonal of a block: how far the origin can lie from its own block centre. */
    private static final double HALF_BLOCK_DIAGONAL = Math.sqrt(0.5);

    private static final int[] OFFSETS = offsets(MAX_RADIUS);
    private static final int[] VERTICAL_ORDER = {0, -1, 1, -2, 2, -3, 3, -4, 4};

    private OpenWater() {}

    /** A source water block in a loaded chunk. */
    public static boolean source(ServerLevel level, BlockPos pos) {
        return level.hasChunkAt(pos)
                && level.getFluidState(pos).isSource()
                && level.getFluidState(pos).is(FluidTags.WATER);
    }

    /** A source block with air above and a 2x2 patch of source water around it. */
    public static boolean open(ServerLevel level, BlockPos pos) {
        if (!source(level, pos) || !level.getBlockState(pos.above()).isAir()) {
            return false;
        }
        return patch(level, pos.east(), pos.south(), pos.east().south())
                || patch(level, pos.west(), pos.south(), pos.west().south())
                || patch(level, pos.east(), pos.north(), pos.east().north())
                || patch(level, pos.west(), pos.north(), pos.west().north());
    }

    private static boolean patch(ServerLevel level, BlockPos side, BlockPos other, BlockPos corner) {
        return source(level, side) && source(level, other) && source(level, corner);
    }

    /**
     * The nearest open-water source within {@code radius} blocks horizontally and {@link #VERTICAL} blocks vertically
     * of {@code origin} that {@code acceptable} accepts, or empty when none qualifies. Only loaded chunks are read.
     */
    public static Optional<BlockPos> nearest(
            ServerLevel level, Vec3 origin, int radius, Predicate<BlockPos> acceptable) {
        if (radius < 0 || radius > MAX_RADIUS) {
            throw new IllegalArgumentException("radius must be between 0 and " + MAX_RADIUS);
        }
        int centreX = Mth.floor(origin.x);
        int centreY = Mth.floor(origin.y);
        int centreZ = Mth.floor(origin.z);
        int limit = radius * radius;
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < OFFSETS.length; i += 2) {
            int dx = OFFSETS[i];
            int dz = OFFSETS[i + 1];
            int horizontal = dx * dx + dz * dz;
            if (horizontal > limit) {
                break;
            }
            // Offsets are sorted by horizontal distance. The origin can sit anywhere in its block, so the farthest a
            // block centre at this offset can be pulled toward the origin is half the block diagonal.
            double nearestHorizontal = Math.max(0.0, Math.sqrt(horizontal) - HALF_BLOCK_DIAGONAL);
            if (nearestHorizontal * nearestHorizontal >= bestDistance) {
                break;
            }
            if (!level.hasChunkAt(centreX + dx, centreZ + dz)) {
                continue;
            }
            for (int dy : VERTICAL_ORDER) {
                pos.set(centreX + dx, centreY + dy, centreZ + dz);
                if (!open(level, pos)) {
                    continue;
                }
                double distance = Vec3.atCenterOf(pos).distanceToSqr(origin);
                if (distance < bestDistance && acceptable.test(pos)) {
                    bestDistance = distance;
                    best = pos.immutable();
                }
            }
        }
        return Optional.ofNullable(best);
    }

    /** Horizontal offsets sorted by squared distance, packed as x/z pairs. Built once at class initialisation. */
    private static int[] offsets(int radius) {
        int side = 2 * radius + 1;
        int[] counts = new int[2 * radius * radius + 1];
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                counts[dx * dx + dz * dz]++;
            }
        }
        int[] start = new int[counts.length];
        int running = 0;
        for (int distance = 0; distance < counts.length; distance++) {
            start[distance] = running;
            running += counts[distance];
        }
        int[] packed = new int[side * side * 2];
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int slot = start[dx * dx + dz * dz]++;
                packed[slot * 2] = dx;
                packed[slot * 2 + 1] = dz;
            }
        }
        return packed;
    }
}
