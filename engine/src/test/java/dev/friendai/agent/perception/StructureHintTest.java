package dev.friendai.agent.perception;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;
import org.junit.jupiter.api.Test;

class StructureHintTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";

    @Test
    void reportsVillageFromVisibleMarkers() {
        assertEquals("Structure: village", StructureHint.promptLine(Set.of("minecraft:bell"), OVERWORLD));
        assertEquals("Structure: village", StructureHint.promptLine(Set.of("minecraft:red_bed"), OVERWORLD));
    }

    @Test
    void respectsDimensionEligibility() {
        Set<String> netherBricks = Set.of("minecraft:nether_bricks");
        assertEquals("Structure: nether_fortress", StructureHint.promptLine(netherBricks, NETHER));
        assertEquals("", StructureHint.promptLine(netherBricks, OVERWORLD));
    }

    @Test
    void requiresTheCatalogMinimumMarkerCount() {
        assertEquals("", StructureHint.promptLine(Set.of("minecraft:dark_oak_log"), OVERWORLD));
        assertEquals(
                "Structure: pillager_outpost",
                StructureHint.promptLine(Set.of("minecraft:dark_oak_log", "minecraft:cobblestone"), OVERWORLD));
    }

    @Test
    void ordinaryBlocksAndEmptyObservationsReportNothing() {
        assertEquals("", StructureHint.promptLine(Set.of("minecraft:stone", "minecraft:oak_planks"), OVERWORLD));
        assertEquals("", StructureHint.promptLine(Set.of(), OVERWORLD));
        assertEquals("", StructureHint.promptLine(null, OVERWORLD));
        assertEquals("", StructureHint.promptLine(Set.of("minecraft:bell"), null));
    }

    @Test
    void prefersTheStructureWithMoreMatchingMarkers() {
        Set<String> markers =
                Set.of("minecraft:polished_blackstone_bricks", "minecraft:gilded_blackstone", "minecraft:bell");
        assertEquals("Structure: bastion_remnant", StructureHint.promptLine(markers, NETHER));
    }
}
