package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.friendai.foundation.companion.CompanionId;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CrewStockTest {
    @Test
    void overlappingDemandUsesOnlyTheRealRemainderAndKeepsReservedStockOut() {
        CompanionId a = CompanionId.create();
        CompanionId b = CompanionId.create();
        var snapshot = new CrewStock.Snapshot(
                java.util.List.of(
                        new CrewStock.BodyStock(a, Map.of("minecraft:oak_log", 6), Map.of("minecraft:oak_log", 2)),
                        new CrewStock.BodyStock(b, Map.of("minecraft:oak_log", 3), Map.of())),
                Map.of("minecraft:oak_log", 5),
                Map.of("minecraft:oak_log", 1));
        var plan = CrewStock.plan(snapshot, Map.of("minecraft:oak_log", 12));

        assertEquals(11, plan.planned("minecraft:oak_log"), "storage contributed 4 and crew surplus 7");
        assertEquals(Map.of("minecraft:oak_log", 1), plan.missing());
        assertEquals(
                3,
                CrewStock.available(new CrewStock.Snapshot(java.util.List.of(), Map.of("x", 4), Map.of("x", 1)), "x"));
        assertEquals(0, CrewStock.available(snapshot, "minecraft:stone"), "unknown items are not promised");
    }

    @Test
    void anEmptyStockReportsEveryUnitMissing() {
        var plan = CrewStock.plan(new CrewStock.Snapshot(java.util.List.of(), Map.of(), Map.of()), Map.of("a", 2));
        assertEquals(Map.of("a", 2), plan.missing());
        assertEquals(0, plan.allocations().size());
    }
}
