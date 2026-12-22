package dev.friendai.features.speech;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class VoiceTranscriptTest {
    @Test
    void theLimitIsCountedInUtf8BytesNotCharacters() {
        String ascii = "a".repeat(VoiceTranscript.MAX_WIRE_BYTES);
        assertEquals(VoiceTranscript.Readiness.READY, VoiceTranscript.classify(ascii));

        String cyrillic = "я".repeat(250);
        assertEquals(VoiceTranscript.MAX_WIRE_BYTES, VoiceTranscript.wireBytes(cyrillic));
        assertEquals(VoiceTranscript.Readiness.READY, VoiceTranscript.classify(cyrillic));

        String oneTooMany = "я".repeat(251);
        assertEquals(VoiceTranscript.Readiness.TOO_LONG, VoiceTranscript.classify(oneTooMany));
        assertEquals(
                VoiceTranscript.Readiness.TOO_LONG,
                VoiceTranscript.classify("🙂".repeat(126)),
                "a surrogate pair costs four bytes");
    }

    @Test
    void blankTextIsEmptyAndSurroundingSpaceIsDroppedNotCut() {
        assertEquals(VoiceTranscript.Readiness.EMPTY, VoiceTranscript.classify(null));
        assertEquals(VoiceTranscript.Readiness.EMPTY, VoiceTranscript.classify("   "));
        assertEquals("build a house", VoiceTranscript.normalize("  build a house  "));
        assertEquals(
                VoiceTranscript.Readiness.READY,
                VoiceTranscript.classify(" " + "a".repeat(VoiceTranscript.MAX_WIRE_BYTES) + " "),
                "the trailing space is not part of the command");
    }

    @Test
    void recognizerSpecialTokensAreRemovedAndWhitespaceIsCollapsed() {
        assertEquals("Ну и ч ты за мной ходишь?", VoiceTranscript.normalize("Ну и ч<unk> ты за мной ходишь?"));
        assertEquals("hello", VoiceTranscript.normalize("<s> hello </s> <pad>"));
        assertEquals("hello world", VoiceTranscript.normalize("hello<mask><|endoftext|>world"));
        assertEquals("hello world", VoiceTranscript.normalize("hello <｜startoftranscript｜><UNK> world"));
        assertEquals("hello world", VoiceTranscript.normalize("hello <0x0A> world"));
        assertEquals("build a house", VoiceTranscript.normalize("  build \t a\n\n house  "));
    }

    @Test
    void ordinaryPunctuationTextAndNonTokenAnglesStay() {
        assertEquals(
                "Привет, мир! Как дела? 1 < 2 and 3 > 2.",
                VoiceTranscript.normalize("  Привет, мир! Как дела? 1 < 2 and 3 > 2.  "));
        assertEquals("use <b> here", VoiceTranscript.normalize("use <b> here"));
    }

    @Test
    void recognitionNormalizesBoundedAlternativesAndHandlesMissingConfidence() {
        SpeechRecognition textOnly = SpeechRecognition.textOnly("  <unk> mine coal  ");
        assertEquals("mine coal", textOnly.text());
        assertTrue(textOnly.alternatives().isEmpty());
        assertEquals(SpeechRecognition.UNKNOWN_CONFIDENCE, textOnly.confidencePercent());
        assertFalse(textOnly.lowConfidence(), "absent confidence is never guessed as low");
        assertFalse(textOnly.uncertain(), "a text-only recognizer keeps immediate local controls");

        SpeechRecognition rich = new SpeechRecognition(
                "bring me an irn ingot",
                List.of("bring me an iron ingot", "bring me an iron ingot", " ", "one", "two"),
                42);
        assertEquals(3, rich.alternatives().size(), "alternatives are bounded and de-duplicated");
        assertEquals(42, rich.confidencePercent());
        assertTrue(rich.uncertain(), "low confidence and distinct alternatives are uncertain");
        assertEquals(100, SpeechRecognition.confidencePercentOf(1.2), "confidence is clamped to a percentage");
        assertEquals(SpeechRecognition.UNKNOWN_CONFIDENCE, SpeechRecognition.confidencePercentOf(Double.NaN));
    }

    @Test
    void tokenOnlyTextIsEmptyAndTheWireLimitCountsTheCleanedLine() {
        assertEquals("", VoiceTranscript.normalize("<unk>"));
        assertEquals("", VoiceTranscript.normalize("<s> </s> <pad>"));
        assertEquals(VoiceTranscript.Readiness.EMPTY, VoiceTranscript.classify("<unk> <pad>"));
        String atLimit = "a".repeat(VoiceTranscript.MAX_WIRE_BYTES);
        assertEquals(
                VoiceTranscript.Readiness.READY,
                VoiceTranscript.classify(atLimit + "<unk>"),
                "removed tokens do not count against the wire limit");
    }
}
