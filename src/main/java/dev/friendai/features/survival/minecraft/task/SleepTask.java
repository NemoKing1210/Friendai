package dev.friendai.features.survival.minecraft.task;

import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.block.BlockMatcher;
import dev.friendai.world.movement.Approach;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.attribute.BedRule;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.jetbrains.annotations.Nullable;

/** Walks to a bed and sleeps in it, until morning or until woken or told to get up. */
public final class SleepTask implements Task {
    private static final int BED_SEARCH_RADIUS = 24;
    /** Horizontal reach, in blocks, of the automatic search around the companion. */
    private static final int NEARBY_BED_RADIUS = 16;
    /** How far above or below the companion the automatic search looks for a bed. */
    private static final int NEARBY_BED_VERTICAL_RADIUS = 6;
    /** The most block states one automatic search reads before returning what it has found. */
    private static final int NEARBY_BED_BUDGET = 8_192;
    /** Columns inside {@link #NEARBY_BED_RADIUS}, nearest first; built once and never mutated. */
    private static final int[][] NEARBY_BED_COLUMNS = nearbyBedColumns();

    @Nullable
    private final BlockPos requestedBed;

    private final boolean untilMorning;
    private final boolean automatic;
    private final List<BlockPos> automaticBeds;
    private int nextAutomaticBed;
    private BlockPos bed;
    private Approach approach;
    private boolean asleep;
    private float healthAtSleep;
    private String summary = "";

    /**
     * @param requestedBed the bed to use, or null for the nearest one
     * @param untilMorning whether to get up when the day comes; otherwise sleeps until told to stop
     */
    public SleepTask(@Nullable BlockPos requestedBed, boolean untilMorning) {
        this(requestedBed, untilMorning, false, List.of());
    }

    /** Internal autonomous sleep; does not notify the brain when the task completes. */
    public SleepTask(@Nullable BlockPos requestedBed, boolean untilMorning, boolean automatic) {
        this(
                requestedBed,
                untilMorning,
                automatic,
                automatic && requestedBed != null ? List.of(requestedBed) : List.of());
    }

    private SleepTask(
            @Nullable BlockPos requestedBed, boolean untilMorning, boolean automatic, List<BlockPos> automaticBeds) {
        this.requestedBed = requestedBed;
        this.untilMorning = untilMorning;
        this.automatic = automatic;
        this.automaticBeds = List.copyOf(automaticBeds);
    }

    public static SleepTask automatic(List<BlockPos> beds) {
        return new SleepTask(null, true, true, beds);
    }

    @Override
    public String type() {
        return "sleep";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (asleep) {
            if (!c.companion().isSleeping()) {
                summary = "woke up";
                return TaskStatus.SUCCESS;
            }
            if (c.companion().getHealth() < healthAtSleep || c.companion().getTarget() != null || !isBed(c, bed)) {
                c.companion().stopSleeping();
                summary = "woke up because the bed was unsafe";
                return TaskStatus.SUCCESS;
            }
            if (untilMorning && shouldWakeForMorning(c)) {
                c.companion().stopSleeping();
                summary = "slept until morning";
                return TaskStatus.SUCCESS;
            }
            return TaskStatus.RUNNING;
        }
        if (untilMorning && shouldWakeForMorning(c)) {
            summary = "it is daytime, there is nothing to sleep through";
            return TaskStatus.FAILED;
        }
        if (bed == null) {
            bed = automatic ? nextAutomaticBed(c) : requestedBed != null ? head(c, requestedBed) : findBed(c);
            if (bed == null) {
                summary = requestedBed != null ? "there is no bed at that spot" : "I can't find a bed nearby";
                return TaskStatus.FAILED;
            }
            approach = new Approach(bed);
        }
        switch (approach.tick(c)) {
            case UNREACHABLE -> {
                if (automatic) {
                    bed = null;
                    approach = null;
                    return TaskStatus.RUNNING;
                }
                summary = "can't reach the bed";
                return TaskStatus.FAILED;
            }
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case IN_REACH -> {}
        }
        if (!c.companion().startSleeping(bed)) {
            if (automatic) {
                bed = null;
                approach = null;
                return TaskStatus.RUNNING;
            }
            summary = "couldn't lie down in that bed";
            return TaskStatus.FAILED;
        }
        asleep = true;
        healthAtSleep = c.companion().getHealth();
        BlockPos foot = foot(c, bed);
        if (foot != null && c.companion().ownerUuid() != null) {
            c.setRespawnPoint(
                    c.companion().ownerUuid(),
                    new dev.friendai.entity.CompanionLifeData.RespawnPoint(
                            c.level().dimension(), foot));
        }
        return TaskStatus.RUNNING;
    }

    @Override
    public void stop(TaskContext c) {
        if (c.companion().isSleeping()) {
            c.companion().stopSleeping();
        }
    }

    @Override
    public String describe() {
        return asleep ? "sleeping" : "going to bed";
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public boolean hasTimeout() {
        return !asleep;
    }

    @Override
    public boolean emitsEvents() {
        return !automatic;
    }

    /**
     * Finds accessible, unoccupied beds near the companion without reading unloaded chunks or an unbounded volume:
     * the search covers columns within {@link #NEARBY_BED_RADIUS} of {@code center}, looks
     * {@link #NEARBY_BED_VERTICAL_RADIUS} blocks above and below, checks each column's chunk once, and reads at most
     * {@link #NEARBY_BED_BUDGET} block states per call. Vertical layers run outward from the companion's own floor,
     * so a same-floor bed is reached anywhere inside the horizontal radius.
     */
    public static List<BlockPos> findNearbyBeds(ServerLevel level, BlockPos center) {
        if (!bedsWork(level)) {
            return List.of();
        }
        List<BlockPos> beds = new ArrayList<>();
        byte[] columnLoaded = new byte[NEARBY_BED_COLUMNS.length];
        int budget = NEARBY_BED_BUDGET;
        for (int layer = 0; layer <= NEARBY_BED_VERTICAL_RADIUS * 2 && budget > 0; layer++) {
            int dy = layer == 0 ? 0 : (layer & 1) == 1 ? (layer + 1) / 2 : -(layer / 2);
            for (int i = 0; i < NEARBY_BED_COLUMNS.length && budget > 0; i++) {
                int[] column = NEARBY_BED_COLUMNS[i];
                if (columnLoaded[i] == 0) {
                    columnLoaded[i] = level.hasChunkAt(center.offset(column[0], 0, column[1])) ? (byte) 2 : (byte) 1;
                }
                if (columnLoaded[i] != 2) {
                    continue;
                }
                budget--;
                BlockPos foot = center.offset(column[0], dy, column[1]);
                BlockState state = level.getBlockState(foot);
                if (!state.is(BlockTags.BEDS)
                        || !state.hasProperty(BlockStateProperties.BED_PART)
                        || !state.hasProperty(HorizontalDirectionalBlock.FACING)
                        || state.getValue(BlockStateProperties.BED_PART) != BedPart.FOOT) {
                    continue;
                }
                BlockPos head = foot.relative(state.getValue(HorizontalDirectionalBlock.FACING));
                if (!level.hasChunkAt(head)) {
                    continue;
                }
                BlockState headState = level.getBlockState(head);
                if (!headState.is(BlockTags.BEDS)
                        || !headState.hasProperty(BedBlock.OCCUPIED)
                        || headState.getValue(BedBlock.OCCUPIED)) {
                    continue;
                }
                if (!hasSafeApproach(level, foot, head)) {
                    continue;
                }
                beds.add(foot);
            }
        }
        beds.sort(Comparator.comparingDouble(pos -> pos.distSqr(center)));
        return List.copyOf(beds);
    }

    private static int[][] nearbyBedColumns() {
        List<int[]> columns = new ArrayList<>();
        for (int dx = -NEARBY_BED_RADIUS; dx <= NEARBY_BED_RADIUS; dx++) {
            for (int dz = -NEARBY_BED_RADIUS; dz <= NEARBY_BED_RADIUS; dz++) {
                if (dx * dx + dz * dz <= NEARBY_BED_RADIUS * NEARBY_BED_RADIUS) {
                    columns.add(new int[] {dx, dz});
                }
            }
        }
        columns.sort(java.util.Comparator.comparingInt(column -> column[0] * column[0] + column[1] * column[1]));
        return columns.toArray(int[][]::new);
    }

    public static boolean isNight(ServerLevel level) {
        return level.isDarkOutside();
    }

    /** Whether beds can be slept in at all in this dimension, by the dimension's bed rule. */
    public static boolean bedsWork(ServerLevel level) {
        BedRule rule = level.environmentAttributes().getDimensionValue(EnvironmentAttributes.BED_RULE);
        return rule.canSleep() != BedRule.Rule.NEVER;
    }

    private boolean shouldWakeForMorning(TaskContext c) {
        return automatic ? !isNight(c.level()) : c.level().isBrightOutside();
    }

    private @Nullable BlockPos nextAutomaticBed(TaskContext c) {
        while (nextAutomaticBed < automaticBeds.size()) {
            BlockPos candidate = head(c, automaticBeds.get(nextAutomaticBed++));
            if (candidate != null) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean hasSafeApproach(ServerLevel level, BlockPos foot, BlockPos head) {
        for (BlockPos bedHalf : new BlockPos[] {foot, head}) {
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                BlockPos stand = bedHalf.relative(direction);
                BlockPos below = stand.below();
                if (level.hasChunkAt(stand)
                        && level.hasChunkAt(stand.above())
                        && level.hasChunkAt(below)
                        && level.getBlockState(stand).isAir()
                        && level.getBlockState(stand.above()).isAir()
                        && level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The head half of the bed at pos (the half a sleeper lies on), or null if there is no bed there. */
    public static @Nullable BlockPos headAt(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (!state.is(BlockTags.BEDS)
                || !state.hasProperty(BlockStateProperties.BED_PART)
                || !state.hasProperty(HorizontalDirectionalBlock.FACING)) {
            return null;
        }
        return state.getValue(BlockStateProperties.BED_PART) == BedPart.FOOT
                ? pos.relative(state.getValue(HorizontalDirectionalBlock.FACING))
                : pos;
    }

    private static @Nullable BlockPos head(TaskContext c, BlockPos pos) {
        return headAt(c.level(), pos);
    }

    /** The foot half of the bed at {@code head}, or null when that position is not a bed. */
    public static @Nullable BlockPos footAt(ServerLevel level, BlockPos head) {
        BlockState state = level.getBlockState(head);
        if (!state.is(BlockTags.BEDS)
                || !state.hasProperty(BlockStateProperties.BED_PART)
                || !state.hasProperty(HorizontalDirectionalBlock.FACING)) {
            return null;
        }
        if (state.getValue(BlockStateProperties.BED_PART) == BedPart.FOOT) {
            return head;
        }
        Direction facing = state.getValue(HorizontalDirectionalBlock.FACING);
        return head.relative(facing.getOpposite());
    }

    private static @Nullable BlockPos foot(TaskContext c, BlockPos head) {
        return footAt(c.level(), head);
    }

    /** True when {@code head} is the head of a complete, matching bed pair. */
    public static boolean isBedAt(ServerLevel level, BlockPos head) {
        BlockPos foot = footAt(level, head);
        if (foot == null) {
            return false;
        }
        BlockState footState = level.getBlockState(foot);
        BlockState headState = level.getBlockState(head);
        return footState.is(BlockTags.BEDS)
                && headState.is(BlockTags.BEDS)
                && footState.hasProperty(BlockStateProperties.BED_PART)
                && headState.hasProperty(BlockStateProperties.BED_PART)
                && footState.getValue(BlockStateProperties.BED_PART) == BedPart.FOOT
                && headState.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD
                && footState.getValue(HorizontalDirectionalBlock.FACING)
                        == headState.getValue(HorizontalDirectionalBlock.FACING);
    }

    private static boolean isBed(TaskContext c, BlockPos head) {
        return isBedAt(c.level(), head);
    }

    private static @Nullable BlockPos findBed(TaskContext c) {
        BlockMatcher beds = BlockMatcher.parse("#minecraft:beds").orElse(null);
        if (beds == null) return null;
        var resources = c.resources();
        return resources.knownOrVisible(c.companion(), beds, BED_SEARCH_RADIUS, 16).stream()
                .map(p -> head(c, p))
                .filter(java.util.Objects::nonNull)
                .findFirst()
                .orElse(null);
    }
}
