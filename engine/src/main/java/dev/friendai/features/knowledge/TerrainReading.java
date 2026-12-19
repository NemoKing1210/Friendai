package dev.friendai.features.knowledge;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Pure bounded local terrain reading and remembered-sighting escort policy. The reading is built only from facts a
 * caller already sampled inside the sight budget (no scans or chunk loads), formats a compact answer and classifies
 * biome/water/slope/cave hints. Sightings keep a remembered vantage point with caps, invalidate when the block is gone,
 * choose the nearest valid target and report found/disproved/unreachable outcomes.
 */
public final class TerrainReading {
    public static final int MAX_LINES = 8;
    public static final int MAX_TEXT = 600;
    public static final int MAX_SIGHTINGS = 64;

    public record Sample(
            int x,
            int y,
            int z,
            String biome,
            int surfaceY,
            boolean water,
            boolean caveOpening,
            boolean underground,
            int slopeDx,
            int slopeDz,
            List<String> nearbyBlocks) {
        public Sample {
            biome = biome == null ? "" : biome.strip();
            nearbyBlocks = nearbyBlocks == null ? List.of() : List.copyOf(nearbyBlocks);
        }
    }

    public enum Hint {
        BIOME,
        WATER_FORD,
        CAVE_OPENING,
        DESCENT,
        SLOPE,
        FREE_FALL
    }

    public record Reading(List<Hint> hints, String text) {
        public Reading {
            hints = List.copyOf(hints);
        }
    }

    public record Sighting(
            String id,
            String kind,
            String dimension,
            int vantageX,
            int vantageY,
            int vantageZ,
            int targetX,
            int targetY,
            int targetZ,
            String label,
            boolean targetStillPresent) {
        public Sighting {
            if (id == null || id.isBlank() || kind == null || kind.isBlank()) {
                throw new IllegalArgumentException("sighting id and kind required");
            }
            dimension = dimension == null ? "" : dimension;
            label = label == null ? "" : label.strip();
        }
    }

    public enum EscortOutcome {
        FOUND,
        DISPROVED,
        UNREACHABLE,
        NO_SIGHTING
    }

    private TerrainReading() {}

    public static List<Hint> classify(Sample sample) {
        if (sample == null) return List.of();
        List<Hint> hints = new ArrayList<>();
        if (!sample.biome().isEmpty()) hints.add(Hint.BIOME);
        if (sample.water()) hints.add(Hint.WATER_FORD);
        if (sample.caveOpening()) hints.add(Hint.CAVE_OPENING);
        if (sample.underground() || sample.y() < sample.surfaceY() - 2) hints.add(Hint.DESCENT);
        if (Math.abs(sample.slopeDx()) >= 2 || Math.abs(sample.slopeDz()) >= 2) hints.add(Hint.SLOPE);
        long drop = (long) sample.surfaceY() - sample.y();
        if (!sample.underground() && sample.surfaceY() > 0 && drop > 6) hints.add(Hint.FREE_FALL);
        return List.copyOf(hints);
    }

    /** Compact bounded answer mentioning only the supplied first-hit facts. */
    public static String format(Sample sample) {
        if (sample == null) return "No local terrain reading is available.";
        List<String> lines = new ArrayList<>();
        lines.add("Position " + sample.x() + " " + sample.y() + " " + sample.z()
                + (sample.biome().isEmpty() ? "" : " in " + sample.biome()) + ".");
        lines.add("Surface is at y=" + sample.surfaceY() + (sample.water() ? " with water." : "."));
        if (sample.caveOpening()) lines.add("A cave opening is visible nearby.");
        if (sample.underground()) lines.add("You are underground; the nearest way out is toward the surface.");
        if (Math.abs(sample.slopeDx()) >= 2 || Math.abs(sample.slopeDz()) >= 2) {
            lines.add("The ground slopes " + direction(sample.slopeDx(), sample.slopeDz()) + ".");
        }
        if (!sample.nearbyBlocks().isEmpty()) {
            lines.add("Nearby: " + String.join(", ", sample.nearbyBlocks()).strip() + ".");
        }
        return String.join("\n", lines.subList(0, Math.min(MAX_LINES, lines.size())));
    }

    private static String direction(int dx, int dz) {
        if (Math.abs(dx) >= Math.abs(dz)) return dx > 0 ? "east" : "west";
        return dz > 0 ? "south" : "north";
    }

    /** Adds/replaces a sighting under the per-dimension cap, evicting the oldest entry. */
    public static List<Sighting> remember(List<Sighting> current, Sighting sighting) {
        if (sighting == null) return current == null ? List.of() : List.copyOf(current);
        List<Sighting> next = new ArrayList<>(current == null ? List.of() : current);
        next.removeIf(old -> old.id().equals(sighting.id()) && old.dimension().equals(sighting.dimension()));
        next.add(sighting);
        while (next.size() > MAX_SIGHTINGS) next.removeFirst();
        return List.copyOf(next);
    }

    public static List<Sighting> inDimension(List<Sighting> sightings, String dimension) {
        if (sightings == null) return List.of();
        return sightings.stream().filter(s -> s.dimension().equals(dimension)).toList();
    }

    /** Picks the nearest valid sighting of the requested kind; entries whose target vanished are ignored. */
    public static Optional<Sighting> select(
            List<Sighting> sightings, String dimension, String kind, int fromX, int fromZ, int maxDistance) {
        if (sightings == null || dimension == null) return Optional.empty();
        Sighting best = null;
        long bestDistance = Long.MAX_VALUE;
        long maxSquared = (long) Math.max(0, maxDistance) * Math.max(0, maxDistance);
        for (Sighting sighting : sightings) {
            if (!sighting.dimension().equals(dimension)) continue;
            if (kind != null && !kind.isBlank() && !sighting.kind().equalsIgnoreCase(kind)) continue;
            if (!sighting.targetStillPresent()) continue;
            long dx = sighting.vantageX() - fromX;
            long dz = sighting.vantageZ() - fromZ;
            long distance = dx * dx + dz * dz;
            if (distance > maxSquared) continue;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = sighting;
            }
        }
        return Optional.ofNullable(best);
    }

    public static EscortOutcome arrivalOutcome(Sighting sighting, boolean targetObserved, boolean vantageReachable) {
        if (sighting == null) return EscortOutcome.NO_SIGHTING;
        if (!vantageReachable) return EscortOutcome.UNREACHABLE;
        return targetObserved && sighting.targetStillPresent() ? EscortOutcome.FOUND : EscortOutcome.DISPROVED;
    }

    public static Optional<String> label(Sighting sighting) {
        if (sighting == null) return Optional.empty();
        String name = sighting.label().isEmpty() ? sighting.kind() : sighting.label();
        return Optional.of(name.toLowerCase(Locale.ROOT) + " near " + sighting.vantageX() + " " + sighting.vantageY()
                + " " + sighting.vantageZ() + " in " + sighting.dimension());
    }
}
