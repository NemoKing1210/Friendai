package dev.friendai.features.combat;

/**
 * Where to step when a second threat is close enough to flank. Pure geometry: the adapter checks the ground before
 * the step, this class only decides the direction.
 */
public final class GroupPressure {
    private GroupPressure() {}

    public record Step(double dx, double dz) {}

    /**
     * A unit step perpendicular to the line to the current target, on the side that moves away from the second
     * threat. Keeping the target direction as the reference keeps the target inside melee reach while the step
     * breaks the second attacker's line.
     */
    public static Step sidestep(
            double selfX, double selfZ, double targetX, double targetZ, double otherX, double otherZ) {
        double dx = targetX - selfX;
        double dz = targetZ - selfZ;
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length < 1.0E-9) {
            return new Step(1.0, 0.0);
        }
        double ux = dx / length;
        double uz = dz / length;
        double px = -uz;
        double pz = ux;
        double otherSide = px * (otherX - selfX) + pz * (otherZ - selfZ);
        if (otherSide > 0.0) {
            px = -px;
            pz = -pz;
        }
        return new Step(px, pz);
    }

    /** Explosive mobs are answered first, then ranged shooters, then healers; routine melee is last. */
    public static double priorityBonus(boolean explosive, boolean ranged, boolean healer) {
        double bonus = 0.0;
        if (explosive) {
            bonus += 60.0;
        }
        if (ranged) {
            bonus += 30.0;
        }
        if (healer) {
            bonus += 25.0;
        }
        return bonus;
    }

    /** A unit step directly away from a point; zero when the points coincide. */
    public static Step awayFrom(double selfX, double selfZ, double otherX, double otherZ) {
        double dx = selfX - otherX;
        double dz = selfZ - otherZ;
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length < 1.0E-9) {
            return new Step(0.0, 0.0);
        }
        return new Step(dx / length, dz / length);
    }

    /** A unit step away from the centroid of several threats, or zero when there are none. */
    public static Step awayFromAll(double selfX, double selfZ, double... threatXZ) {
        if (threatXZ.length < 2 || threatXZ.length % 2 != 0) {
            return new Step(0.0, 0.0);
        }
        double cx = 0.0;
        double cz = 0.0;
        int count = threatXZ.length / 2;
        for (int i = 0; i < threatXZ.length; i += 2) {
            cx += threatXZ[i];
            cz += threatXZ[i + 1];
        }
        return awayFrom(selfX, selfZ, cx / count, cz / count);
    }
}
