package dev.friendai.agent.perception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class NearbyDropsTest {
    @Test
    void deduplicatesByItemAndKeepsTheNearestDetails() {
        List<NearbyDrops.Sighting> sightings = List.of(
                new NearbyDrops.Sighting("oak_log", 3, 0.0, 0.0, 4.0, false),
                new NearbyDrops.Sighting("oak_log", 2, 0.0, 0.0, 1.0, true),
                new NearbyDrops.Sighting("wheat_seeds", 4, 0.0, 0.0, 2.0, true));
        List<NearbyDrops.Drop> drops = NearbyDrops.summarize(sightings, 0.0);
        assertEquals(2, drops.size());
        NearbyDrops.Drop log = drops.getFirst();
        assertEquals("oak_log", log.itemId());
        assertEquals(5, log.count());
        assertEquals(1.0, log.distance());
        assertEquals("ahead", log.direction());
        assertTrue(log.pickupDelay());
        assertEquals("wheat_seeds", drops.get(1).itemId());
    }

    @Test
    void formatsLineWithDirectionAndPickupDelay() {
        List<NearbyDrops.Sighting> sightings = List.of(
                new NearbyDrops.Sighting("oak_log", 5, 0.0, 0.0, 3.0, false),
                new NearbyDrops.Sighting("wheat_seeds", 2, 2.0, 0.0, 0.0, true));
        List<NearbyDrops.Drop> drops = NearbyDrops.summarize(sightings, 0.0);
        assertEquals(
                "Drops: wheat_seeds×2 2.0 blocks left (pickup delay); oak_log×5 3.0 blocks ahead",
                NearbyDrops.promptLine(drops));
    }

    @Test
    void emptyListRendersNoLine() {
        assertEquals("", NearbyDrops.promptLine(List.of()));
        assertEquals("", NearbyDrops.promptLine(null));
        assertEquals(List.of(), NearbyDrops.summarize(List.of(), 0.0));
    }

    @Test
    void capsEntriesAndTextLength() {
        List<NearbyDrops.Sighting> many = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            many.add(new NearbyDrops.Sighting("item" + i, 1, 0.0, 0.0, 1.0 + i, false));
        }
        String capped = NearbyDrops.promptLine(NearbyDrops.summarize(many, 0.0));
        assertTrue(capped.contains("(+2 more)"), capped);
        assertTrue(capped.length() <= NearbyDrops.MAX_TEXT, capped);

        List<NearbyDrops.Sighting> longNames = new ArrayList<>();
        longNames.add(new NearbyDrops.Sighting("x".repeat(300) + "×", 1, 0.0, 0.0, 1.0, false));
        String truncated = NearbyDrops.promptLine(NearbyDrops.summarize(longNames, 0.0));
        assertEquals(NearbyDrops.MAX_TEXT, truncated.length());
        assertTrue(truncated.endsWith("..."), truncated);
    }
}
