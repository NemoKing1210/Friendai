package dev.friendai.features.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/** TODO 235: a live reference keeps an old hand-over; the recent window and the total bound still apply. */
class DeliveredLedgerRetentionTest {
    private static final String LOG = "minecraft:oak_log";
    private static final String STONE = "minecraft:stone";

    private static DeliveredLedger.Entry entry(String item, long tick) {
        return new DeliveredLedger.Entry(item, 1, tick, UUID.randomUUID());
    }

    /** A reference that names one exact entry, as a goal criterion's item and "after" tick would. */
    private static Predicate<DeliveredLedger.Entry> names(DeliveredLedger.Entry wanted) {
        return entry -> entry.itemId().equals(wanted.itemId()) && entry.tick() >= wanted.tick();
    }

    @Test
    void aReferencedHandOverSurvivesANewerBacklogTheRecentWindowWouldEvict() {
        DeliveredLedger.Entry first = entry(LOG, 100);
        DeliveredLedger ledger = DeliveredLedger.EMPTY.record(first, names(first));
        for (int i = 0; i < DeliveredLedger.MAX_ENTRIES; i++) {
            ledger = ledger.record(entry(STONE, 200 + i), names(first));
        }

        assertEquals(DeliveredLedger.MAX_ENTRIES + 1, ledger.entries().size());
        assertEquals(first, ledger.entries().getFirst(), "the referenced hand-over is still the oldest entry");
        assertTrue(ledger.handedOver(LOG, 0, 1_000) >= 1, "the goal can still prove its delivery");
    }

    @Test
    void withoutAReferenceAnOlderHandOverStillFallsOffTheRecentWindow() {
        DeliveredLedger.Entry first = entry(LOG, 100);
        DeliveredLedger ledger = DeliveredLedger.EMPTY.record(first, null);
        for (int i = 0; i < DeliveredLedger.MAX_ENTRIES; i++) {
            ledger = ledger.record(entry(STONE, 200 + i), null);
        }

        assertEquals(DeliveredLedger.MAX_ENTRIES, ledger.entries().size());
        assertEquals(0, ledger.handedOver(LOG, 0, 1_000), "an unrelated backlog may evict an unneeded entry");
    }

    @Test
    void anOldDeliveryFromBeforeTheGoalDoesNotMatchItsReference() {
        DeliveredLedger.Entry before = entry(LOG, 50);
        // The goal was set at tick 100, so its criterion asks only for what came after.
        Predicate<DeliveredLedger.Entry> goalFrom100 = e -> e.itemId().equals(LOG) && e.tick() >= 100;
        DeliveredLedger ledger = DeliveredLedger.EMPTY.record(before, goalFrom100);
        for (int i = 0; i < DeliveredLedger.MAX_ENTRIES; i++) {
            ledger = ledger.record(entry(STONE, 200 + i), goalFrom100);
        }

        assertEquals(0, ledger.handedOver(LOG, 100, 1_000), "an unrelated old hand-over proves the new goal nothing");
        assertFalse(ledger.entries().contains(before), "and it does not linger as referenced evidence");
    }

    @Test
    void pruneDropsUnreferencedEvidenceAndKeepsTheRecentWindow() {
        DeliveredLedger.Entry old = entry(LOG, 100);
        DeliveredLedger ledger = DeliveredLedger.EMPTY.record(old, names(old));
        for (int i = 0; i < DeliveredLedger.MAX_ENTRIES; i++) {
            ledger = ledger.record(entry(STONE, 200 + i), names(old));
        }
        assertTrue(ledger.hasReferenced(names(old)), "the goal still names the hand-over");

        DeliveredLedger pruned = ledger.prune(e -> false);
        assertEquals(DeliveredLedger.MAX_ENTRIES, pruned.entries().size());
        assertFalse(pruned.entries().contains(old), "the last reference ended, so the entry leaves");
        assertEquals(0, pruned.handedOver(LOG, 0, 1_000));
    }

    @Test
    void theReferencedTailIsBoundedInTotal() {
        DeliveredLedger ledger = DeliveredLedger.EMPTY;
        Predicate<DeliveredLedger.Entry> everything = e -> true;
        for (int i = 0; i < DeliveredLedger.MAX_REFERENCED_ENTRIES + 20; i++) {
            ledger = ledger.record(entry(LOG, i), everything);
        }

        assertEquals(DeliveredLedger.MAX_REFERENCED_ENTRIES, ledger.entries().size());
        assertEquals(
                DeliveredLedger.MAX_REFERENCED_ENTRIES + 20 - 1,
                ledger.entries().getLast().tick(),
                "the newest stays and the oldest leaves");
        assertEquals(
                DeliveredLedger.MAX_REFERENCED_ENTRIES + 20 - DeliveredLedger.MAX_REFERENCED_ENTRIES,
                ledger.entries().getFirst().tick(),
                "the oldest twenty were dropped");
    }

    @Test
    void aSavedLedgerRestoresItsEntriesInOrderAndDropsBlankOnes() {
        DeliveredLedger.Entry first = entry(LOG, 100);
        DeliveredLedger.Entry second = entry(STONE, 200);
        DeliveredLedger restored = DeliveredLedger.restore(
                java.util.List.of(first, new DeliveredLedger.Entry("", 4, 150, UUID.randomUUID()), second));

        assertEquals(java.util.List.of(first, second), restored.entries());
    }
}
