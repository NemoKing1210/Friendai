package dev.friendai.features.survival;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class OwnerDeathLogTest {
    private static OwnerDeathLog.Entry entry(int x, String dimension, String cause) {
        return new OwnerDeathLog.Entry(dimension, x, 64, 0, cause, List.of("diamond x2"), 100L + x);
    }

    @Test
    void listIsCappedSelectsByRecencyAndForgetsByNewestIndex() {
        List<OwnerDeathLog.Entry> log = List.of();
        for (int i = 0; i < 13; i++) log = OwnerDeathLog.record(log, entry(i, "minecraft:overworld", "fell"));
        assertEquals(OwnerDeathLog.MAX_ENTRIES, log.size());
        assertEquals(3, log.getFirst().x());
        assertEquals(12, OwnerDeathLog.latest(log).orElseThrow().x());
        assertEquals(12, OwnerDeathLog.select(log, 1).orElseThrow().x());
        assertEquals(11, OwnerDeathLog.select(log, 2).orElseThrow().x());
        assertEquals(Optional.empty(), OwnerDeathLog.select(log, 0));
        assertEquals(Optional.empty(), OwnerDeathLog.select(log, 11));
        List<OwnerDeathLog.Entry> after = OwnerDeathLog.forget(log, 1);
        assertEquals(9, after.size());
        assertEquals(11, OwnerDeathLog.latest(after).orElseThrow().x());
        assertEquals(10, OwnerDeathLog.select(after, 2).orElseThrow().x());
    }

    @Test
    void dimensionGuidanceUsesPortalOnlyWhenAvailable() {
        var death = entry(5, "minecraft:the_nether", "lava");
        assertEquals(
                OwnerDeathLog.Guidance.SAME_DIMENSION, OwnerDeathLog.guidance(death, "minecraft:the_nether", false));
        assertEquals(OwnerDeathLog.Guidance.PORTAL_ROUTE, OwnerDeathLog.guidance(death, "minecraft:overworld", true));
        assertEquals(
                OwnerDeathLog.Guidance.REFUSED_OTHER_DIMENSION,
                OwnerDeathLog.guidance(death, "minecraft:overworld", false));
    }

    @Test
    void causesAndDropsAreBoundedAndSensitiveTextIsMasked() {
        var death = new OwnerDeathLog.Entry(
                "minecraft:overworld",
                1,
                2,
                3,
                "killed by sk-abcdefgh123456  https://example.com/api",
                List.of("key sk-abcdefgh123456", "secret password=letmein", "x\u0000y"),
                1L);
        assertEquals("killed by *** ***", death.cause());
        assertEquals("key ***", death.drops().getFirst());
        assertEquals("secret ***", death.drops().get(1));
        assertTrue(!death.describe().contains("sk-abcdefgh"));
        assertTrue(!death.describe().contains("example.com"));
        assertTrue(!death.cause().contains("\u0000"));
    }
}
