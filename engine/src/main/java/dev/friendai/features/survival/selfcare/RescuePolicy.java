package dev.friendai.features.survival.selfcare;

import java.util.Optional;

/**
 * Narrow movement self-rescue decisions: at most one action at a time for lava, drowning, walled pits and columns,
 * with a cooldown and stall cap so the layer never fights a task, combat or fire connect. Pure; the server adapter
 * supplies only bounded local facts and uses normal movement/block interaction.
 */
public final class RescuePolicy {
    public static final int DEFAULT_COOLDOWN_TICKS = 20;
    public static final int MAX_STALL_TICKS = 160;

    public enum Action {
        NONE,
        MOVE_TO_LAVA_BANK,
        SURFACE_WATER,
        DIG_AIR_POCKET,
        CLIMB_OUT_OF_PIT,
        DESCEND_COLUMN,
        STEP_DOWN
    }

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
            boolean pausedOrBusy,
            int cooldownTicks,
            int stallTicks) {}

    /** Bounded local probes; none of these may load a chunk or scan more than a small neighbourhood. */
    public interface World {
        boolean safeBank(int dx, int dz);

        boolean openAirAbove(int steps);

        boolean naturalCell(int dx, int dy, int dz);

        boolean protectedCell(int dx, int dy, int dz);
    }

    public record Plan(Action action, int dx, int dz, int dy, int cooldownTicks) {
        public static final Plan NONE = new Plan(Action.NONE, 0, 0, 0, 0);
    }

    private RescuePolicy() {}

    public static Plan decide(Facts facts, World world) {
        if (facts == null || world == null || facts.pausedOrBusy()) return Plan.NONE;
        if (facts.cooldownTicks() > 0 || facts.stallTicks() > MAX_STALL_TICKS) return Plan.NONE;
        if (facts.inLava()) {
            for (int radius = 1; radius <= 2; radius++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        if ((dx != 0 || dz != 0) && world.safeBank(dx, dz)) {
                            return new Plan(
                                    Action.MOVE_TO_LAVA_BANK,
                                    Integer.signum(dx),
                                    Integer.signum(dz),
                                    0,
                                    DEFAULT_COOLDOWN_TICKS);
                        }
                    }
                }
            }
            return Plan.NONE;
        }
        if (facts.headUnderwater() || (facts.airTicks() >= 0 && facts.airTicks() <= 40)) {
            if (world.openAirAbove(Math.min(8, Math.max(1, 64 - Math.max(0, facts.feetY()))))) {
                return new Plan(Action.SURFACE_WATER, 0, 0, 1, DEFAULT_COOLDOWN_TICKS);
            }
            for (int dy = 1; dy <= 2; dy++) {
                if (world.naturalCell(1, dy, 0) && !world.protectedCell(1, dy, 0)) {
                    return new Plan(Action.DIG_AIR_POCKET, 1, 0, dy, DEFAULT_COOLDOWN_TICKS);
                }
            }
            return Plan.NONE;
        }
        if (facts.onOwnColumn()) {
            return new Plan(Action.DESCEND_COLUMN, 0, 0, -1, DEFAULT_COOLDOWN_TICKS);
        }
        if (facts.walledPit() && facts.ownerY() > facts.feetY()) {
            for (int count = 1; count <= 2; count++) {
                if (world.naturalCell(1, count, 0) && !world.protectedCell(1, count, 0)) {
                    return new Plan(Action.CLIMB_OUT_OF_PIT, 1, 0, 1, DEFAULT_COOLDOWN_TICKS);
                }
            }
            return Plan.NONE;
        }
        if (!facts.onGround() && facts.ownerY() < facts.feetY() - 1) {
            return new Plan(Action.STEP_DOWN, 0, 0, -1, DEFAULT_COOLDOWN_TICKS);
        }
        return Plan.NONE;
    }

    /** Exposes a selected plan only when its action is not NONE. */
    public static Optional<Plan> active(Plan plan) {
        return plan == null || plan.action() == Action.NONE ? Optional.empty() : Optional.of(plan);
    }
}
