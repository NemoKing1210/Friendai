package dev.friendai.agent.perception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class NearbyPlayersTest {
    @Test
    void sortsNearestFirstAndFormatsRelationship() {
        List<NearbyPlayers.Sighting> sightings = List.of(
                new NearbyPlayers.Sighting("Bob", "stranger", 6.0),
                new NearbyPlayers.Sighting("Alice", "trusted", 4.2));
        List<NearbyPlayers.Player> players = NearbyPlayers.summarize(sightings);
        assertEquals(
                "Players nearby: Alice (trusted, 4.2 blocks away); Bob (stranger, 6.0 blocks away)",
                NearbyPlayers.promptLine(players));
    }

    @Test
    void emptyOrBlankInputRendersNoLine() {
        assertEquals("", NearbyPlayers.promptLine(List.of()));
        assertEquals("", NearbyPlayers.promptLine(null));
        assertEquals(List.of(), NearbyPlayers.summarize(List.of()));
        assertEquals(List.of(), NearbyPlayers.summarize(List.of(new NearbyPlayers.Sighting(" ", "guest", 1.0))));
    }

    @Test
    void capsTheNumberOfPlayersAndTheTextLength() {
        List<NearbyPlayers.Sighting> many = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            many.add(new NearbyPlayers.Sighting("p" + i, "guest", 1.0 + i));
        }
        List<NearbyPlayers.Player> bounded = NearbyPlayers.summarize(many);
        assertEquals(NearbyPlayers.MAX_PLAYERS, bounded.size());
        String capped = NearbyPlayers.promptLine(bounded);
        assertTrue(capped.length() <= NearbyPlayers.MAX_TEXT, capped);
        assertTrue(capped.indexOf("p0 ") < capped.indexOf("p1 "), capped);
        assertTrue(capped.contains("p4 "), capped);
        assertTrue(!capped.contains("p5 "), capped);

        String longName = "n".repeat(300);
        String truncated = NearbyPlayers.promptLine(
                NearbyPlayers.summarize(List.of(new NearbyPlayers.Sighting(longName, "guest", 1.0))));
        assertEquals(NearbyPlayers.MAX_TEXT, truncated.length());
        assertTrue(truncated.endsWith("..."), truncated);
    }
}
