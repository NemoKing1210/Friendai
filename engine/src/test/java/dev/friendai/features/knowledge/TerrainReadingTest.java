package dev.friendai.features.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class TerrainReadingTest {
    @Test
    void classifiesAndFormatsBoundedFirstHitReading() {
        var s = new TerrainReading.Sample(
                10,
                40,
                20,
                "minecraft:plains",
                44,
                true,
                true,
                true,
                3,
                0,
                List.of("minecraft:stone", "minecraft:water"));
        assertEquals(
                List.of(
                        TerrainReading.Hint.BIOME,
                        TerrainReading.Hint.WATER_FORD,
                        TerrainReading.Hint.CAVE_OPENING,
                        TerrainReading.Hint.DESCENT,
                        TerrainReading.Hint.SLOPE),
                TerrainReading.classify(s));
        String text = TerrainReading.format(s);
        assertTrue(text.contains("minecraft:plains"));
        assertTrue(text.contains("east"));
        assertTrue(text.length() <= TerrainReading.MAX_TEXT);
        assertTrue(text.split("\n").length <= TerrainReading.MAX_LINES);
        assertTrue(TerrainReading.classify(null).isEmpty());
    }

    @Test
    void sightsAreCappedInvalidatedAndSelectedNearestValid() {
        List<TerrainReading.Sighting> sights = List.of();
        for (int i = 0; i < TerrainReading.MAX_SIGHTINGS + 5; i++) {
            sights = TerrainReading.remember(
                    sights,
                    new TerrainReading.Sighting(
                            "id" + i, "iron", "minecraft:overworld", i, 64, 0, i, 63, 0, "iron", true));
        }
        assertEquals(TerrainReading.MAX_SIGHTINGS, sights.size());
        sights = TerrainReading.remember(
                sights,
                new TerrainReading.Sighting("close", "cave", "minecraft:overworld", 2, 64, 2, 2, 63, 2, "cave", true));
        var selected = TerrainReading.select(sights, "minecraft:overworld", "cave", 0, 0, 32)
                .orElseThrow();
        assertEquals("close", selected.id());
        assertTrue(TerrainReading.select(sights, "minecraft:the_nether", "cave", 0, 0, 32)
                .isEmpty());
        assertTrue(TerrainReading.select(sights, "minecraft:overworld", "iron", 0, 0, 1)
                .isEmpty());
        var removed = TerrainReading.remember(
                sights,
                new TerrainReading.Sighting("close", "cave", "minecraft:overworld", 2, 64, 2, 2, 63, 2, "cave", false));
        assertTrue(TerrainReading.select(removed, "minecraft:overworld", "cave", 0, 0, 32)
                .isEmpty());
        assertEquals(
                1,
                TerrainReading.inDimension(sights, "minecraft:overworld").stream()
                        .filter(s -> s.id().equals("close"))
                        .count());
        assertEquals(TerrainReading.EscortOutcome.FOUND, TerrainReading.arrivalOutcome(selected, true, true));
        assertEquals(TerrainReading.EscortOutcome.DISPROVED, TerrainReading.arrivalOutcome(selected, false, true));
        assertEquals(TerrainReading.EscortOutcome.UNREACHABLE, TerrainReading.arrivalOutcome(selected, true, false));
        assertEquals(TerrainReading.EscortOutcome.NO_SIGHTING, TerrainReading.arrivalOutcome(null, true, true));
        assertFalse(TerrainReading.label(selected).orElseThrow().isBlank());
    }
}
