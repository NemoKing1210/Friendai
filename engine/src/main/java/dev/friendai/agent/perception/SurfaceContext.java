package dev.friendai.agent.perception;

/**
 * Whether the companion is on the surface or underground, and how deep below the column surface it stands. Pure
 * classification: the adapter supplies whether the column is loaded, the feet Y, the heightmap height (the first air
 * cell above the terrain), whether the sky is visible and the light level.
 */
public final class SurfaceContext {
    /** Up to this depth below the surface a covered spot is a shallow cave. */
    public static final int SHALLOW_CAVE_DEPTH = 20;

    /** At or above this light level a covered spot still reads as shallow even when deeper. */
    public static final int LIT_LIGHT_LEVEL = 8;

    /** Where the companion stands relative to the column surface. */
    public enum Zone {
        SURFACE,
        SHALLOW_CAVE,
        DEEP_CAVE,
        UNKNOWN
    }

    /** One classification: the zone and how many blocks below the surface the feet are. */
    public record Reading(Zone zone, int depthBelowSurface) {
        public static final Reading UNKNOWN = new Reading(Zone.UNKNOWN, 0);

        public Reading {
            zone = zone == null ? Zone.UNKNOWN : zone;
            depthBelowSurface = Math.max(0, depthBelowSurface);
        }

        /** The short state-block line, or the empty string when the column is unknown. */
        public String toPromptText() {
            return switch (zone) {
                case UNKNOWN -> "";
                case SURFACE -> "Surface: on the surface";
                case SHALLOW_CAVE ->
                    "Surface: underground, shallow cave"
                            + (depthBelowSurface > 0 ? " (" + depthBelowSurface + " blocks below the surface)" : "");
                case DEEP_CAVE ->
                    "Surface: underground, deep cave (" + depthBelowSurface + " blocks below the surface)";
            };
        }
    }

    private SurfaceContext() {}

    /**
     * Classifies one column observation. An unloaded column is {@link Zone#UNKNOWN}; open sky is the surface; a
     * covered spot is a shallow cave when at most {@link #SHALLOW_CAVE_DEPTH} blocks deep or at least
     * {@link #LIT_LIGHT_LEVEL} light, and a deep cave otherwise.
     */
    public static Reading classify(
            boolean columnLoaded, int feetY, int surfaceHeight, boolean seesSky, int lightLevel) {
        if (!columnLoaded) {
            return Reading.UNKNOWN;
        }
        int depth = Math.max(0, surfaceHeight - feetY);
        if (seesSky) {
            return new Reading(Zone.SURFACE, 0);
        }
        if (depth <= SHALLOW_CAVE_DEPTH || lightLevel >= LIT_LIGHT_LEVEL) {
            return new Reading(Zone.SHALLOW_CAVE, depth);
        }
        return new Reading(Zone.DEEP_CAVE, depth);
    }
}
