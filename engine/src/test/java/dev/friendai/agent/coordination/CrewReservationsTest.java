package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Two orders cannot promise the same stock twice, and a released or expired claim returns to the pool. */
class CrewReservationsTest {
    private static final UUID OWNER = UUID.randomUUID();

    @Test
    void twoOrdersCannotReserveTheSameSixteenIngots() {
        CrewReservations book = new CrewReservations();
        book.reserve(OWNER, "objective:a", "storage", "minecraft:iron_ingot", 16, 1_000L);

        assertEquals(
                Map.of("minecraft:iron_ingot", 16),
                book.reservedBySource(OWNER, "storage", 0L),
                "the first order claims the whole stack");

        // A second order that asks for the same 16 sees the stack already claimed: what remains is uncommitted stock.
        CrewStock.Snapshot snapshot = new CrewStock.Snapshot(
                java.util.List.of(), Map.of("minecraft:iron_ingot", 16), book.reservedBySource(OWNER, "storage", 0L));
        assertEquals(0, CrewStock.available(snapshot, "minecraft:iron_ingot"), "nothing free is left to promise");
    }

    @Test
    void aReleasedScopeReturnsItsStock() {
        CrewReservations book = new CrewReservations();
        book.reserve(OWNER, "objective:a", "storage", "minecraft:iron_ingot", 16, 1_000L);
        book.releaseScope(OWNER, "objective:a");

        CrewStock.Snapshot snapshot = new CrewStock.Snapshot(
                java.util.List.of(), Map.of("minecraft:iron_ingot", 16), book.reservedBySource(OWNER, "storage", 0L));
        assertEquals(16, CrewStock.available(snapshot, "minecraft:iron_ingot"), "the stock is free again");
    }

    @Test
    void anExpiredClaimIsDropped() {
        CrewReservations book = new CrewReservations();
        book.reserve(OWNER, "objective:a", "storage", "minecraft:iron_ingot", 16, 1_000L);

        assertFalse(book.live(OWNER, 2_000L).iterator().hasNext(), "the claim lapsed");
        assertEquals(0, book.size(OWNER), "an expired claim is pruned from the book");
    }

    @Test
    void reReservingTheSameClaimReplacesRatherThanMultiplies() {
        CrewReservations book = new CrewReservations();
        book.reserve(OWNER, "objective:a", "storage", "minecraft:iron_ingot", 8, 0L, 1_000L);
        // Re-planning the same branch asks for the same 8 again; the claim is its current demand, not accumulated
        // history, so the count stays 8 rather than doubling to 16.
        book.reserve(OWNER, "objective:a", "storage", "minecraft:iron_ingot", 8, 0L, 1_000L);

        assertEquals(8, book.reservedBySource(OWNER, "storage", 0L).get("minecraft:iron_ingot"));
        assertEquals(1, book.size(OWNER), "one scope claims one row per item");
    }

    @Test
    void aFullBookRefusesANewClaimWithoutDroppingLiveOnes() {
        CrewReservations book = new CrewReservations();
        for (int i = 0; i < CrewReservations.MAX_PER_OWNER; i++) {
            book.reserve(OWNER, "objective:" + i, "storage", "minecraft:item_" + i, 1, 0L, 10_000L);
        }
        // All live: a 49th claim is refused and none of the live ones is lost.
        book.reserve(OWNER, "objective:new", "storage", "minecraft:new_item", 1, 0L, 10_000L);
        assertEquals(CrewReservations.MAX_PER_OWNER, book.size(OWNER), "no live claim was erased");
        assertEquals(
                0,
                book.reservedBySource(OWNER, "storage", 0L).getOrDefault("minecraft:new_item", 0),
                "the new claim was refused, not promised");
    }

    @Test
    void aFullBookDropsOnlyExpiredClaimsForANewOne() {
        CrewReservations book = new CrewReservations();
        for (int i = 0; i < CrewReservations.MAX_PER_OWNER; i++) {
            book.reserve(OWNER, "objective:" + i, "storage", "minecraft:item_" + i, 1, 0L, 10L);
        }
        // Every claim has expired at tick 100, so the new one fits after pruning.
        book.reserve(OWNER, "objective:new", "storage", "minecraft:new_item", 1, 100L, 10_000L);
        assertEquals(1, book.size(OWNER), "only the new claim remains after expired ones are pruned");
    }

    @Test
    void aPartiallyDeliveredStockKeepsTheReservationHonest() {
        CrewReservations book = new CrewReservations();
        book.reserve(OWNER, "objective:a", "storage", "minecraft:iron_ingot", 16, 1_000L);

        // Only 10 remain observed; the 16 claim still subtracts what is there, never going negative.
        CrewStock.Snapshot snapshot = new CrewStock.Snapshot(
                java.util.List.of(), Map.of("minecraft:iron_ingot", 10), book.reservedBySource(OWNER, "storage", 0L));
        assertEquals(0, CrewStock.available(snapshot, "minecraft:iron_ingot"));
        assertEquals(0, book.releaseScope(OWNER, "other"), "a scope with no claims releases nothing");
    }

    @Test
    void releaseAllClearsEveryClaimForOneOwner() {
        CrewReservations book = new CrewReservations();
        book.reserve(OWNER, "objective:a", "storage", "minecraft:iron_ingot", 4, 1_000L);
        book.reserve(OWNER, "objective:b", "storage", "minecraft:oak_log", 8, 1_000L);

        book.releaseAll(OWNER);

        assertTrue(book.live(OWNER, 0L).isEmpty());
    }
}
