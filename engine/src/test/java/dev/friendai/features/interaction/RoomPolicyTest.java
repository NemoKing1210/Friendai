package dev.friendai.features.interaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class RoomPolicyTest {
    private static RoomPolicy.Room room() {
        return new RoomPolicy.Room(List.of(), 0, 0, 0, 4, 3, 4);
    }

    private static RoomPolicy.Facts facts(boolean inside, boolean ownerInside, boolean clear, boolean openedByUs) {
        return new RoomPolicy.Facts(ownerInside, inside, clear, false, false, false, false, false, false, openedByUs);
    }

    @Test
    void choosesNearestWoodenDoorWithinReach() {
        var near = new RoomPolicy.Door(1, 0, 0, true, false, false, false);
        var far = new RoomPolicy.Door(9, 0, 0, true, false, false, false);
        var iron = new RoomPolicy.Door(0, 0, 0, false, false, false, false);
        assertEquals(Optional.of(near), RoomPolicy.chooseDoor(List.of(far, iron, near), 0, 0, 0));
        assertTrue(RoomPolicy.chooseDoor(List.of(far, iron), 0, 0, 0).isEmpty());
    }

    @Test
    void closesOnlyOwnOpenedWoodenDoorWhenClear() {
        var door = new RoomPolicy.Door(1, 0, 0, true, true, false, true);
        assertTrue(RoomPolicy.shouldCloseBehind(door, facts(true, true, true, true)));
        assertFalse(RoomPolicy.shouldCloseBehind(door, facts(true, true, false, true)), "doorway busy");
        assertFalse(RoomPolicy.shouldCloseBehind(door, facts(true, true, true, false)), "was already open before us");
        var powered = new RoomPolicy.Door(1, 0, 0, true, true, true, true);
        assertFalse(RoomPolicy.shouldCloseBehind(powered, facts(true, true, true, true)));
        var alreadyOpen = new RoomPolicy.Door(1, 0, 0, true, true, false, false);
        assertFalse(RoomPolicy.shouldCloseBehind(alreadyOpen, facts(true, true, true, true)));
    }

    @Test
    void anOutsideCompanionEntersToReachAnInsideThreat() {
        var inside = new RoomPolicy.Threat("zombie-in", 2, 0, 2, true);
        var door = new RoomPolicy.Door(1, 0, 0, true, true, false, true);
        assertEquals(
                RoomPolicy.Action.ENTER,
                RoomPolicy.decide(facts(false, true, true, true), room(), List.of(inside), door),
                "an inside threat is a reason to enter, not to circle the house");
    }

    @Test
    void fightsOnlyInsideThreatsAndHoldsOrExitsByRules() {
        var inside = new RoomPolicy.Threat("zombie-in", 2, 0, 2, true);
        var outside = new RoomPolicy.Threat("zombie-out", 20, 0, 20, true);
        assertTrue(RoomPolicy.isInside(room(), inside));
        assertFalse(RoomPolicy.isInside(room(), outside));
        assertEquals(Optional.of(inside), RoomPolicy.nearestInsideThreat(room(), List.of(outside, inside), 4, 0, 4));
        var door = new RoomPolicy.Door(1, 0, 0, true, true, false, true);
        assertEquals(
                RoomPolicy.Action.FIGHT_INSIDE,
                RoomPolicy.decide(facts(true, true, true, true), room(), List.of(outside, inside), door));
        assertEquals(
                RoomPolicy.Action.CLOSE_BEHIND,
                RoomPolicy.decide(facts(true, true, true, true), room(), List.of(outside), door));
        var closed = new RoomPolicy.Door(1, 0, 0, true, false, false, true);
        assertEquals(
                RoomPolicy.Action.HOLD,
                RoomPolicy.decide(facts(true, true, true, true), room(), List.of(outside), closed));
        assertEquals(
                RoomPolicy.Action.ENTER,
                RoomPolicy.decide(facts(false, true, true, true), room(), List.of(outside), door));
        assertEquals(
                RoomPolicy.Action.EXIT, RoomPolicy.decide(facts(true, false, true, true), room(), List.of(), door));
        var stopped = new RoomPolicy.Facts(true, true, true, false, true, false, false, false, false, true);
        assertEquals(RoomPolicy.Action.EXIT, RoomPolicy.decide(stopped, room(), List.of(), door));
        var noRoute = new RoomPolicy.Facts(true, true, true, false, false, false, false, true, false, true);
        assertEquals(RoomPolicy.Action.EXIT, RoomPolicy.decide(noRoute, room(), List.of(), door));
        assertEquals(RoomPolicy.Action.REFUSE, RoomPolicy.decide(facts(true, true, true, true), null, List.of(), door));
    }
}
