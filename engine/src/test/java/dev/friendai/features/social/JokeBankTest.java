package dev.friendai.features.social;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class JokeBankTest {
    @Test
    void parsesLineAndBlockFilesWithLimitsDedupeAndInvalidCounts() {
        var line = JokeBank.parse(
                "\uFEFF# comment\nWhy did the chicken cross the road?\n\nwhy did the chicken cross the road?\n<bad markup>\n",
                null);
        assertEquals(1, line.entries().size());
        assertEquals(1, line.skippedDuplicate());
        assertEquals(1, line.skippedInvalid());
        var block = JokeBank.parse("# format: blocks\n---\nFirst line\ncontinues here\n---\nSecond story\n---\n", null);
        assertEquals(2, block.entries().size());
        assertTrue(block.entries().getFirst().text().contains("continues here"));
        var tooManyWords = JokeBank.parse("word ".repeat(JokeBank.MAX_WORDS + 1), null);
        assertEquals(1, tooManyWords.skippedInvalid());
        var tooLong = JokeBank.parse("x".repeat(JokeBank.MAX_CHARS + 1), null);
        assertEquals(1, tooLong.skippedInvalid());
        var control = JokeBank.parse("bad\u0000text", null);
        assertEquals(1, control.skippedInvalid());
        List<JokeBank.Entry> previous = line.entries();
        var oversized = JokeBank.parse("x".repeat(JokeBank.MAX_FILE_BYTES + 1), previous);
        assertTrue(oversized.retainedPrevious());
        assertEquals(previous, oversized.entries());
    }

    @Test
    void quietSelectionRespectsCooldownNoRepeatAndContextWeight() {
        List<JokeBank.Entry> entries = List.of(
                new JokeBank.Entry(1, "A creeper joke", java.util.Set.of("creeper")),
                new JokeBank.Entry(2, "A farm joke", java.util.Set.of("farm")),
                new JokeBank.Entry(3, "A plain joke", java.util.Set.of()));
        var first = JokeBank.choose(entries, JokeBank.History.empty(), "near a creeper", 1_000L, 10_000L, true)
                .orElseThrow();
        assertEquals(1, first.entry().id());
        assertTrue(
                JokeBank.choose(entries, first.history(), "farm", 2_000L, 10_000L, true)
                        .isEmpty(),
                "minimum gap suppresses a quick repeat");
        assertTrue(
                JokeBank.choose(entries, JokeBank.History.empty(), "creeper", 1_000L, 10_000L, false)
                        .isEmpty(),
                "danger/work/quiet gate suppresses");
        var second = JokeBank.choose(entries, first.history(), "a farm", 20_000L, 10_000L, true)
                .orElseThrow();
        assertEquals(2, second.entry().id(), "context theme weights the farm story");
        assertFalse(second.entry().id() == first.entry().id());
        var only = List.of(entries.getFirst());
        var one = JokeBank.choose(only, JokeBank.History.empty(), "", 1_000L, 0L, true)
                .orElseThrow();
        Optional<JokeBank.Selection> blocked = JokeBank.choose(only, one.history(), "", 2_000L, 0L, true);
        assertTrue(blocked.isEmpty(), "the same story never plays twice in a row");
        assertTrue(JokeBank.choose(only, one.history(), "", 1_000L + JokeBank.REPEAT_COOLDOWN_MILLIS, 0L, true)
                .isEmpty());
    }
}
