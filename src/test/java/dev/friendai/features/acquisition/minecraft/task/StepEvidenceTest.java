package dev.friendai.features.acquisition.minecraft.task;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.acquisition.ObtainStep;
import dev.friendai.features.acquisition.ToolNeed;
import java.util.Set;
import org.junit.jupiter.api.Test;

class StepEvidenceTest {
    @Test
    void exploreAcceptsTheResolvedSourceBlocksOfItsPlannedBlock() {
        Set<String> blocks = StepEvidence.blocks(
                new ObtainStep.Explore("minecraft:cobblestone", true, 16), Set.of("minecraft:stone"));

        assertTrue(blocks.contains("minecraft:cobblestone"), "planned block should stay in the set: " + blocks);
        assertTrue(blocks.contains("minecraft:stone"), "resolved source block should count: " + blocks);
    }

    @Test
    void anotherStepDoesNotGainResolvedExploreBlocks() {
        Set<String> blocks = StepEvidence.blocks(
                new ObtainStep.Mine("minecraft:oak_log", 1, ToolNeed.HAND), Set.of("minecraft:stone"));

        assertEquals(Set.of("minecraft:oak_log"), blocks);
    }
}
