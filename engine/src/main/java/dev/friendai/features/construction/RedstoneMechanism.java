package dev.friendai.features.construction;

import java.util.Locale;
import java.util.Optional;

/** Bounded redstone mechanism facts: what delay vanilla uses and which simple outcomes are legal. */
public final class RedstoneMechanism {
    private RedstoneMechanism() {}

    public enum Kind {
        PISTON,
        DISPENSER,
        HOPPER,
        SORTER;

        public static Optional<Kind> parse(String raw) {
            if (raw == null || raw.isBlank()) return Optional.empty();
            return switch (raw.strip().toLowerCase(Locale.ROOT)) {
                case "piston" -> Optional.of(PISTON);
                case "dispenser" -> Optional.of(DISPENSER);
                case "hopper" -> Optional.of(HOPPER);
                case "sorter" -> Optional.of(SORTER);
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

    /** Hopper capacity (five slots of sixty-four) used by vanilla comparator signal math. */
    public static final int CONTAINER_CAPACITY = 320;

    /** Classic impulse sorter filter load: slot 0 target items plus one filler in each other slot. */
    public static final int SORTER_BASELINE_COUNT = 45;

    /** Comparator signal strength with only the baseline filter load present. */
    public static final int SORTER_BASELINE_SIGNAL = 2;

    /** Comparator signal strength once one extra matching item merges into the filter. */
    public static final int SORTER_TRIGGER_SIGNAL = 3;

    /** Dust cells needed to turn the 2-to-3 comparator step into a binary repeater input. */
    public static final int SORTER_DUSTS = 3;

    /** Ticks the task allows the built sorter to route its two test items. */
    public static final int SORTER_TEST_WAIT_TICKS = 240;

    /** A bounded filter-hopper load: matching items in slot 0 and one non-empty filler stack per other slot. */
    public record SorterFilter(int targetCount, int[] fillerSlots) {
        public SorterFilter {
            fillerSlots = fillerSlots.clone();
            if (targetCount < 1 || fillerSlots.length != 4) {
                throw new IllegalArgumentException("a sorter filter needs one target slot and four filler slots");
            }
            int total = targetCount;
            for (int count : fillerSlots) {
                if (count < 1) throw new IllegalArgumentException("every filler slot must hold at least one item");
                total += count;
            }
            if (total != SORTER_BASELINE_COUNT) {
                throw new IllegalArgumentException("sorter filter baseline must total " + SORTER_BASELINE_COUNT);
            }
        }

        public int[] fillerSlotsCopy() {
            return fillerSlots.clone();
        }
    }

    /** Vanilla container comparator signal strength for a hopper holding {@code totalItems} items. */
    public static int containerSignal(int totalItems) {
        if (totalItems <= 0) return 0;
        int signal = Math.floorDiv(14 * Math.min(totalItems, CONTAINER_CAPACITY), CONTAINER_CAPACITY) + 1;
        return Math.min(15, signal);
    }

    /**
     * Computes the classic 45-item sorter filter load for a target stack size and a filler stack size. Slot 0
     * leaves room for one extra matching item to merge so the comparator reaches signal 3; the four filler slots are
     * each non-empty and must fit in a single filler stack. Empty when the items cannot form the load.
     */
    public static Optional<SorterFilter> sorterFilter(int targetStackSize, int fillerStackSize) {
        if (targetStackSize < 2 || fillerStackSize < 2) return Optional.empty();
        int target = Math.min(41, targetStackSize - 1);
        int fillers = SORTER_BASELINE_COUNT - target;
        if (fillers < 4 || fillers > fillerStackSize * 4) return Optional.empty();
        int[] slots = {1, 1, 1, 1};
        int remaining = fillers - 4;
        for (int slot = 0; slot < 4 && remaining > 0; slot++) {
            int add = Math.min(remaining, fillerStackSize - 1);
            slots[slot] += add;
            remaining -= add;
        }
        if (remaining != 0) return Optional.empty();
        return Optional.of(new SorterFilter(target, slots));
    }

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
        return complete(kind, pistonExtended, hopperEmpty, dispenserEmpty, false);
    }

    /** Whether the observable effect is complete for the mechanism, including the sorter's two-destination check. */
    public static boolean complete(
            Kind kind, boolean pistonExtended, boolean hopperEmpty, boolean dispenserEmpty, boolean sorterRouted) {
        return switch (kind) {
            case PISTON -> pistonExtended;
            case HOPPER -> hopperEmpty;
            case DISPENSER -> dispenserEmpty;
            case SORTER -> sorterRouted;
        };
    }
}
