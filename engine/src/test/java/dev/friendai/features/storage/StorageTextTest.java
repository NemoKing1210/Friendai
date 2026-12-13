package dev.friendai.features.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class StorageTextTest {
    @Test
    void noRecordNeverClaimsAbsence() {
        assertEquals(
                "I have no record of minecraft:iron_ingot; I have not looked inside a container that had it",
                StorageText.noRecord("minecraft:iron_ingot"));
    }

    @Test
    void foundRowsSeparateVerifiedStockFromRememberedStock() {
        var key = new StorageKey("minecraft:overworld", 12, 64, -3);
        var fresh = new StoredCandidate(
                new ContainerRecord(key, "chest", 880, 1, 27, Map.of("minecraft:iron_ingot", 32)),
                32,
                120,
                false,
                true);
        var stale = new StoredCandidate(
                new ContainerRecord(
                        new StorageKey("minecraft:overworld", 1, 64, 2),
                        "barrel",
                        200,
                        1,
                        27,
                        Map.of("minecraft:iron_ingot", 5)),
                5,
                800,
                true);
        String text = StorageText.found("minecraft:iron_ingot", 32, 5, List.of(fresh, stale));
        assertTrue(
                text.startsWith("32 minecraft:iron_ingot verified and 5 remembered: 32 in a chest at 12 64 -3 "
                        + "(minecraft:overworld, opened under a minute ago, verified now)"),
                text);
        assertTrue(
                text.contains("5 in a barrel at 1 64 2 (minecraft:overworld, opened under a minute ago, stale)"), text);
        assertTrue(text.endsWith("Remembered containers may have changed; check_containers looks again"), text);
    }

    @Test
    void aRecordPastTheLiveWindowIsRememberedAndSaysHowToLookAgain() {
        var dated = new StoredCandidate(
                new ContainerRecord(
                        new StorageKey("minecraft:overworld", 3, 64, 3),
                        "chest",
                        0,
                        1,
                        27,
                        Map.of("minecraft:ender_pearl", 2)),
                2,
                StorageLimits.LIVE_TICKS + 12 * 1_200,
                false);
        String text = StorageText.found("minecraft:ender_pearl", 0, 2, List.of(dated));
        assertTrue(text.contains("(minecraft:overworld, opened 17 min ago, remembered)"), text);
        assertTrue(text.endsWith("check_containers looks again"), text);
    }

    @Test
    void theSplitTotalsAreNeverCombined() {
        var key = new StorageKey("minecraft:overworld", 4, 64, 0);
        var barrel = new StoredCandidate(
                new ContainerRecord(key, "barrel", 900, 1, 27, Map.of("minecraft:iron_ingot", 12)),
                12,
                20,
                false,
                true);
        var chest = new StoredCandidate(
                new ContainerRecord(
                        new StorageKey("minecraft:the_nether", 9, 64, 9),
                        "chest",
                        100,
                        1,
                        27,
                        Map.of("minecraft:iron_ingot", 8)),
                8,
                StorageLimits.LIVE_TICKS + 240,
                false);
        String text = StorageText.found("minecraft:iron_ingot", 12, 8, List.of(barrel, chest));
        assertTrue(text.startsWith("12 minecraft:iron_ingot verified and 8 remembered: "), text);
    }

    @Test
    void anEmptyFreshOnlyResultSaysEveryRecordIsStale() {
        var stale = new StoredCandidate(
                new ContainerRecord(
                        new StorageKey("minecraft:overworld", 1, 64, 2),
                        "barrel",
                        200,
                        1,
                        27,
                        Map.of("minecraft:iron_ingot", 5)),
                5,
                800,
                true);
        assertTrue(StorageText.foundFreshOnly("minecraft:iron_ingot", List.of(stale))
                .contains("stale"));
    }
}
