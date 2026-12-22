package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Long teammate lines are fitted at a boundary instead of rejected outright. */
class TeammateTextTest {
    @Test
    void aShortMessageIsUnchanged() {
        assertEquals("Ada, bring the logs.", TeammateText.fit("Ada, bring the logs.", 200));
    }

    @Test
    void aLongMessageEndsAtTheLastSentenceBoundary() {
        String text = "Ada, please bring the oak logs from the chest behind the house. ".repeat(4)
                + "Then meet me at the bridge.";
        String fitted = TeammateText.fit(text, 200);

        assertTrue(TeammateText.length(fitted) <= 200, "length " + TeammateText.length(fitted));
        assertTrue(fitted.endsWith("."), "cut at a sentence end: " + fitted);
        assertTrue(!fitted.endsWith(" ") && !fitted.isBlank(), fitted);
        assertTrue(text.startsWith(fitted), "the fitted line is a prefix of the message");
        assertTrue(TeammateText.length(fitted) > 120, "the fit keeps most of the line: " + fitted);
    }

    @Test
    void aLongSentenceFallsBackToAWordBoundary() {
        String text = "bring " + "word ".repeat(60);
        String fitted = TeammateText.fit(text, 200);

        assertTrue(TeammateText.length(fitted) <= 200, fitted);
        assertTrue(fitted.endsWith("word"), "cuts after a whole word: " + fitted);
        assertTrue(!fitted.endsWith(" "), fitted);
        assertTrue(text.startsWith(fitted), fitted);
    }

    @Test
    void aSingleUnbrokenLineIsHardClipped() {
        String text = "x".repeat(350);
        String fitted = TeammateText.fit(text, 200);

        assertEquals(200, TeammateText.length(fitted));
        assertEquals("x".repeat(200), fitted);
    }
}
