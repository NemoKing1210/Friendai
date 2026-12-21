package dev.friendai.agent.turn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ToolResultTextTest {
    @Test
    void aShortResultIsKeptWhole() {
        assertEquals("found 3 logs", ToolResultText.of("found 3 logs"));
        assertEquals("", ToolResultText.of(null));
    }

    @Test
    void aResultAtTheBoundIsKeptWhole() {
        String text = "x".repeat(ToolResultText.MAX_CHARS);
        assertEquals(text, ToolResultText.of(text));
    }

    @Test
    void aLongResultKeepsItsBeginningAndItsEndingAndSaysWhatIsMissing() {
        String text = "HEAD " + "m".repeat(20_000) + " TAIL";
        String bounded = ToolResultText.of(text);
        assertTrue(bounded.startsWith("HEAD "), bounded.substring(0, 40));
        assertTrue(bounded.endsWith(" TAIL"), bounded.substring(bounded.length() - 40));
        assertTrue(bounded.contains("characters omitted"), bounded);
        assertTrue(bounded.length() < text.length() / 3, "the bound did not shorten the result: " + bounded.length());
    }

    @Test
    void everyTruncatedResultStaysNearTheBound() {
        for (int size : new int[] {ToolResultText.MAX_CHARS + 1, 9_000, 200_000}) {
            String bounded = ToolResultText.of("a".repeat(size));
            assertTrue(
                    bounded.length() < ToolResultText.MAX_CHARS + 120,
                    "a " + size + " character result produced " + bounded.length() + " characters");
        }
    }

    @Test
    void theBoundNeverSplitsASurrogatePair() {
        String text = "a".repeat(ToolResultText.MAX_CHARS / 2 - 1) + "😀".repeat(5_000);
        String bounded = ToolResultText.of(text);
        for (int i = 0; i < bounded.length(); i++) {
            if (Character.isLowSurrogate(bounded.charAt(i))) {
                assertTrue(i > 0 && Character.isHighSurrogate(bounded.charAt(i - 1)), "a pair was split at " + i);
            }
        }
    }

    @Test
    void aMultiLineResultCutsOnWholeLineBoundaries() {
        // Many equal-length lines; the cut must fall between lines, never mid-row.
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 2_000; i++) text.append("row-").append(i).append(": some inventory item here\n");
        String bounded = ToolResultText.of(text.toString());
        String head = bounded.substring(0, bounded.indexOf("...["));
        String tail = bounded.substring(bounded.indexOf("]...\n") + 5);
        // The head ends at a newline (the original text's last kept line ends in one).
        assertTrue(head.endsWith("\n"), "the head cut a line in half: ..." + head.substring(head.length() - 20));
        // Every line in the kept part is whole: no line lacks its terminating newline except possibly the last tail
        // line.
        for (String line : head.split("\n")) {
            assertTrue(line.startsWith("row-"), "a partial line leaked into the head: " + line);
        }
        assertTrue(
                tail.startsWith("row-"), "the tail began mid-line: " + tail.substring(0, Math.min(20, tail.length())));
    }

    @Test
    void singleLineTextStillUsesTheCharacterCut() {
        String text = "x".repeat(20_000);
        String bounded = ToolResultText.of(text);
        assertTrue(bounded.contains("characters omitted"), bounded.length() + "");
        assertTrue(bounded.length() < ToolResultText.MAX_CHARS + 120);
    }
}
