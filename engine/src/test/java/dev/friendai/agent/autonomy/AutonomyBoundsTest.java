package dev.friendai.agent.autonomy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.foundation.places.PlaceSource;
import dev.friendai.foundation.spatial.Pos;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AutonomyBoundsTest {
    private static Place place(long id, String name, PlaceKind kind, String dimension, int x, int z, int radius) {
        return new Place(
                id,
                name,
                kind,
                "",
                dimension,
                new Pos(x, 64, z),
                radius,
                Set.of(),
                PlaceSource.MANUAL,
                UUID.randomUUID(),
                1,
                1,
                1,
                1,
                "",
                1,
                8);
    }

    private static AutonomyBounds.Policy policy(int limit) {
        return new AutonomyBounds.Policy(List.of("Workshop"), List.of("Grove"), List.of("Deep Mine"), limit);
    }

    @Test
    void eachWorkKindIsAllowedOnlyInsideItsApprovedPlaceAndDimension() {
        List<Place> places = List.of(
                place(1, "Workshop", PlaceKind.HOUSE, "minecraft:overworld", 0, 0, 4),
                place(2, "Grove", PlaceKind.LANDMARK, "minecraft:overworld", 20, 0, 5),
                place(3, "Deep Mine", PlaceKind.MINE, "minecraft:overworld", -20, 0, 4));
        var policy = policy(0);
        assertNull(AutonomyBounds.refusal(policy, places, "minecraft:overworld", pos(3, 64, 0), "build_structure"));
        assertTrue(AutonomyBounds.refusal(policy, places, "minecraft:overworld", pos(6, 64, 0), "place_block")
                .contains("approved construction place"));
        assertNull(AutonomyBounds.refusal(policy, places, "minecraft:overworld", pos(24, 64, 0), "fell_tree"));
        assertTrue(AutonomyBounds.refusal(policy, places, "minecraft:overworld", pos(0, 64, 0), "fell_tree")
                .contains("approved gathering place"));
        assertNull(AutonomyBounds.refusal(policy, places, "minecraft:overworld", pos(-22, 64, 0), "mine_blocks"));
        assertTrue(AutonomyBounds.refusal(policy, places, "minecraft:overworld", pos(0, 64, 0), "mine_blocks")
                .contains("approved mining place"));
        // Another dimension never borrows the overworld place.
        assertTrue(AutonomyBounds.refusal(policy, places, "minecraft:the_nether", pos(3, 64, 0), "place_block")
                .contains("not known in this dimension"));
        // Unlisted tool kinds keep their existing behavior.
        assertNull(AutonomyBounds.refusal(policy, places, "minecraft:overworld", pos(100, 64, 100), "farm"));
    }

    @Test
    void aTravelLimitIsMeasuredFromTheBaseAndIncludesTheBoundary() {
        List<Place> places = List.of(
                place(1, "Base", PlaceKind.HOUSE, "minecraft:overworld", 0, 0, 4),
                place(2, "Grove", PlaceKind.LANDMARK, "minecraft:overworld", 30, 0, 5));
        var policy = new AutonomyBounds.Policy(List.of(), List.of("Grove"), List.of(), 20);
        assertNull(AutonomyBounds.travelRefusal(policy, places, "minecraft:overworld", pos(20, 64, 0)));
        assertNull(AutonomyBounds.travelRefusal(policy, places, "minecraft:overworld", pos(12, 64, 16)));
        String outside = AutonomyBounds.travelRefusal(policy, places, "minecraft:overworld", pos(21, 64, 0));
        assertTrue(outside != null && outside.contains("travel limit") && outside.contains("Base"), outside);
        String nether = AutonomyBounds.travelRefusal(policy, places, "minecraft:the_nether", pos(0, 64, 0));
        assertTrue(nether != null && nether.contains("no remembered base"), nether);
    }

    @Test
    void anUnrestrictedPolicyAllowsWorkAndTheOldSettingsShapeStaysUnrestricted() {
        var empty = AutonomyBounds.Policy.from(AutonomySettings.DEFAULTS);
        assertFalse(empty.restricted());
        assertNull(AutonomyBounds.refusal(empty, List.of(), "minecraft:overworld", pos(0, 0, 0), "build_structure"));
        assertNull(AutonomyBounds.travelRefusal(empty, List.of(), "minecraft:overworld", pos(9999, 64, 9999)));
        assertEquals("mining", AutonomyBounds.workKind("mine_blocks").label());
        assertEquals("gathering", AutonomyBounds.workKind("fell_tree").label());
        assertEquals("construction", AutonomyBounds.workKind("build_structure").label());
        assertEquals("mining", AutonomyBounds.workKind("obtain_item").label());
        assertEquals("mining", AutonomyBounds.workKind("obtain_items").label());
        assertEquals(AutonomyBounds.WorkKind.NONE, AutonomyBounds.workKind("get_food"));
    }

    private static Pos pos(int x, int y, int z) {
        return new Pos(x, y, z);
    }
}
