package dev.friendai.features.combat;

/**
 * Melee spacing and dodging between swings. Pure: the adapter gathers the distances and reports which step
 * directions are physically safe, then turns the result into one checked move.
 */
public final class SpacingPolicy {
    /** A step sideways during the swing cooldown stays at the edge of reach instead of leaving the fight. */
    public static final double STRAFE_FORWARD = 0.25;
    /** A second threat inside reach means the companion backs out so two mobs do not hit together. */
    public static final int CROWD_WITHIN_REACH = 2;

    private SpacingPolicy() {}

    public enum Mode {
        /** Attack now: cooldown is ready and the target is in reach. */
        STRIKE,
        /** Close the remaining distance. */
        APPROACH,
        /** Circle the target while the swing recharges. */
        STRAFE,
        /** Step away from the target, usually to keep only one mob in reach. */
        BACK_OFF,
        /** No safe movement this tick; hold position and swing when ready. */
        HOLD
    }

    /**
     * @param distance current distance to the target
     * @param reach melee reach against this target
     * @param attackReady the swing cooldown is ready
     * @param threatsInReach how many hostile mobs are inside melee reach (the current target included)
     * @param safeAway a step directly away from the target is supported and clear
     * @param safeSide a sideways step around the target is supported and clear
     */
    public record Input(
            double distance,
            double reach,
            boolean attackReady,
            int threatsInReach,
            boolean safeAway,
            boolean safeSide) {}

    /**
     * @param forward relative movement along the target direction (+1 toward, -1 away, 0 hold)
     * @param strafe sideways component magnitude (0..1)
     * @param desiredDistance the distance band the companion tries to keep
     */
    public record Output(Mode mode, double forward, double strafe, double desiredDistance) {}

    public static Output decide(Input input) {
        double reach = Math.max(0.5, input.reach());
        double desired = Math.max(1.5, reach - 0.25);
        if (input.attackReady() && input.distance() <= reach + 0.35) {
            return new Output(Mode.STRIKE, 0.0, 0.0, desired);
        }
        if (input.distance() > reach + 1.2) {
            // Approach outside reach; the adapter keeps the target in sight while closing.
            return new Output(Mode.APPROACH, 1.0, 0.0, desired);
        }
        if (input.attackReady()) {
            return new Output(Mode.APPROACH, 0.6, input.safeSide() ? 0.4 : 0.0, desired);
        }
        int threats = Math.max(1, input.threatsInReach());
        if (threats >= CROWD_WITHIN_REACH && input.safeAway()) {
            return new Output(Mode.BACK_OFF, -1.0, input.safeSide() ? 0.4 : 0.0, Math.max(desired, reach + 1.0));
        }
        if (input.safeSide()) {
            return new Output(Mode.STRAFE, STRAFE_FORWARD, 1.0, desired);
        }
        if (input.safeAway()) {
            return new Output(Mode.BACK_OFF, -1.0, 0.0, desired);
        }
        return new Output(Mode.HOLD, 0.0, 0.0, desired);
    }
}
