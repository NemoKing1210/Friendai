package dev.friendai.features.survival;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class OwnerDeathViewTest {
    private static OwnerDeathLog.Entry entry(int x, String dimension, String cause) {
        return new OwnerDeathLog.Entry(dimension, x, 64, -x, cause, List.of("iron_ingot x2"), 1_000L + x);
    }

    @Test
    void buildsBoundedNewestFirstRowsWithOneBasedIndex() {
        List<OwnerDeathLog.Entry> stored = List.of();
        for (int i = 0; i < OwnerDeathLog.MAX_ENTRIES + 3; i++) {
            stored = OwnerDeathLog.record(stored, entry(i, "minecraft:overworld", "fell"));
        }
        OwnerDeathView view = OwnerDeathView.from(stored);
        assertEquals(OwnerDeathLog.MAX_ENTRIES, view.entries().size());
        assertEquals(1, view.entries().getFirst().index());
        assertEquals(OwnerDeathLog.MAX_ENTRIES + 2, view.entries().getFirst().x());
        assertEquals(OwnerDeathLog.MAX_ENTRIES, view.entries().getLast().index());
        assertTrue(view.summary().contains("#1 "));
        assertTrue(view.summary().contains("minecraft:overworld"));
        assertTrue(new OwnerDeathView(List.of()).summary().contains("No death places"));
    }

    @Test
    void sanitizedEntryTextSurvivesTheViewAndInvalidIndexIsRejected() {
        OwnerDeathLog.Entry death = new OwnerDeathLog.Entry(
                "minecraft:the_nether", 1, 2, 3, "killed by sk-abcdefgh123456", List.of("key sk-abcdefgh123456"), 5L);
        OwnerDeathView view = OwnerDeathView.from(List.of(death));
        String line = view.entries().getFirst().describe();
        assertTrue(!line.contains("sk-abcdefgh"));
        assertTrue(line.contains("1 2 3 in minecraft:the_nether"));
        assertThrows(IllegalArgumentException.class, () -> new OwnerDeathView.Row(0, "", 0, 0, 0, "", List.of(), 0L));
    }
}
