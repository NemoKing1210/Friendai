package dev.friendai.agent.autonomy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class SpendingFloorsTest {
    @Test
    void usableSurplusKeepsTheLargerOfQueuedClaimAndOwnerFloor() {
        assertEquals(4, SpendingFloors.usable(20, 0, 16));
        assertEquals(4, SpendingFloors.usable(20, 5, 16), "a smaller queued claim does not stack on the floor");
        assertEquals(2, SpendingFloors.usable(20, 18, 16), "a larger queued claim protects more");
        assertEquals(0, SpendingFloors.usable(10, 0, 16));
        assertEquals(20, SpendingFloors.usable(20, 0, 0));
    }

    @Test
    void refusalNamesTheItemFloorAndShortage() {
        assertEquals("", SpendingFloors.refusal("minecraft:coal", 20, 4, 16));
        String refusal = SpendingFloors.refusal("minecraft:coal", 20, 5, 16);
        assertTrue(refusal.contains("floor of 16 minecraft:coal"), refusal);
        assertTrue(refusal.contains("holding 20, spending 5"), refusal);
        assertEquals("", SpendingFloors.refusal("minecraft:coal", 5, 5, 0));
    }

    @Test
    void usableInventorySubtractsReservationsAndFloorsTogether() {
        Map<String, Integer> held = Map.of("minecraft:coal", 20, "minecraft:oak_log", 10, "minecraft:stick", 8);
        Map<String, Integer> usable = SpendingFloors.usableInventory(
                held,
                Map.of("minecraft:coal", 5, "minecraft:oak_log", 12),
                Map.of("minecraft:coal", 16, "minecraft:oak_log", 8));
        assertEquals(Map.of("minecraft:coal", 4, "minecraft:stick", 8), usable);
        Map<String, Integer> unrestricted = SpendingFloors.usableInventory(held, Map.of(), Map.of());
        assertEquals(held, unrestricted);
    }

    @Test
    void floorsAreNormalizedAndBounded() {
        assertEquals(Map.of("minecraft:coal", 16), SpendingFloors.normalize(Map.of("minecraft:coal", 16)));
        assertEquals(Map.of(), SpendingFloors.normalize(Map.of("minecraft:coal", 0)));
        assertTrue(SpendingFloors.normalize(Map.of("minecraft:coal", 99999)).get("minecraft:coal")
                == SpendingFloors.MAX_FLOOR);
    }
}
