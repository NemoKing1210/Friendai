package dev.friendai.features.knowledge.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class StructurePolicyTest {
    @Test
    void everyCataloguedStructureHasADimensionAndStrategy() {
        for (String id : StructureMarkers.ids()) {
            var policy = StructurePolicy.get(id).orElseThrow(() -> new AssertionError("no policy for " + id));
            assertFalse(policy.dimensions().isEmpty(), id);
            assertTrue(
                    policy.strategy() == StructurePolicy.Strategy.SURFACE
                            || policy.strategy() == StructurePolicy.Strategy.UNDERGROUND
                            || policy.strategy() == StructurePolicy.Strategy.NETHER
                            || policy.strategy() == StructurePolicy.Strategy.OCEAN
                            || policy.strategy() == StructurePolicy.Strategy.INDIRECT,
                    id);
        }
    }

    @Test
    void theSevenNamedKindsAreCovered() {
        assertEquals(7, StructurePolicy.requiredIds().size());
        for (String id : StructurePolicy.requiredIds()) {
            assertTrue(StructureMarkers.get(id).isPresent(), "markers for " + id);
            assertTrue(StructurePolicy.get(id).isPresent(), "policy for " + id);
        }
    }

    @Test
    void dimensionsMatchTheStructure() {
        assertEquals(Set.of(StructurePolicy.OVERWORLD), StructurePolicy.dimensions("village"));
        assertEquals(Set.of(StructurePolicy.OVERWORLD), StructurePolicy.dimensions("minecraft:stronghold"));
        assertEquals(Set.of(StructurePolicy.NETHER), StructurePolicy.dimensions("minecraft:nether_fortress"));
        assertEquals(Set.of(StructurePolicy.NETHER), StructurePolicy.dimensions("bastion_remnant"));
        assertEquals(Set.of(StructurePolicy.OVERWORLD), StructurePolicy.dimensions("ancient_city"));
        assertEquals(Set.of(StructurePolicy.END), StructurePolicy.dimensions("end_city"));
        assertEquals(Set.of(StructurePolicy.END), StructurePolicy.dimensions("end_ship"));
        assertEquals(Set.of(StructurePolicy.END), StructurePolicy.dimensions("end_gateway"));
        assertTrue(StructurePolicy.dimensions("minecraft:doom_castle").isEmpty());
        assertTrue(StructurePolicy.dimensions(null).isEmpty());
    }

    @Test
    void anUnknownDimensionNeverMatches() {
        assertTrue(StructurePolicy.eligible("village", StructurePolicy.OVERWORLD));
        assertFalse(StructurePolicy.eligible("village", StructurePolicy.NETHER));
        assertFalse(StructurePolicy.eligible("nether_fortress", StructurePolicy.OVERWORLD));
        assertFalse(StructurePolicy.eligible("village", ""));
        assertFalse(StructurePolicy.eligible("village", null));
        assertFalse(StructurePolicy.eligible("doom_castle", StructurePolicy.OVERWORLD));
    }

    @Test
    void strategySeparatesVerifiedMarkersFromIndirectClues() {
        assertEquals(
                StructurePolicy.Strategy.INDIRECT,
                StructurePolicy.get("stronghold").orElseThrow().strategy());
        assertEquals(
                StructurePolicy.Strategy.UNDERGROUND,
                StructurePolicy.get("ancient_city").orElseThrow().strategy());
        assertEquals(
                StructurePolicy.Strategy.OCEAN,
                StructurePolicy.get("ocean_monument").orElseThrow().strategy());
        assertEquals(
                StructurePolicy.Strategy.NETHER,
                StructurePolicy.get("bastion_remnant").orElseThrow().strategy());
    }

    @Test
    void structureTargetUsesThePolicyDimensions() {
        var village = StructureMarkers.get("village").orElseThrow();
        var target = new TargetKind.Structure("minecraft:village", village.markers(), village.minimum(), 64);
        assertEquals(Set.of(StructurePolicy.OVERWORLD), target.dimensions());
        assertTrue(target.dimensions().contains(StructurePolicy.OVERWORLD));
    }

    @Test
    void naturalNetherMaterialsAndOneStrongholdBrickAreNotEnoughProof() {
        var bastion = StructureMarkers.get("minecraft:bastion_remnant").orElseThrow();
        assertFalse(bastion.markers().contains("minecraft:blackstone"), "natural blackstone is not a bastion marker");
        assertFalse(bastion.markers().contains("minecraft:magma_block"), "natural magma is not a bastion marker");
        assertTrue(bastion.minimum() >= 2, "a bastion needs corroborating structure blocks");

        var stronghold = StructureMarkers.get("minecraft:stronghold").orElseThrow();
        assertFalse(
                stronghold.markers().contains("minecraft:mossy_stone_bricks"),
                "an ordinary stronghold wall brick does not prove the End portal room");
        assertTrue(stronghold.markers().contains("minecraft:end_portal_frame"));
        var bastionTarget =
                new TargetKind.Structure("minecraft:bastion_remnant", bastion.markers(), bastion.minimum(), 64);
        assertTrue(bastionTarget.matches(new TargetKind.CandidateFacts(
                new dev.friendai.foundation.spatial.Pos(0, 64, 0),
                StructurePolicy.NETHER,
                "",
                Set.of("minecraft:polished_blackstone_bricks", "minecraft:chiseled_polished_blackstone"),
                Set.of(),
                Set.of(),
                Set.of())));
        assertFalse(bastionTarget.matches(new TargetKind.CandidateFacts(
                new dev.friendai.foundation.spatial.Pos(0, 64, 0),
                StructurePolicy.NETHER,
                "",
                Set.of("minecraft:blackstone", "minecraft:magma_block"),
                Set.of(),
                Set.of(),
                Set.of())));
    }

    @Test
    void endStructuresRequireStructureSpecificMarkers() {
        var city = StructureMarkers.get("minecraft:end_city").orElseThrow();
        assertTrue(city.minimum() >= 2);
        assertFalse(city.markers().contains("minecraft:end_stone"), "natural end stone is not an End city marker");
        assertTrue(city.markers().contains("minecraft:purpur_block"));

        var ship = StructureMarkers.get("minecraft:end_ship").orElseThrow();
        assertTrue(ship.markers().contains("minecraft:dragon_head"));
        assertTrue(ship.minimum() >= 2);

        var gateway = StructureMarkers.get("minecraft:end_gateway").orElseThrow();
        assertTrue(gateway.markers().contains("minecraft:end_gateway"));
        assertEquals(
                StructurePolicy.Strategy.INDIRECT,
                StructurePolicy.get("minecraft:end_gateway").orElseThrow().strategy());
    }

    @Test
    void oceanMonumentMarkersStaySpecificToTheMonument() {
        var monument = StructureMarkers.get("minecraft:ocean_monument").orElseThrow();
        assertTrue(monument.markers().contains("minecraft:prismarine"));
        assertTrue(monument.markers().contains("minecraft:sea_lantern"));
        assertEquals(
                StructurePolicy.Strategy.OCEAN,
                StructurePolicy.get("minecraft:ocean_monument").orElseThrow().strategy());
        assertTrue(StructurePolicy.eligible("minecraft:ocean_monument", StructurePolicy.OVERWORLD));
        assertFalse(StructurePolicy.eligible("minecraft:ocean_monument", StructurePolicy.NETHER));
    }

    @Test
    void oceanMonumentTargetNeedsAMonumentMarker() {
        var monument = StructureMarkers.get("minecraft:ocean_monument").orElseThrow();
        var target = new TargetKind.Structure("minecraft:ocean_monument", monument.markers(), monument.minimum(), 64);
        var at = new dev.friendai.foundation.spatial.Pos(0, 64, 0);
        assertTrue(target.matches(new TargetKind.CandidateFacts(
                at, StructurePolicy.OVERWORLD, "", Set.of("minecraft:prismarine"), Set.of(), Set.of(), Set.of())));
        assertFalse(target.matches(new TargetKind.CandidateFacts(
                at,
                StructurePolicy.OVERWORLD,
                "",
                Set.of("minecraft:stone", "minecraft:water"),
                Set.of(),
                Set.of(),
                Set.of())));
    }

    @Test
    void normalizeAddsTheDefaultNamespace() {
        assertEquals("minecraft:village", StructurePolicy.normalize("Village"));
        assertEquals("minecraft:village", StructurePolicy.normalize("minecraft:village"));
        assertEquals("", StructurePolicy.normalize("  "));
        assertEquals("", StructurePolicy.normalize(null));
        assertEquals(
                List.of("minecraft:ancient_city", "minecraft:bastion_remnant"),
                StructurePolicy.ids().stream()
                        .filter(id -> id.endsWith("ancient_city") || id.endsWith("bastion_remnant"))
                        .toList());
    }

    @Test
    void aMonsterRoomIsCataloguedWithItsSpawnerClue() {
        var entry = StructureMarkers.get("minecraft:monster_room").orElseThrow();
        assertTrue(entry.markers().contains("minecraft:spawner"));
        assertEquals(Set.of(StructurePolicy.OVERWORLD), StructurePolicy.dimensions("minecraft:monster_room"));
    }
}
