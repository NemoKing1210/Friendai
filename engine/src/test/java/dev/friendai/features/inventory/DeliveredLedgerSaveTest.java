package dev.friendai.features.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** TODO 235: delivery evidence has to survive a body save, and a broken record must not claim anything. */
class DeliveredLedgerSaveTest {
    private static final String LOG = "minecraft:oak_log";

    @Test
    void aSavedLedgerRoundTripsEveryField() {
        DeliveredLedger.Entry first = new DeliveredLedger.Entry(LOG, 4, 100, UUID.randomUUID(), 2);
        DeliveredLedger.Entry second = new DeliveredLedger.Entry("minecraft:bread", 1, 130, UUID.randomUUID(), 0);
        DeliveredLedger ledger = DeliveredLedger.EMPTY.record(first).record(second);

        DeliveredLedger decoded =
                DeliveredLedgerSave.decode(DeliveredLedgerSave.encode(ledger)).orElseThrow();

        assertEquals(ledger.entries(), decoded.entries());
        assertEquals(4, decoded.handedOver(LOG, 0, 200), "the hand-over still answers after a round trip");
        // The owner held 2 at hand-over and holds 3 now: one was picked up. Losing the snapshot would read 3.
        assertEquals(1, decoded.pickedUp(LOG, 0, 200, 3), "the owner snapshot travels with the entry");
    }

    @Test
    void anEmptyLedgerRoundTripsToAnEmptyLedger() {
        assertEquals(
                DeliveredLedger.EMPTY.entries(),
                DeliveredLedgerSave.decode(DeliveredLedgerSave.encode(DeliveredLedger.EMPTY))
                        .orElseThrow()
                        .entries());
    }

    @Test
    void anotherVersionOrAMalformedEntryIsRejectedWhole() {
        String valid = DeliveredLedgerSave.encode(
                DeliveredLedger.EMPTY.record(new DeliveredLedger.Entry(LOG, 1, 100, UUID.randomUUID(), 0)));

        assertTrue(DeliveredLedgerSave.decode(null).isEmpty(), "no record");
        assertTrue(DeliveredLedgerSave.decode("").isEmpty(), "blank record");
        assertTrue(DeliveredLedgerSave.decode("not json").isEmpty(), "unparseable record");
        assertTrue(
                DeliveredLedgerSave.decode(valid.replace("\"version\":1", "\"version\":2"))
                        .isEmpty(),
                "another version");
        assertTrue(
                DeliveredLedgerSave.decode(valid.replace("\"count\":1", "\"count\":0"))
                        .isEmpty(),
                "an entry that carries nothing");
        assertTrue(
                DeliveredLedgerSave.decode(valid.replace("\"drop\":\"", "\"drop\":\"not-a-uuid"))
                        .isEmpty(),
                "a malformed drop id");
        String blankItem = valid.replace("\"" + LOG + "\"", "\"  \"");
        assertTrue(DeliveredLedgerSave.decode(blankItem).isEmpty(), "a blank item id");
    }
}
