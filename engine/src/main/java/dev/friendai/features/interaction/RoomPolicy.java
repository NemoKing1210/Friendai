package dev.friendai.features.interaction;

import java.util.List;
import java.util.Optional;

/**
 * Pure room-entry policy: interior hints from the owner's enclosed neighbourhood and nearby doors/walls, which door to
 * use, whether to close it behind the companion (only a door the companion opened, once the doorway is clear and the
 * door is not a redstone gate), inside-vs-outside threat scoping and exit conditions.
 */
public final class RoomPolicy {
    public static final int DOOR_REACH = 3;

    public record Room(List<int[]> cells, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        public boolean contains(int x, int y, int z) {
            return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
        }
    }

    public record Door(
            int x, int y, int z, boolean wooden, boolean open, boolean redstonePowered, boolean openedByUs) {}

    public record Threat(String id, int x, int y, int z, boolean hostile) {}

    public record Facts(
            boolean ownerInside,
            boolean companionInside,
            boolean doorwayClear,
            boolean ownerGaveNewOrder,
            boolean stopped,
            boolean dangerOutsideOnly,
            boolean doorRemoved,
            boolean noRoute,
            boolean redstoneGate,
            boolean openedByUs) {}

    public enum Action {
        ENTER,
        CLOSE_BEHIND,
        HOLD,
        FIGHT_INSIDE,
        EXIT,
        REFUSE
    }

    private RoomPolicy() {}

    /** Chooses the nearest wooden door within reach that is closed or already passable; empty when none applies. */
    public static Optional<Door> chooseDoor(List<Door> doors, int fromX, int fromY, int fromZ) {
        if (doors == null) return Optional.empty();
        Door best = null;
        long bestDistance = Long.MAX_VALUE;
        for (Door door : doors) {
            if (door == null || !door.wooden()) continue;
            long dx = door.x() - fromX;
            long dy = door.y() - fromY;
            long dz = door.z() - fromZ;
            long distance = dx * dx + dy * dy + dz * dz;
            if (distance <= (long) DOOR_REACH * DOOR_REACH && distance < bestDistance) {
                bestDistance = distance;
                best = door;
            }
        }
        return Optional.ofNullable(best);
    }

    /** Closes a door only when the companion opened it, the doorway is clear and nobody else's gate is powered. */
    public static boolean shouldCloseBehind(Door door, Facts facts) {
        if (door == null || facts == null) return false;
        return facts.openedByUs()
                && door.openedByUs()
                && door.wooden()
                && door.open()
                && !door.redstonePowered()
                && !facts.redstoneGate()
                && facts.doorwayClear()
                && facts.companionInside()
                && facts.ownerInside();
    }

    /** True when a threat is inside the room bounds; outside threats are ignored while holding the room. */
    public static boolean isInside(Room room, Threat threat) {
        return room != null && threat != null && room.contains(threat.x(), threat.y(), threat.z());
    }

    public static Optional<Threat> nearestInsideThreat(
            Room room, List<Threat> threats, int fromX, int fromY, int fromZ) {
        if (room == null || threats == null) return Optional.empty();
        Threat best = null;
        long bestDistance = Long.MAX_VALUE;
        for (Threat threat : threats) {
            if (threat == null || !threat.hostile() || !isInside(room, threat)) continue;
            long dx = threat.x() - fromX;
            long dy = threat.y() - fromY;
            long dz = threat.z() - fromZ;
            long distance = dx * dx + dy * dy + dz * dz;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = threat;
            }
        }
        return Optional.ofNullable(best);
    }

    /** Decides one bounded room action for this tick. */
    public static Action decide(Facts facts, Room room, List<Threat> threats, Door door) {
        if (facts == null) return Action.REFUSE;
        if (facts.stopped()
                || facts.ownerGaveNewOrder()
                || !facts.ownerInside()
                || facts.doorRemoved()
                || facts.noRoute()) {
            return Action.EXIT;
        }
        if (room == null) return Action.REFUSE;
        // The companion must be inside before it can hold or fight: a threat inside the room is a reason to come in,
        // not a reason to keep circling outside the door.
        if (!facts.companionInside()) return Action.ENTER;
        if (nearestInsideThreat(room, threats, 0, 0, 0).isPresent()) return Action.FIGHT_INSIDE;
        if (shouldCloseBehind(door, facts)) return Action.CLOSE_BEHIND;
        return Action.HOLD;
    }
}
