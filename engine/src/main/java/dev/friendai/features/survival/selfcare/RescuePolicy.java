package dev.friendai.features.survival.selfcare;

import java.util.Optional;

/**
 * Narrow movement self-rescue decisions: at most one action at a time for lava, drowning, walled pits and columns, with
 * a cooldown and stall cap so the layer never fights a task, combat or fire connect. Pure; the server adapter supplies
 * only bounded local facts and uses normal movement/block interaction.
 *
 * <p>Every escape sweep is omnidirectional and prefers the nearest viable cell, with a stable direction order so two
 * equal distances always choose the same way. The air scan is relative to the companion's own head, never an absolute
 * altitude, so the same decision holds at sea level and deep underground. An imminent hazard (lava, drowning, air
 * running out) is allowed to act even while another reflex holds the body; only an explicit owner pause stops it.
 */
public final class RescuePolicy {
    public static final int DEFAULT_COOLDOWN_TICKS = 20;
    public static final int MAX_STALL_TICKS = 160;

    /** The horizontal reach of an air-pocket, pit-exit or bank sweep; bounded so no decision scans further. */
    public static final int SWEEP_RADIUS = 2;

    /** The horizontal reach of the nearest dry-bank search when no air pocket is within arm's reach. */
    public static final int DRY_EXIT_RADIUS = 6;

    /** Air is at most this low before a submerged companion without water breathing counts as drowning. */
    public static final int DIVING_AIR_THRESHOLD = 100;

    public enum Action {
        NONE,
        MOVE_TO_LAVA_BANK,
        SURFACE_WATER,
        DIG_AIR_POCKET,
        SWIM_TO_DRY_EXIT,
        PLACE_AIR_POCKET,
        CLIMB_OUT_OF_PIT,
        DESCEND_COLUMN,
        STEP_DOWN
    }

    /**
     * One bounded observation for a rescue decision. {@code busy} means another reflex (combat, self-care, a task)
     * holds the body; {@code paused} means the owner paused or stopped the work, which outranks even a hazard.
     */
    public record Facts(
            boolean inLava,
            boolean headUnderwater,
            int airTicks,
            int feetY,
            boolean onGround,
            int ownerY,
            boolean enclosed,
            boolean walledPit,
            boolean onOwnColumn,
            boolean busy,
            boolean paused,
            int cooldownTicks,
            int stallTicks,
            boolean canBreatheUnderwater,
            boolean waterBreathing) {
        /**
         * A fact set from before an owner pause was a separate field. The old flag meant "another reflex holds the
         * body", so it maps to busy only: a hazard may still preempt a busy sibling, which is the whole point of the
         * split. Callers that know about an owner pause pass it explicitly. Breathing defaults to ordinary lungs, so
         * callers that do not model water effects keep the immediate drowning rescue.
         */
        public Facts(
                boolean inLava,
                boolean headUnderwater,
                int airTicks,
                int feetY,
                boolean onGround,
                int ownerY,
                boolean enclosed,
                boolean walledPit,
                boolean onOwnColumn,
                boolean busy,
                boolean paused,
                int cooldownTicks,
                int stallTicks) {
            this(
                    inLava,
                    headUnderwater,
                    airTicks,
                    feetY,
                    onGround,
                    ownerY,
                    enclosed,
                    walledPit,
                    onOwnColumn,
                    busy,
                    paused,
                    cooldownTicks,
                    stallTicks,
                    false,
                    false);
        }

        public Facts(
                boolean inLava,
                boolean headUnderwater,
                int airTicks,
                int feetY,
                boolean onGround,
                int ownerY,
                boolean enclosed,
                boolean walledPit,
                boolean onOwnColumn,
                boolean busy,
                int cooldownTicks,
                int stallTicks) {
            this(
                    inLava,
                    headUnderwater,
                    airTicks,
                    feetY,
                    onGround,
                    ownerY,
                    enclosed,
                    walledPit,
                    onOwnColumn,
                    busy,
                    false,
                    cooldownTicks,
                    stallTicks,
                    false,
                    false);
        }

        /** True when this body keeps its air under water without needing to surface. */
        public boolean breathesWater() {
            return canBreatheUnderwater || waterBreathing;
        }
    }

    /** Bounded local probes; none of these may load a chunk or scan more than a small neighbourhood. */
    public interface World {
        boolean safeBank(int dx, int dz);

        boolean openAirAbove(int steps);

        boolean naturalCell(int dx, int dy, int dz);

        boolean protectedCell(int dx, int dy, int dz);

        /**
         * True when the cell offset from the companion's feet is a dry standing exit: passable air at feet and head
         * over safe solid ground, inside loaded chunks and outside protected places.
         */
        default boolean dryExit(int dx, int dy, int dz) {
            return false;
        }

        /**
         * True when the water cell offset from the companion's head can hold a placed door or block (it has a sturdy
         * neighbour face and protection allows it) and the companion carries a suitable block.
         */
        default boolean placeablePocket(int dx, int dy, int dz) {
            return false;
        }
    }

    public record Plan(Action action, int dx, int dz, int dy, int cooldownTicks) {
        public static final Plan NONE = new Plan(Action.NONE, 0, 0, 0, 0);
    }

    /**
     * The four horizontal escape directions, nearest-first by squared distance (the axis directions before the
     * diagonals) and otherwise in a fixed order, so an equal-distance choice is always the same one.
     */
    private static final int[][] DIRECTIONS = {{0, -1}, {0, 1}, {-1, 0}, {1, 0}, {-1, -1}, {-1, 1}, {1, -1}, {1, 1}};

    private RescuePolicy() {}

    public static Plan decide(Facts facts, World world) {
        if (facts == null || world == null) return Plan.NONE;
        if (facts.paused()) return Plan.NONE;
        if (urgent(facts)) {
            // A life-threatening hazard outranks another reflex: combat, eating or a running task must not keep the
            // companion in lava or under water. The cooldown still applies so the rescue cannot restart every tick.
            if (facts.cooldownTicks() > 0 || facts.stallTicks() > MAX_STALL_TICKS) return Plan.NONE;
            return urgentPlan(facts, world);
        }
        if (facts.busy()) return Plan.NONE;
        if (facts.cooldownTicks() > 0 || facts.stallTicks() > MAX_STALL_TICKS) return Plan.NONE;
        if (facts.onOwnColumn()) {
            return new Plan(Action.DESCEND_COLUMN, 0, 0, -1, DEFAULT_COOLDOWN_TICKS);
        }
        if (facts.walledPit() && facts.ownerY() > facts.feetY()) {
            Plan climb = climbOut(world);
            return climb == null ? Plan.NONE : climb;
        }
        if (!facts.onGround() && facts.ownerY() < facts.feetY() - 1) {
            return new Plan(Action.STEP_DOWN, 0, 0, -1, DEFAULT_COOLDOWN_TICKS);
        }
        return Plan.NONE;
    }

    /**
     * Lava, a nearly empty air bar, or a submerged companion whose breath reserve is actually running low: the hazards
     * a rescue must act on immediately. A dive with air above the safety threshold, or any dive under a water
     * breathing effect or natural water breathing, is allowed to continue instead of being interrupted.
     */
    public static boolean urgent(Facts facts) {
        if (facts == null) return false;
        if (facts.inLava()) return true;
        if (facts.breathesWater()) return false;
        if (facts.airTicks() >= 0 && facts.airTicks() <= 40) return true;
        return facts.headUnderwater() && facts.airTicks() <= DIVING_AIR_THRESHOLD;
    }

    private static Plan urgentPlan(Facts facts, World world) {
        if (facts.inLava()) {
            Plan bank = nearestBank(world);
            return bank == null ? Plan.NONE : bank;
        }
        // Drowning: swim to open air directly above the head first, then look for a pocket in any direction. The scan
        // is bounded and relative to the head, so a deep cave and a shallow lake take the same decision.
        if (world.openAirAbove(AIR_SCAN)) {
            return new Plan(Action.SURFACE_WATER, 0, 0, 1, DEFAULT_COOLDOWN_TICKS);
        }
        Plan pocket = airPocket(world);
        if (pocket != null) return pocket;
        Plan dry = nearestDryExit(world);
        if (dry != null) return dry;
        Plan placed = placeablePocket(world);
        return placed == null ? Plan.NONE : placed;
    }

    /** One adjacent water cell where a carried block can be placed as a breathing pocket. */
    private static Plan placeablePocket(World world) {
        for (int[] direction : DIRECTIONS) {
            for (int dy = 0; dy <= 1; dy++) {
                if (world.placeablePocket(direction[0], dy, direction[1])) {
                    return new Plan(Action.PLACE_AIR_POCKET, direction[0], direction[1], dy, DEFAULT_COOLDOWN_TICKS);
                }
            }
        }
        return null;
    }

    /** The most cells above the head one drowning decision inspects. */
    public static final int AIR_SCAN = 16;

    /**
     * The nearest safe lava bank, preferring the axis directions and using a fixed order for equal distances. The
     * radius loop is the outer loop so a two-block bank in an early direction never beats a one-block bank in a later
     * one.
     */
    private static Plan nearestBank(World world) {
        for (int radius = 1; radius <= SWEEP_RADIUS; radius++) {
            for (int[] direction : DIRECTIONS) {
                int dx = direction[0] * radius;
                int dz = direction[1] * radius;
                if (world.safeBank(dx, dz)) {
                    return new Plan(
                            Action.MOVE_TO_LAVA_BANK,
                            Integer.signum(dx),
                            Integer.signum(dz),
                            0,
                            DEFAULT_COOLDOWN_TICKS);
                }
            }
        }
        return null;
    }

    /** An enclosed air pocket one or two blocks away in any direction, preferring the nearest unprotected natural one. */
    private static Plan airPocket(World world) {
        for (int dy = 1; dy <= 2; dy++) {
            for (int[] direction : DIRECTIONS) {
                if (world.naturalCell(direction[0], dy, direction[1])
                        && !world.protectedCell(direction[0], dy, direction[1])) {
                    return new Plan(Action.DIG_AIR_POCKET, direction[0], direction[1], dy, DEFAULT_COOLDOWN_TICKS);
                }
            }
        }
        return null;
    }

    /**
     * The nearest dry standing cell within {@link #DRY_EXIT_RADIUS}, nearest-first by squared ground distance and
     * otherwise in the fixed direction order. The body swims toward it instead of digging an adjacent pocket when no
     * dry land is within two blocks.
     */
    private static Plan nearestDryExit(World world) {
        for (int radius = 1; radius <= DRY_EXIT_RADIUS; radius++) {
            for (int[] direction : DIRECTIONS) {
                int dx = direction[0] * radius;
                int dz = direction[1] * radius;
                for (int dy = 0; dy <= 1; dy++) {
                    if (world.dryExit(dx, dy, dz)) {
                        return new Plan(Action.SWIM_TO_DRY_EXIT, dx, dz, dy, DEFAULT_COOLDOWN_TICKS);
                    }
                }
            }
        }
        return null;
    }

    /**
     * A natural, unprotected exit one block up in any direction that leads out of the pit, nearest first. The cell
     * above the exit must be clear of solid blocks too: the body stands in the exit and its head occupies the cell
     * above, so an exit with rock above it would only give the retry loop another "pit step blocked".
     */
    private static Plan climbOut(World world) {
        for (int[] direction : DIRECTIONS) {
            int dx = direction[0];
            int dz = direction[1];
            if (world.naturalCell(dx, 1, dz)
                    && world.naturalCell(dx, 2, dz)
                    && !world.protectedCell(dx, 1, dz)
                    && !world.protectedCell(dx, 2, dz)) {
                return new Plan(Action.CLIMB_OUT_OF_PIT, dx, dz, 1, DEFAULT_COOLDOWN_TICKS);
            }
        }
        return null;
    }

    /** Exposes a selected plan only when its action is not NONE. */
    public static Optional<Plan> active(Plan plan) {
        return plan == null || plan.action() == Action.NONE ? Optional.empty() : Optional.of(plan);
    }
}
