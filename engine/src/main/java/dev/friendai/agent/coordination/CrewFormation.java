package dev.friendai.agent.coordination;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Bounded travelling formation for same-owner followers: distinct slots around the followed target in open terrain
 * and single-file spacing through constrained passages. It is pure geometry; navigation and collision stay with the
 * ordinary follow task and movement helpers.
 */
public final class CrewFormation {
    /** One relative slot: lateral offset to the right of travel, forward offset along the look direction. */
    public record Slot(double right, double forward, boolean singleFile) {}

    /** Minimum spacing between two adjacent creatures in open terrain. */
    public static final double OPEN_SPACING = 1.8;
    /** Spacing in a one-block-wide passage or stair. */
    public static final double FILE_SPACING = 1.5;

    private CrewFormation() {}

    /**
     * Slots for {@code count} followers, index 0 being the earliest roster companion. Open slots fan out behind and
     * to alternating sides; constrained slots line up one behind another on the centre line.
     */
    public static List<Slot> slots(int count, boolean constrained) {
        int n = Math.max(0, count);
        List<Slot> result = new ArrayList<>(n);
        if (constrained) {
            for (int i = 0; i < n; i++) {
                result.add(new Slot(0.0, -FILE_SPACING * (i + 1), true));
            }
            return List.copyOf(result);
        }
        for (int i = 0; i < n; i++) {
            int row = i / 2 + 1;
            double lateral = (i % 2 == 0 ? 1.0 : -1.0) * OPEN_SPACING * row;
            double behind = -OPEN_SPACING * (row == 1 ? 1.0 : 0.75);
            result.add(new Slot(lateral, behind, false));
        }
        return List.copyOf(result);
    }

    /**
     * The stable order followers take slots in: roster creation order, then identity. A working or independently
     * tasked companion is excluded before calling this, so it never wastes a travelling slot.
     */
    public static <T> List<T> ordered(List<T> followers, Comparator<T> order) {
        if (followers == null || followers.isEmpty()) return List.of();
        if (order == null) return List.copyOf(followers);
        List<T> sorted = new ArrayList<>(followers);
        sorted.sort(order);
        return List.copyOf(sorted);
    }

    /** Relative slot of one follower among {@code count} followers, or the base slot for an empty/unknown index. */
    public static Slot slotFor(int index, int count, boolean constrained) {
        List<Slot> all = slots(count, constrained);
        if (all.isEmpty()) return new Slot(0.0, 0.0, constrained);
        return all.get(Math.max(0, Math.min(all.size() - 1, index)));
    }

    /** True when an open slot would overlap another slot or stray too far for a safe regrouping step. */
    public static boolean validOffset(double right, double forward, double maxDistance) {
        if (!Double.isFinite(right) || !Double.isFinite(forward)) return false;
        return Math.hypot(right, forward) <= Math.max(0.5, maxDistance);
    }
}
