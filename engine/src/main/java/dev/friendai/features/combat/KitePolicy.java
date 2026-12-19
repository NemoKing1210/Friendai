package dev.friendai.features.combat;

/**
 * Moving while drawing a bow or recovering with food. Pure: the adapter checks the ground and executes at most
 * one safe step.
 */
public final class KitePolicy {
    /** A target closer than this while drawing or healing is too close to stand still. */
    public static final double CLOSE_THREAT_DISTANCE = 3.5;
    /** Stop backing off once the target is this fraction of the desired range away. */
    public static final double COMFORT_FRACTION = 0.75;

    private KitePolicy() {}

    public enum Mode {
        HOLD,
        KEEP_DISTANCE,
        FALL_BACK
    }

    /**
     * @param distance current distance to the target
     * @param desiredDistance the range the companion wants to keep (bow range, or a safe healing gap)
     * @param drawingBow the companion is holding a drawn bow or crossbow
     * @param healing the companion is eating or drinking to recover
     * @param safeAway a direct step away from the target is safe
     * @param cornered the companion cannot step away
     */
    public record Input(
            double distance,
            double desiredDistance,
            boolean drawingBow,
            boolean healing,
            boolean safeAway,
            boolean cornered) {}

    public record Output(Mode mode, boolean moveAway, double desiredDistance) {}

    public static Output decide(Input input) {
        double desired = Math.max(2.0, input.desiredDistance());
        if (input.cornered() || !input.safeAway()) {
            return new Output(Mode.HOLD, false, desired);
        }
        boolean threatened = input.healing() || input.drawingBow();
        if (!threatened) {
            return new Output(Mode.HOLD, false, desired);
        }
        if (input.distance() < CLOSE_THREAT_DISTANCE) {
            return new Output(Mode.FALL_BACK, true, desired);
        }
        if (input.drawingBow() && input.distance() < desired * COMFORT_FRACTION) {
            return new Output(Mode.KEEP_DISTANCE, true, desired);
        }
        if (input.healing() && input.distance() < desired * COMFORT_FRACTION) {
            return new Output(Mode.FALL_BACK, true, desired);
        }
        return new Output(Mode.HOLD, false, desired);
    }
}
