package dev.friendai.agent.coordination;

import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Splits one owner's scouting work into distinct compass sectors so two scouts do not rescan the same ground, and
 * reports which sectors were already covered. A verified discovery or an exhausted sector is a typed shared result
 * that the team can reuse instead of sending every worker on the same search.
 */
public final class ScoutSectors {
    public enum Direction {
        NORTH,
        EAST,
        SOUTH,
        WEST
    }

    public record Sector(Direction direction, int ring) {
        public Sector {
            if (direction == null) throw new IllegalArgumentException("direction");
            ring = Math.max(1, ring);
        }
    }

    public record Assignment(CompanionId scout, Sector sector) {}

    public record Outcome(Sector sector, boolean covered, String source, String blocker) {
        public Outcome {
            covered = covered;
            source = source == null ? "" : source;
            blocker = blocker == null ? "" : blocker;
        }
    }

    private ScoutSectors() {}

    /** Assigns distinct sectors to distinct eligible scouts, skipping sectors already covered or in flight. */
    public static List<Assignment> plan(List<CompanionId> scouts, int rings, Set<Sector> covered, Set<Sector> claimed) {
        if (scouts == null || scouts.isEmpty()) return List.of();
        Set<Sector> used = new HashSet<>();
        if (covered != null) used.addAll(covered);
        if (claimed != null) used.addAll(claimed);
        int maxRings = Math.max(1, Math.min(8, rings));
        List<Sector> free = new ArrayList<>();
        for (int ring = 1; ring <= maxRings; ring++) {
            for (Direction direction : Direction.values()) {
                Sector sector = new Sector(direction, ring);
                if (used.add(sector)) free.add(sector);
            }
        }
        List<Assignment> result = new ArrayList<>();
        for (int i = 0; i < scouts.size() && i < free.size(); i++) {
            if (scouts.get(i) != null) result.add(new Assignment(scouts.get(i), free.get(i)));
        }
        return result;
    }

    /** Whether a sector's result may inform follow-up work: only a verified discovery with a concrete source does. */
    public static boolean usable(Outcome outcome) {
        return outcome != null && outcome.covered() && !outcome.source().isBlank();
    }
}
