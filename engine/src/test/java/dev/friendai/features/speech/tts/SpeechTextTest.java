package dev.friendai.features.speech.tts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class SpeechTextTest {
    @Test
    void stripsMarkdownEmphasisAndCode() {
        assertEquals(List.of("Hello world"), SpeechText.cleanAndSplit("**Hello** `world`", 100));
        assertEquals(List.of("Hello"), SpeechText.cleanAndSplit("```java\nint x = 1;\n```\nHello", 100));
    }

    @Test
    void keepsLinkLabelsAndDropsUrls() {
        assertEquals(List.of("Read this now."), SpeechText.cleanAndSplit("Read [this](https://example.com) now.", 100));
        assertEquals(List.of("Go to now."), SpeechText.cleanAndSplit("Go to https://example.com/x now.", 100));
    }

    @Test
    void splitsAtSentencesAndSpaces() {
        assertEquals(
                List.of("First sentence.", "Second sentence!"),
                SpeechText.cleanAndSplit("First sentence. Second sentence!", 20));
        assertEquals(List.of("aaaa bbbb", "cccc dddd"), SpeechText.cleanAndSplit("aaaa bbbb cccc dddd", 9));
    }

    @Test
    void splitUtf8PreservesTextAndRespectsCharacterAndByteBounds() {
        String longText = "word ".repeat(300) + "end.";
        List<String> frames = SpeechText.splitUtf8(longText, 1_000, 2_000);
        assertEquals(longText, String.join("", frames));
        assertTrue(frames.size() >= 2, "the text is split: " + frames.size());
        for (String frame : frames) {
            assertTrue(frame.length() <= 1_000, "character bound: " + frame.length());
            assertTrue(frame.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 2_000);
        }
        String cyrillic = "привет ".repeat(400);
        List<String> cyrillicFrames = SpeechText.splitUtf8(cyrillic, 1_000, 2_000);
        assertEquals(cyrillic, String.join("", cyrillicFrames));
        for (String frame : cyrillicFrames) {
            assertTrue(frame.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 2_000);
        }
        assertEquals(List.of(), SpeechText.splitUtf8("", 1_000, 2_000));
        assertEquals(List.of(), SpeechText.splitUtf8(null, 1_000, 2_000));
    }

    @Test
    void blankInputProducesNothing() {
        assertEquals(List.of(), SpeechText.cleanAndSplit("   ", 100));
        assertEquals(List.of(), SpeechText.cleanAndSplit(null, 100));
    }
}
