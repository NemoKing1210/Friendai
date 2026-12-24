package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HandoffBundleTest {
    @Test
    void aMixedKitIsAcceptedAsOneBundleAndKeepsExactIds() {
        var entries = HandoffBundle.checked(
                List.of(new HandoffEntry("minecraft:oak_log", 4), new HandoffEntry("minecraft:stone", 3)));

        assertEquals(2, entries.size());
        assertEquals(7, HandoffBundle.total(entries));
        assertEquals("4 minecraft:oak_log, 3 minecraft:stone", HandoffBundle.summary(entries));
    }

    @Test
    void duplicatesEmptyOverflowAndTooManyLinesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> HandoffBundle.checked(List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> HandoffBundle.checked(
                        List.of(new HandoffEntry("minecraft:oak_log", 2), new HandoffEntry("minecraft:oak_log", 1))));
        assertThrows(
                IllegalArgumentException.class,
                () -> HandoffBundle.checked(List.of(
                        new HandoffEntry("a", 1),
                        new HandoffEntry("b", 1),
                        new HandoffEntry("c", 1),
                        new HandoffEntry("d", 1),
                        new HandoffEntry("e", 1),
                        new HandoffEntry("f", 1),
                        new HandoffEntry("g", 1))));
        assertThrows(IllegalArgumentException.class, () -> new HandoffEntry("minecraft:oak_log", 65));
        assertThrows(IllegalArgumentException.class, () -> new HandoffEntry(" ", 1));
    }

    @Test
    void bundleStockAdmissionRequiresEveryLineAndRespectsReservations() {
        var entries = List.of(new HandoffEntry("minecraft:oak_log", 4), new HandoffEntry("minecraft:stone", 3));
        assertNull(HandoffBundle.stockRefusal(
                entries,
                Map.of("minecraft:oak_log", 10, "minecraft:stone", 5),
                Map.of("minecraft:oak_log", 6, "minecraft:stone", 2)));

        String shortStone =
                HandoffBundle.stockRefusal(entries, Map.of("minecraft:oak_log", 10, "minecraft:stone", 2), Map.of());
        assertNotNull(shortStone);
        assertTrue(shortStone.contains("only 2 minecraft:stone"), shortStone);

        String reservedLogs = HandoffBundle.stockRefusal(
                entries,
                Map.of("minecraft:oak_log", 10, "minecraft:stone", 5),
                Map.of("minecraft:oak_log", 7, "minecraft:stone", 0));
        assertNotNull(reservedLogs);
        assertTrue(reservedLogs.contains("only 3 free minecraft:oak_log"), reservedLogs);
        assertTrue(reservedLogs.contains("reserved"), reservedLogs);
    }

    @Test
    void aBundleOfferCarriesConcreteLinesAndSummary() {
        var offer = HandoffRequest.bundle(
                java.util.UUID.fromString("00000000-0000-0000-0000-00000000000a"),
                java.util.UUID.fromString("00000000-0000-0000-0000-00000000000b"),
                List.of(new HandoffEntry("minecraft:oak_log", 2), new HandoffEntry("minecraft:stone", 1)),
                "minecraft:overworld",
                1,
                2,
                3,
                100);
        assertEquals(2, offer.entries().size());
        assertEquals(3, offer.count());
        assertEquals("2 minecraft:oak_log, 1 minecraft:stone", offer.item());

        var legacy = new HandoffRequest(
                java.util.UUID.fromString("00000000-0000-0000-0000-00000000000a"),
                java.util.UUID.fromString("00000000-0000-0000-0000-00000000000b"),
                "minecraft:oak_log",
                6,
                "minecraft:overworld",
                1,
                2,
                3,
                100);
        assertEquals(List.of(new HandoffEntry("minecraft:oak_log", 6)), legacy.entries());
        assertEquals("minecraft:oak_log", legacy.item());
        assertEquals(6, legacy.count());
    }

    @Test
    void anEmptyOrOversizedBundleLineIsRejected() {
        List<HandoffEntry> tooMany = new ArrayList<>();
        for (int i = 0; i < HandoffBundle.MAX_ENTRIES; i++) tooMany.add(new HandoffEntry("item" + i, 64));
        assertEquals(HandoffBundle.MAX_ENTRIES * 64, HandoffBundle.total(tooMany));
        tooMany.add(new HandoffEntry("extra", 1));
        assertThrows(IllegalArgumentException.class, () -> HandoffBundle.checked(tooMany));
    }
}
