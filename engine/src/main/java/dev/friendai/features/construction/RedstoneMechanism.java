package dev.friendai.features.construction;

import java.util.Locale;
import java.util.Optional;

/** Bounded redstone mechanism facts: what delay vanilla uses and which simple outcomes are legal. */
public final class RedstoneMechanism {
    private RedstoneMechanism() {}

    public enum Kind {
        PISTON,
        DISPENSER,
        HOPPER;

        public static Optional<Kind> parse(String raw) {
            if (raw == null || raw.isBlank()) return Optional.empty();
            return switch (raw.strip().toLowerCase(Locale.ROOT)) {
                case "piston" -> Optional.of(PISTON);
                case "dispenser" -> Optional.of(DISPENSER);
                case "hopper" -> Optional.of(HOPPER);
                default -> Optional.empty();
            };
        }
    }

    public enum PistonOutcome {
        RETRACTED,
        EXTENDED,
        BLOCKED
    }

    /** Vanilla piston extension settles within two game ticks; the task waits this bounded margin. */
    public static final int PISTON_SETTLE_TICKS = 20;

    /** Vanilla dispenser cooldown after a firing. */
    public static final int DISPENSER_COOLDOWN_TICKS = 4;

    /** Vanilla hopper transfer cooldown. */
    public static final int HOPPER_TRANSFER_TICKS = 8;

    /** Maximum ticks a task waits for a mechanism's observable effect before reporting failure. */
    public static final int EFFECT_WAIT_TICKS = 60;

    /** A piston extends only when powered and its front block can be pushed without an immovable blocker. */
    public static PistonOutcome piston(boolean powered, boolean frontPushable, boolean destinationClear) {
        if (!powered) return PistonOutcome.RETRACTED;
        if (!frontPushable || !destinationClear) return PistonOutcome.BLOCKED;
        return PistonOutcome.EXTENDED;
    }

    /** A dispenser fires at most once per cooldown while powered. */
    public static boolean dispenserFires(int cooldownTicks, boolean powered) {
        return powered && cooldownTicks <= 0;
    }

    /** How many items a hopper moves in one cooldown tick: one, bounded by available stock. */
    public static int hopperMoved(int available) {
        return available <= 0 ? 0 : 1;
    }

    /** Whether the observable effect is complete for the mechanism. */
    public static boolean complete(Kind kind, boolean pistonExtended, boolean hopperEmpty, boolean dispenserEmpty) {
        return switch (kind) {
            case PISTON -> pistonExtended;
            case HOPPER -> hopperEmpty;
            case DISPENSER -> dispenserEmpty;
        };
    }
}
