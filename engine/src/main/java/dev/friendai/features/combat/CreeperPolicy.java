package dev.friendai.features.combat;

/**
 * How to play against a creeper. Pure: the adapter reports the fuse, distance, carried ranged/shield options and
 * whether a retreat step is supported.
 */
public final class CreeperPolicy {
    /** Beyond this distance an already swelling creeper cannot reach the companion before the fuse ends. */
    public static final double BLAST_RADIUS = 5.0;
    /** Below this distance the companion should shield or run instead of drawing. */
    public static final double SHIELD_DISTANCE = 3.5;

    private CreeperPolicy() {}

    public enum Action {
        /** No creeper negotiation needed this tick; normal melee/approach rules apply. */
        NONE,
        /** Keep or open distance while shooting from range. */
        KITE_SHOOT,
        /** Run to a safe, supported refuge before it explodes. */
        RETREAT,
        /** Face it and hold the shield up for the blast. */
        SHIELD,
        /** No ranged or escape option: finish it in melee before the fuse ends. */
        MELEE,
        /** In a roofed space with no supported escape and carried blocks: seal the creeper off behind a wall. */
        WALL
    }

    /**
     * @param swelling the creeper is in its fuse
     * @param distance distance to the creeper
     * @param bowReady a bow and arrows are carried and the lane is clear
     * @param safeAway a supported step away from the creeper exists
     * @param shieldAvailable a shield is carried
     * @param facing the companion faces the creeper closely enough to block
     */
    /**
     * @param enclosed a roofed/closed space with a clear cardinal axis to the creeper and a free two-cell wall location
     * @param carriedBlocks how many solid placeable blocks the companion carries, usable for a wall
     * @param bystanderInWall true when the owner, a sibling or a player occupies the wall cells or the far side
     */
    public record Input(
            boolean swelling,
            double distance,
            boolean bowReady,
            boolean safeAway,
            boolean shieldAvailable,
            boolean facing,
            boolean enclosed,
            int carriedBlocks,
            boolean bystanderInWall) {
        /** The historical shape: no wall tactic considered. */
        public Input(
                boolean swelling,
                double distance,
                boolean bowReady,
                boolean safeAway,
                boolean shieldAvailable,
                boolean facing) {
            this(swelling, distance, bowReady, safeAway, shieldAvailable, facing, false, 0, false);
        }
    }

    public static Action decide(Input input) {
        if (!input.swelling()) {
            if (input.bowReady() && input.distance() >= 4.0 && input.distance() <= 16.0) {
                return Action.KITE_SHOOT;
            }
            return Action.MELEE;
        }
        if (input.bowReady() && input.distance() > SHIELD_DISTANCE) {
            return Action.KITE_SHOOT;
        }
        if (input.safeAway() && input.distance() > SHIELD_DISTANCE) {
            return Action.RETREAT;
        }
        if (input.shieldAvailable() && input.facing()) {
            return Action.SHIELD;
        }
        // A player cornered in a tunnel seals the passage rather than eating the blast: a roofed space, no supported
        // escape, and two carried blocks. It never walls in the owner or a sibling.
        if (input.enclosed() && !input.safeAway() && !input.bystanderInWall() && input.carriedBlocks() >= 2) {
            return Action.WALL;
        }
        if (input.safeAway()) {
            return Action.RETREAT;
        }
        return Action.MELEE;
    }
}
