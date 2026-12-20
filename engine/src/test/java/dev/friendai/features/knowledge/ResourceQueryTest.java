package dev.friendai.features.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.spatial.Pos;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ResourceQueryTest {
    private static void observe(ResourceKnowledge book, String block, String dim, Pos pos, long tick) {
        book.observe(new ResourceObservation(block, new ResourceObservation.Location(dim, pos), pos, tick), block);
    }

    private static ResourceQuery.Request request(String dim, Pos origin) {
        return new ResourceQuery.Request(Set.of("minecraft:coal_ore"), dim, origin, 100, 5, true);
    }

    @Test
    void queryDistanceChangesWithOrigin() {
        ResourceKnowledge book = new ResourceKnowledge(KnowledgeLimits.DEFAULTS);
        observe(book, "minecraft:coal_ore", "minecraft:overworld", new Pos(3, 10, 4), 1);
        assertEquals(
                5.0,
                ResourceQuery.find(book, request("minecraft:overworld", new Pos(0, 10, 0)))
                        .getFirst()
                        .distanceBlocks());
        assertEquals(
                10.0,
                ResourceQuery.find(book, request("minecraft:overworld", new Pos(3, 10, 14)))
                        .getFirst()
                        .distanceBlocks());
    }

    @Test
    void otherDimensionExcluded() {
        ResourceKnowledge book = new ResourceKnowledge(KnowledgeLimits.DEFAULTS);
        observe(book, "minecraft:coal_ore", "minecraft:the_nether", new Pos(0, 10, 0), 1);
        assertTrue(ResourceQuery.find(book, request("minecraft:overworld", new Pos(0, 10, 0)))
                .isEmpty());
    }

    @Test
    void explicitQueryTickAdvancesAgeWithoutNewObservations() {
        ResourceKnowledge book = new ResourceKnowledge(KnowledgeLimits.DEFAULTS);
        observe(book, "minecraft:coal_ore", "minecraft:overworld", new Pos(3, 10, 4), 2);
        var result = ResourceQuery.find(book, request("minecraft:overworld", new Pos(0, 10, 0)), 101)
                .getFirst();
        assertEquals(5.0, result.distanceBlocks());
        assertEquals(99, result.ageTicks());
    }

    @Test
    void aFreshFarSiteIsNotCutByTheNearestThreeStaleOnes() {
        ResourceKnowledge book = new ResourceKnowledge(KnowledgeLimits.DEFAULTS);
        // Three stale sites very close, one confirmed site a little farther but still inside the requested range.
        observe(book, "minecraft:coal_ore", "minecraft:overworld", new Pos(2, 10, 0), 1);
        observe(book, "minecraft:deepslate_coal_ore", "minecraft:overworld", new Pos(3, 10, 0), 1);
        observe(book, "minecraft:coal_ore", "minecraft:overworld", new Pos(4, 10, 0), 1);
        observe(book, "minecraft:coal_ore", "minecraft:overworld", new Pos(12, 10, 0), 100);

        // The nearest three would fill a limit-3 pure-distance result; the fresh one is still in the returned pool.
        var request = new ResourceQuery.Request(
                Set.of("minecraft:coal_ore", "minecraft:deepslate_coal_ore"),
                "minecraft:overworld",
                new Pos(0, 10, 0),
                100,
                5,
                true);
        var results = ResourceQuery.find(book, request, 120);

        assertTrue(
                results.stream().anyMatch(result -> result.distanceBlocks() == 12.0),
                "a fresh farther site survives the nearest-only cut: " + results);
        assertTrue(results.size() <= 5, "the final limit still bounds the answer");
    }

    @Test
    void theReturnedPoolIsStillBounded() {
        ResourceKnowledge book = new ResourceKnowledge(KnowledgeLimits.DEFAULTS);
        for (int i = 1; i <= 40; i++) {
            observe(book, "minecraft:coal_ore", "minecraft:overworld", new Pos(i, 10, 0), i);
        }
        var request = new ResourceQuery.Request(
                Set.of("minecraft:coal_ore"), "minecraft:overworld", new Pos(0, 10, 0), 100, 5, true);
        var results = ResourceQuery.find(book, request, 100);
        assertTrue(results.size() <= 5, "a large remembered set is bounded: " + results.size());
    }
}
