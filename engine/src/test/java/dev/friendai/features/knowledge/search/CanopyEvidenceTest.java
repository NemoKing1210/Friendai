package dev.friendai.features.knowledge.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CanopyEvidenceTest {
    @Test
    void aWoodSearchThatSawLeavesWithoutATrunkNamesTheNearTree() {
        Optional<String> note = CanopyEvidence.approachNote(
                ResourceFamily.ANY_WOOD, Set.of("minecraft:spruce_leaves", "minecraft:grass_block"));
        assertTrue(note.isPresent(), "leaves are approach evidence for a wood search");
        assertTrue(note.get().contains("saw leaves but not a trunk"), note.get());
        assertTrue(note.get().contains("mine it there"), note.get());
    }

    @Test
    void aWoodSearchThatSawATrunkGetsNoCanopyNote() {
        // The trunk itself was seen, so the search is not in the "close but unconfirmed" state.
        assertFalse(CanopyEvidence.approachNote(
                        ResourceFamily.ANY_WOOD, Set.of("minecraft:spruce_log", "minecraft:spruce_leaves"))
                .isPresent());
    }

    @Test
    void aNonWoodFamilyOrNoLeavesGetsNoCanopyNote() {
        assertFalse(
                CanopyEvidence.approachNote("minecraft:iron_ore", Set.of("minecraft:oak_leaves"))
                        .isPresent(),
                "leaves say nothing about an ore");
        assertFalse(
                CanopyEvidence.approachNote(ResourceFamily.ANY_WOOD, Set.of("minecraft:stone"))
                        .isPresent(),
                "no leaves, no canopy note");
        assertEquals(Optional.empty(), CanopyEvidence.approachNote(null, Set.of("minecraft:oak_leaves")));
    }

    @Test
    void theMapOverloadReadsOnlyTheIds() {
        Optional<String> note = CanopyEvidence.approachNote(
                ResourceFamily.ANY_WOOD, Map.of("a", "minecraft:birch_leaves", "b", "minecraft:grass_block"));
        assertTrue(note.isPresent(), note.toString());
        assertTrue(CanopyEvidence.isLeaf("minecraft:oak_leaves"));
        assertFalse(CanopyEvidence.isLeaf("minecraft:oak_log"));
    }
}
