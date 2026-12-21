package dev.friendai.features.construction;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Pure bounded cobblestone-generator plan: compact flat natural site near the owner, channel/collection hole, wall
 * leak cells, one water source cell and one lava cell, required buckets/walls/tools, typed refusals for the Nether,
 * slopes, water, protected/foreign cells and missing materials, interrupted-state reconstruction and bucket/ice
 * accounting with empty buckets returned.
 */
public final class CobbleGenPlan {
    public static final int REQUIRED_WALLS = 4;

    public enum Refusal {
        NETHER,
        NOT_FLAT,
        WATER_AT_SITE,
        PROTECTED_OR_FOREIGN,
        MISSING_LAVA,
        MISSING_WATER_OR_ICE,
        MISSING_WALLS,
        MISSING_TOOL,
        SITE_BUSY
    }

    public record SiteFacts(
            String dimension,
            boolean flat,
            boolean waterAtSite,
            boolean protectedOrForeign,
            boolean siteBusy,
            boolean hasLavaBucket,
            boolean hasWaterBucket,
            boolean hasIce,
            int solidBlocks,
            boolean hasPickaxe) {}

    public record Cell(int x, int y, int z, Role role) {}

    public enum Role {
        CHANNEL,
        HOLE,
        WALL,
        WATER_SOURCE,
        LAVA_CELL,
        OUTPUT
    }

    public record Plan(List<Cell> cells, int wallBlocksNeeded) {
        public Plan {
            cells = List.copyOf(cells);
        }
    }

    public sealed interface Result permits Planned, Refused {}

    public record Planned(Plan plan) implements Result {}

    public record Refused(Refusal reason) implements Result {}

    public record State(
            boolean channelDug, boolean wallsBuilt, boolean waterPlaced, boolean lavaPlaced, int collected) {
        public static State empty() {
            return new State(false, false, false, false, 0);
        }
    }

    public record Accounting(
            boolean lavaConsumed, boolean waterOrIceConsumed, int emptyBucketsReturned, int wallsUsed) {}

    private CobbleGenPlan() {}

    /** The fixed compact shape relative to the anchor (the air cell above the site's ground corner). */
    public static Plan layout() {
        List<Cell> cells = List.of(
                new Cell(0, -1, 0, Role.LAVA_CELL),
                new Cell(1, -1, 0, Role.CHANNEL),
                new Cell(2, -1, 0, Role.CHANNEL),
                new Cell(3, -1, 0, Role.OUTPUT),
                // The water cell sits directly beside the dead-end output, reached after three lava steps.
                new Cell(4, -1, 0, Role.WATER_SOURCE),
                // A one-block hole beside the water cell keeps the flow contained and collects stray drips.
                new Cell(5, -1, 0, Role.HOLE),
                new Cell(0, 0, -1, Role.WALL),
                new Cell(1, 0, -1, Role.WALL),
                new Cell(2, 0, -1, Role.WALL),
                new Cell(3, 0, -1, Role.WALL));
        return new Plan(cells, REQUIRED_WALLS);
    }

    /** Plan cells relative to the anchor (surface block in front of the companion). */
    public static Result plan(SiteFacts facts) {
        if (facts == null) return new Refused(Refusal.NOT_FLAT);
        if (facts.dimension() != null
                && facts.dimension().toLowerCase(java.util.Locale.ROOT).contains("nether")) {
            return new Refused(Refusal.NETHER);
        }
        if (!facts.flat()) return new Refused(Refusal.NOT_FLAT);
        if (facts.waterAtSite()) return new Refused(Refusal.WATER_AT_SITE);
        if (facts.protectedOrForeign()) return new Refused(Refusal.PROTECTED_OR_FOREIGN);
        if (facts.siteBusy()) return new Refused(Refusal.SITE_BUSY);
        if (!facts.hasLavaBucket()) return new Refused(Refusal.MISSING_LAVA);
        if (!facts.hasWaterBucket() && !facts.hasIce()) return new Refused(Refusal.MISSING_WATER_OR_ICE);
        if (facts.solidBlocks() < REQUIRED_WALLS) return new Refused(Refusal.MISSING_WALLS);
        if (!facts.hasPickaxe()) return new Refused(Refusal.MISSING_TOOL);
        return new Planned(layout());
    }

    /** Reconstructs what interrupted work already committed from real world observations; never repeats a cell. */
    public static State reconstruct(
            boolean channelBlockIsAir,
            boolean wallsPresent,
            boolean waterCellHasWater,
            boolean lavaCellHasLava,
            int collectedCobble) {
        return new State(
                channelBlockIsAir, wallsPresent, waterCellHasWater, lavaCellHasLava, Math.max(0, collectedCobble));
    }

    public static Optional<State> nextStep(State state) {
        if (state == null) return Optional.empty();
        if (!state.channelDug())
            return Optional.of(
                    new State(true, state.wallsBuilt(), state.waterPlaced(), state.lavaPlaced(), state.collected()));
        if (!state.wallsBuilt())
            return Optional.of(new State(true, true, state.waterPlaced(), state.lavaPlaced(), state.collected()));
        if (!state.waterPlaced())
            return Optional.of(new State(true, true, true, state.lavaPlaced(), state.collected()));
        if (!state.lavaPlaced()) return Optional.of(new State(true, true, true, true, state.collected()));
        return Optional.empty();
    }

    /**
     * Places water/lava in a fixed order; ice is a real water substitute and every empty bucket returns to the bag.
     * An ice build pours no water bucket, so it returns only the lava bucket once and consumes no water.
     */
    public static Accounting accounting(boolean usedIce, int wallsUsed) {
        return usedIce
                ? new Accounting(true, false, 1, Math.max(0, wallsUsed))
                : new Accounting(true, true, 2, Math.max(0, wallsUsed));
    }

    /** Stop/cancel always moves the companion to a safe adjacent cell, never leaving it inside lava or fire. */
    public static String safeExitCell() {
        return "adjacent outside cell at the anchor side";
    }

    public static boolean finished(State state, boolean outputHasCobble, int collectedTarget) {
        return state != null
                && outputHasCobble
                && state.channelDug()
                && state.wallsBuilt()
                && state.waterPlaced()
                && state.lavaPlaced()
                && state.collected() >= Math.max(1, collectedTarget);
    }

    /** Cells that must never be placed in/adjacent to lava/water leaks outside the bounded plan. */
    public static List<Cell> leakWalls(Plan plan) {
        List<Cell> walls = new ArrayList<>();
        for (Cell cell : plan.cells()) if (cell.role() == Role.WALL) walls.add(cell);
        return List.copyOf(walls);
    }
}
