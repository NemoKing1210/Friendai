package dev.friendai.agent.perception;

import dev.friendai.foundation.spatial.RelativeDirection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * One compact, bounded answer to "what does the world look like from underground right now?". Pure text with no
 * Minecraft types: the adapter measures one bounded scan and this class keeps the model-facing sentence short.
 */
public final class UndergroundSurvey {

    /** The most ores and fluids one snapshot names; the rest is a count. */
    public static final int MAX_ORES = 3;

    public static final int MAX_FLUIDS = 2;

    /** Hard cap so an unexpected list can never grow a tool result past the prompt budget. */
    public static final int MAX_TEXT = 360;

    private static final int MAX_NAME = 32;

    /**
     * One visible block by its offset from the companion. {@code dy} is positive above the companion and negative
     * below; the horizontal direction is relative to the companion's facing when rendered.
     */
    public record Sighting(String name, int distance, double dx, double dz, int dy) {
        public Sighting {
            name = Objects.requireNonNullElse(name, "?");
            if (name.length() > MAX_NAME) {
                name = name.substring(0, MAX_NAME);
            }
            distance = Math.max(1, distance);
        }

        public String direction(double yawDegrees) {
            return RelativeDirection.relativeTo(yawDegrees, dx, dz);
        }
    }

    /**
     * @param yaw the companion's Minecraft yaw in degrees (0 = south, -90 = east)
     * @param underground whether the companion has no open sky above it
     * @param depthBelowSurface blocks from the companion's feet up to the surface, or zero when unknown
     * @param radius the scan radius the lists were gathered with
     */
    public record Snapshot(
            int x,
            int y,
            int z,
            double yaw,
            int light,
            float health,
            float maxHealth,
            int food,
            boolean underground,
            int depthBelowSurface,
            int radius,
            List<Sighting> ores,
            List<Sighting> fluids) {
        public Snapshot {
            ores = List.copyOf(ores == null ? List.of() : ores);
            fluids = List.copyOf(fluids == null ? List.of() : fluids);
            depthBelowSurface = Math.max(0, depthBelowSurface);
            radius = Math.max(1, radius);
        }
    }

    private UndergroundSurvey() {}

    /** The bounded sentence a model reads; never longer than {@link #MAX_TEXT}. */
    public static String text(Snapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        StringBuilder out = new StringBuilder();
        if (snapshot.underground()) {
            out.append("Underground at Y=").append(snapshot.y());
            if (snapshot.depthBelowSurface() > 0) {
                out.append(" (").append(snapshot.depthBelowSurface()).append(" blocks below the surface)");
            }
        } else {
            out.append("Above ground at Y=").append(snapshot.y());
        }
        out.append(", facing ")
                .append(RelativeDirection.facing(snapshot.yaw()))
                .append(", light ")
                .append(snapshot.light())
                .append(", health ")
                .append(number(snapshot.health()))
                .append('/')
                .append(number(snapshot.maxHealth()))
                .append(", hunger ")
                .append(snapshot.food())
                .append('.');
        out.append("\nVisible ores: ")
                .append(sightings(snapshot.ores(), snapshot.yaw(), snapshot.radius(), MAX_ORES))
                .append('.');
        out.append("\nVisible fluids: ")
                .append(sightings(snapshot.fluids(), snapshot.yaw(), snapshot.radius(), MAX_FLUIDS))
                .append('.');
        if (out.length() <= MAX_TEXT) {
            return out.toString();
        }
        out.setLength(MAX_TEXT - 3);
        return out.append("...").toString();
    }

    private static String sightings(List<Sighting> sightings, double yaw, int radius, int limit) {
        if (sightings.isEmpty()) {
            return "none within " + radius + " blocks";
        }
        int shown = Math.min(limit, sightings.size());
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < shown; i++) {
            if (i > 0) {
                text.append("; ");
            }
            Sighting sighting = sightings.get(i);
            text.append(sighting.name())
                    .append(' ')
                    .append(sighting.distance())
                    .append(" blocks ")
                    .append(sighting.direction(yaw));
            if (sighting.dy() != 0) {
                text.append(", ").append(Math.abs(sighting.dy())).append(sighting.dy() > 0 ? " up" : " down");
            }
        }
        if (sightings.size() > shown) {
            text.append(" (+").append(sightings.size() - shown).append(" more)");
        }
        return text.toString();
    }

    private static String number(float value) {
        if (value == Math.rint(value)) {
            return String.valueOf((int) value);
        }
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
