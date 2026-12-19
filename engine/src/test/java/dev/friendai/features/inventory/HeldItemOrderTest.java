package dev.friendai.features.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HeldItemOrderTest {
    @Test
    void samplesLiveHandAndRefusesEmptyStaleOfflineOrFarOwner() {
        var ok = HeldItemOrder.sample("minecraft:oak_planks", 12, true, true, 100L);
        var planned = (HeldItemOrder.Result.Planned) ok;
        assertEquals("minecraft:oak_planks", planned.plan().sample().itemId());
        assertEquals(12, planned.plan().desiredCount());
        assertEquals(
                HeldItemOrder.Refusal.EMPTY_HAND,
                HeldItemOrder.refusal(HeldItemOrder.sample(null, 0, true, true, 1L))
                        .orElseThrow());
        assertEquals(
                HeldItemOrder.Refusal.OWNER_OFFLINE,
                HeldItemOrder.refusal(HeldItemOrder.sample("minecraft:stone", 4, false, true, 1L))
                        .orElseThrow());
        assertEquals(
                HeldItemOrder.Refusal.OUT_OF_RANGE,
                HeldItemOrder.refusal(HeldItemOrder.sample("minecraft:stone", 4, true, false, 1L))
                        .orElseThrow());
        assertEquals(
                HeldItemOrder.Refusal.STALE_HAND,
                HeldItemOrder.refusal(HeldItemOrder.plan(
                                new HeldItemOrder.Sample("minecraft:oak_planks", 8, 1L),
                                8,
                                new HeldItemOrder.Stock(0, 0, 0),
                                "minecraft:stone"))
                        .orElseThrow());
        assertEquals(
                HeldItemOrder.Refusal.INVALID_COUNT,
                HeldItemOrder.refusal(HeldItemOrder.plan(
                                new HeldItemOrder.Sample("minecraft:oak_planks", 8, 1L),
                                0,
                                new HeldItemOrder.Stock(0, 0, 0),
                                "minecraft:oak_planks"))
                        .orElseThrow());
    }

    @Test
    void stockPriorityAndShortfallConfirmationAreBoundedByShownCount() {
        var sample = new HeldItemOrder.Sample("minecraft:oak_planks", 20, 1L);
        var full = (HeldItemOrder.Result.Planned)
                HeldItemOrder.plan(sample, 99, new HeldItemOrder.Stock(6, 7, 7), "minecraft:oak_planks");
        assertEquals(20, full.plan().desiredCount());
        assertEquals(6, full.plan().fromCarried());
        assertEquals(7, full.plan().fromContainers());
        assertEquals(7, full.plan().fromGround());
        assertEquals(0, full.plan().shortfall());
        assertFalse(full.plan().needsConfirmation());
        var short_ = (HeldItemOrder.Result.Planned)
                HeldItemOrder.plan(sample, 20, new HeldItemOrder.Stock(4, 2, 1), "minecraft:oak_planks");
        assertEquals(13, short_.plan().shortfall());
        assertTrue(short_.plan().needsConfirmation());
        assertEquals(HeldItemOrder.Source.CRAFT_OR_OBTAIN, short_.plan().shortfallSource());
    }
}
