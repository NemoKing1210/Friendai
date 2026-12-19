package dev.friendai.agent.coordination;

import dev.friendai.foundation.spatial.Pos;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Pure, bounded yield rule for siblings sharing a narrow passage or station. A companion doing work keeps the way;
 * an idle or following sibling steps aside. Ties break by companion id so two idle companions never both wait or both
 * move on the same tick.
 */
public final class SiblingYield {
    public record Sibling(UUID id, Pos position, boolean working) {
        public Sibling {
            if (id == null) throw new IllegalArgumentException("id");
            if (position == null) throw new IllegalArgumentException("position");
        }
    }

    /** What a companion is doing with its body right now, highest claim to the spot first. */
    public enum Role {
        /** Standing at work, such as mining, building, fighting or an explicit wait: keeps the spot. */
        WORKING,
        /** Walking a route: passes a waiting sibling, avoids a working one and yields to a lower id traveller. */
        TRAVELLING,
        /** Idle, staying or parked near the owner: clears the way for anyone who needs to pass. */
        WAITING
    }

    private SiblingYield() {}

    /** True when {@code self} should clear the way for {@code other}. */
    public static boolean yields(UUID selfId, boolean selfWorking, Sibling other) {
        if (selfId == null || other == null || selfId.equals(other.id())) return false;
        if (selfWorking != other.working()) return !selfWorking;
        return selfId.compareTo(other.id()) < 0;
    }

    /**
     * Role-aware passage rule: a working companion keeps its spot; a waiting one steps aside for a worker or a
     * traveller; a traveller steps aside for a worker and, against another traveller, only the lower id yields so a
     * head-on pair never both backs away. Two waiting or two working companions never disturb each other.
     */
    public static boolean yields(UUID selfId, Role selfRole, UUID otherId, Role otherRole) {
        if (selfId == null || otherId == null || selfId.equals(otherId) || selfRole == null || otherRole == null) {
            return false;
        }
        if (selfRole == Role.WORKING || otherRole == Role.WAITING) return false;
        if (selfRole == Role.WAITING) return true;
        // Both are travelling: a deterministic loser clears the passage while the other keeps walking.
        return otherRole == Role.TRAVELLING && selfId.compareTo(otherId) < 0;
    }

    /**
     * Candidate cells beside the line from {@code self} to {@code blocker}, nearest first. The caller checks that a
     * candidate is standable and not claimed by another sibling; this policy only orders where to step.
     */
    public static List<Pos> sideSteps(Pos self, Pos blocker) {
        if (self == null || blocker == null) return List.of();
        int dx = Integer.compare(blocker.x(), self.x());
        int dz = Integer.compare(blocker.z(), self.z());
        List<Pos> steps = new ArrayList<>(4);
        if (dx == 0 && dz == 0) {
            steps.add(new Pos(self.x() + 1, self.y(), self.z()));
            steps.add(new Pos(self.x() - 1, self.y(), self.z()));
            steps.add(new Pos(self.x(), self.y(), self.z() + 1));
            steps.add(new Pos(self.x(), self.y(), self.z() - 1));
            return List.copyOf(steps);
        }
        if (dx != 0) {
            steps.add(new Pos(self.x(), self.y(), self.z() + 1));
            steps.add(new Pos(self.x(), self.y(), self.z() - 1));
        }
        if (dz != 0) {
            steps.add(new Pos(self.x() + 1, self.y(), self.z()));
            steps.add(new Pos(self.x() - 1, self.y(), self.z()));
        }
        // A one-cell passage has no room beside the blocker; backing out along the approach still clears it.
        steps.add(new Pos(self.x() - dx, self.y(), self.z() - dz));
        steps.sort(Comparator.comparingLong(pos -> {
            long dxStep = (long) pos.x() - self.x();
            long dzStep = (long) pos.z() - self.z();
            return dxStep * dxStep + dzStep * dzStep;
        }));
        return List.copyOf(steps);
    }

    /** The nearest side step that is free to stand on, or empty when the passage has no room. */
    public static java.util.Optional<Pos> freeSideStep(Pos self, Pos blocker, java.util.function.Predicate<Pos> free) {
        if (free == null) return java.util.Optional.empty();
        for (Pos step : sideSteps(self, blocker)) {
            if (free.test(step)) return java.util.Optional.of(step);
        }
        return java.util.Optional.empty();
    }

    /** True when the two cells are close enough that one body blocks the other's path. */
    public static boolean obstructs(Pos a, Pos b) {
        if (a == null || b == null) return false;
        long dx = (long) a.x() - b.x();
        long dz = (long) a.z() - b.z();
        long dy = (long) a.y() - b.y();
        return Math.abs(dy) <= 1 && dx * dx + dz * dz <= 2;
    }
}
