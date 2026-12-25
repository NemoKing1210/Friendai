package dev.friendai.features.acquisition;

import java.util.Locale;

/**
 * A bounded estimate of how long one acquisition source really takes, in ticks, so the planner can choose between
 * routes that yield the same item instead of ranking by a flat action count.
 *
 * <p>The estimate is a sum of measured pieces a player would also weigh: the walk to the source and back, the
 * per-block break time at the carried tool's speed (or the bare-hand speed), the durability the work spends (so a
 * nearly broken pickaxe loses to a fresh one), furnace fuel and a cook fire, a station's placement, and a hunt or
 * harvest's own fixed cost. The numbers are deliberately conservative defaults, not measurements of the specific
 * world; the point is that a distant source cannot look cheaper than a near one merely because both are one
 * "action". Nothing here loads a chunk or pathfinds: every input is a scalar the caller already has.
 */
public final class RouteCost {
    /** Walking pace used for a straight-line estimate, in blocks per second, close to a player's run. */
    public static final double WALK_BLOCKS_PER_SECOND = 5.6;

    /** A tick per block walked, before the trip's doubling for the return leg. */
    public static final int TICKS_PER_BLOCK = 4;

    /** Fixed cost of starting a mine, a hunt or a harvest, so a single distant block is not free at the spot. */
    public static final int SOURCE_START_TICKS = 20;

    /** Ticks one block of a hard material takes at each tier's tool, measured against stone-like hardness. */
    public static final int IRON_BREAK_TICKS = 8;

    /**
     * Distance used to price a search: a target that has not been located costs a walk of unknown length, so it must
     * never look cheaper than a block the companion can already see.
     */
    public static final double SEARCH_DISTANCE_BLOCKS = 32.0;

    /** The placeholder break duration the fixed-cost model used, so an unmeasured source keeps its old weight. */
    public static final int UNMEASURED_TICKS = 12;

    private RouteCost() {}

    /** A travelled source with its distance, tool and expected yield. */
    public record Leg(double distanceBlocks, int blocksToBreak, ToolNeed tool, boolean returnTrip) {
        public Leg {
            distanceBlocks = Math.max(0.0, distanceBlocks);
            blocksToBreak = Math.max(0, blocksToBreak);
        }
    }

    /**
     * The estimated total ticks of one travelled mine or harvest route.
     *
     * @param yieldPerBlock how many of the wanted item one block gives; a fractional yield still counts the blocks
     */
    public static long travelled(Leg leg, double yieldPerBlock) {
        if (leg == null) return UNMEASURED_TICKS;
        double oneWayMillis = leg.distanceBlocks() / WALK_BLOCKS_PER_SECOND * 1_000.0;
        long walk = (long) Math.ceil((oneWayMillis / 50.0) * (leg.returnTrip() ? 2 : 1));
        long breakTicks = (long) leg.blocksToBreak() * breakTicks(leg.tool());
        return SOURCE_START_TICKS + walk + breakTicks;
    }

    /** Fixed ticks to break one block with the given tool tier; a hand is much slower than a pickaxe. */
    public static int breakTicks(ToolNeed tool) {
        if (tool == null || tool.kind() == ToolKind.HAND) return IRON_BREAK_TICKS * 4;
        return switch (tool.tier()) {
            case NONE, WOOD -> IRON_BREAK_TICKS * 3;
            case STONE -> IRON_BREAK_TICKS * 2;
            case IRON -> IRON_BREAK_TICKS;
            case DIAMOND -> Math.max(1, (int) Math.round(IRON_BREAK_TICKS * 0.7));
            case NETHERITE -> Math.max(1, (int) Math.round(IRON_BREAK_TICKS * 0.6));
        };
    }

    /** The ticks a cook spends: one fuel unit and one smelt per item, rounded up in a furnace's batch. */
    public static long cooking(int count, long cookTicks, boolean hasFuel) {
        long perItem = Math.max(1L, cookTicks);
        long fuel = hasFuel ? 0L : perItem * 8L;
        return fuel + perItem * Math.max(0, count);
    }

    /** The ticks to place a station before a craft, or zero when the station is already beside the companion. */
    public static int stationSetup(boolean stationNearby) {
        return stationNearby ? 0 : SOURCE_START_TICKS * 2;
    }

    /**
     * A tool's effective availability from its remaining durability and the break cost: a worn tool that would break
     * mid-source costs the replacement unless a spare exists. Expressed in ticks so it adds to the same scale.
     */
    public static long toolWear(int blocksToBreak, int breakTicks, int remainingDurability, boolean spareAvailable) {
        if (blocksToBreak <= 0 || remainingDurability < 0) return 0L;
        // Remaining durability is counted in blocks (one point of wear per block, as in vanilla), so the comparison
        // must be against the block count, not against blocks multiplied by the per-block break time.
        if (remainingDurability >= blocksToBreak || spareAvailable) return 0L;
        int needed = blocksToBreak;
        // Half a source's fixed cost for the extra trip to fetch another tool, scaled by how short it is.
        double shortage = 1.0 - (double) remainingDurability / needed;
        return Math.round(SOURCE_START_TICKS * 4L * shortage);
    }

    /** Extra caution and light needed per block travelled on an exposed surface at night. */
    public static final int NIGHT_RISK_TICKS_PER_BLOCK = 2;

    /** The night-travel risk for a known one-way distance on an exposed surface, in ticks. */
    public static long exposure(double oneWayDistanceBlocks, boolean exposedDark, boolean surface) {
        if (!exposedDark || !surface || oneWayDistanceBlocks <= 0) return 0L;
        return (long) Math.ceil(oneWayDistanceBlocks * NIGHT_RISK_TICKS_PER_BLOCK);
    }

    /** The night-travel risk of a remembered or searched trip known only by its estimated round-trip ticks. */
    public static long exposureFromTicks(long tripTicks, boolean exposedDark, boolean surface) {
        if (!exposedDark || !surface || tripTicks <= 0) return 0L;
        return Math.max(1L, Math.round(tripTicks * 0.75));
    }

    /** A stable short name for one estimate, for the decision log; never user-facing text. */
    public static String describe(long ticks) {
        return "est=" + Math.max(0L, ticks) + "t";
    }

    /** The canonical dimension token a route belongs to, so a cross-dimension source is never silently discounted. */
    public static boolean sameDimension(String left, String right) {
        return left != null && right != null && left.toLowerCase(Locale.ROOT).equals(right.toLowerCase(Locale.ROOT));
    }
}
