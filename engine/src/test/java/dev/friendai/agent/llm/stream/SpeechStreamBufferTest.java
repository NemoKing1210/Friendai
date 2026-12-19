package dev.friendai.agent.llm.stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class SpeechStreamBufferTest {
    private static SpeechStreamBuffer.Sentence sentence(long stream, long seq, String text, boolean last) {
        return sentence(stream, 7, seq, text, last);
    }

    private static SpeechStreamBuffer.Sentence sentence(
            long stream, long session, long seq, String text, boolean last) {
        return new SpeechStreamBuffer.Sentence(stream, session, seq, text, last);
    }

    @Test
    void acceptsTextUpToTheProtocolBoundAndRejectsLonger() {
        SpeechStreamBuffer buffer = new SpeechStreamBuffer();
        buffer.activate();
        String oneThousandFiveHundred = "x".repeat(1_500);
        assertEquals(
                SpeechStreamBuffer.Status.DELIVERED,
                buffer.offer(sentence(1, 0, oneThousandFiveHundred, false)).status());
        assertEquals(
                SpeechStreamBuffer.Status.DELIVERED,
                buffer.offer(sentence(1, 1, "y".repeat(SpeechStreamBuffer.MAX_TEXT), true))
                        .status());
        assertFalse(buffer.incomplete(1));
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> sentence(2, 0, "z".repeat(SpeechStreamBuffer.MAX_TEXT + 1), true));
    }

    @Test
    void sentencesAreDeliveredOnceInOrder() {
        SpeechStreamBuffer buffer = new SpeechStreamBuffer();
        buffer.activate();
        assertEquals(
                List.of("one"),
                buffer.offer(sentence(1, 0, "one", false)).ready().stream()
                        .map(SpeechStreamBuffer.Sentence::text)
                        .toList());
        var duplicate = buffer.offer(sentence(1, 0, "one", false));
        assertEquals(SpeechStreamBuffer.Status.DUPLICATE, duplicate.status());
        var last = buffer.offer(sentence(1, 1, "two", true));
        assertEquals(
                List.of("two"),
                last.ready().stream().map(SpeechStreamBuffer.Sentence::text).toList());
        assertFalse(buffer.incomplete(1));
    }

    @Test
    void outOfOrderSentencesWaitForTheGapToFill() {
        SpeechStreamBuffer buffer = new SpeechStreamBuffer();
        buffer.activate();
        assertEquals(
                SpeechStreamBuffer.Status.BUFFERED,
                buffer.offer(sentence(1, 2, "three", false)).status());
        assertEquals(
                SpeechStreamBuffer.Status.BUFFERED,
                buffer.offer(sentence(1, 1, "two", false)).status());
        var result = buffer.offer(sentence(1, 0, "one", false));
        assertEquals(
                List.of("one", "two", "three"),
                result.ready().stream().map(SpeechStreamBuffer.Sentence::text).toList());
    }

    @Test
    void anInvalidatedBufferRejectsSentencesAndDropsBufferedText() {
        SpeechStreamBuffer buffer = new SpeechStreamBuffer();
        buffer.activate();
        buffer.offer(sentence(1, 1, "two", false));
        assertTrue(buffer.incomplete(1));
        assertTrue(buffer.hasIncomplete());
        buffer.invalidate();
        assertFalse(buffer.isOpen());
        assertFalse(buffer.known(1));
        assertFalse(buffer.incomplete(1));
        assertFalse(buffer.hasIncomplete());
        assertEquals(
                SpeechStreamBuffer.Status.STALE_SESSION,
                buffer.offer(sentence(1, 0, "late", false)).status());
    }

    @Test
    void cancellingOpenStreamsStopsThemButKeepsTheBufferAcceptingTheNextReply() {
        SpeechStreamBuffer buffer = new SpeechStreamBuffer();
        buffer.activate();
        buffer.offer(sentence(1, 0, "one", false));
        buffer.offer(sentence(1, 2, "three", false));
        buffer.offer(sentence(2, 2, 0, "other", false));
        buffer.cancelOpenStreams();

        assertTrue(buffer.isOpen(), "a stop cuts the reply, not the session");
        assertFalse(buffer.incomplete(1));
        assertFalse(buffer.hasIncomplete());
        assertEquals(0, buffer.buffered(1), "the cancelled stream's buffered text is dropped");
        var late = buffer.offer(sentence(1, 1, "late", false));
        assertEquals(SpeechStreamBuffer.Status.DUPLICATE, late.status());
        assertTrue(late.ready().isEmpty(), "a stopped reply never resumes");
        var next = buffer.offer(sentence(3, 0, "next reply", false));
        assertEquals(SpeechStreamBuffer.Status.DELIVERED, next.status());
        assertEquals(
                List.of("next reply"),
                next.ready().stream().map(SpeechStreamBuffer.Sentence::text).toList());
    }

    @Test
    void concurrentStreamsDoNotResetOrInterfereWithEachOther() {
        SpeechStreamBuffer buffer = new SpeechStreamBuffer();
        buffer.activate();
        assertEquals(
                SpeechStreamBuffer.Status.DELIVERED,
                buffer.offer(sentence(1, 1, 0, "first one", false)).status());
        assertEquals(
                SpeechStreamBuffer.Status.DELIVERED,
                buffer.offer(sentence(2, 2, 0, "second one", false)).status());
        var outOfOrder = buffer.offer(sentence(1, 1, 2, "first three", true));
        assertEquals(SpeechStreamBuffer.Status.BUFFERED, outOfOrder.status());
        assertTrue(outOfOrder.ready().isEmpty(), "the gap keeps the last sentence buffered");
        var filled = buffer.offer(sentence(1, 1, 1, "first two", false));
        assertEquals(
                List.of("first two", "first three"),
                filled.ready().stream().map(SpeechStreamBuffer.Sentence::text).toList());
        assertFalse(buffer.incomplete(1));
        assertTrue(buffer.incomplete(2), "the second stream is still open");
        var secondLast = buffer.offer(sentence(2, 2, 1, "second two", true));
        assertEquals(
                List.of("second two"),
                secondLast.ready().stream()
                        .map(SpeechStreamBuffer.Sentence::text)
                        .toList());
        assertFalse(buffer.hasIncomplete());
    }

    @Test
    void aReusedStreamIdFromANewerSessionStartsFresh() {
        SpeechStreamBuffer buffer = new SpeechStreamBuffer();
        buffer.activate();
        buffer.offer(sentence(1, 7, 1, "old second", false));
        var restarted = buffer.offer(sentence(1, 8, 0, "new first", false));
        assertEquals(SpeechStreamBuffer.Status.DELIVERED, restarted.status());
        assertEquals(
                List.of("new first"),
                restarted.ready().stream()
                        .map(SpeechStreamBuffer.Sentence::text)
                        .toList());
        assertEquals(0, buffer.buffered(1), "the old stream's buffered text is gone");
        assertEquals(1L, buffer.nextSequence(1).orElseThrow());
    }

    @Test
    void aGapBeyondTheBoundAndTooManyOpenStreamsAreRefused() {
        SpeechStreamBuffer buffer = new SpeechStreamBuffer();
        buffer.activate();
        assertEquals(
                SpeechStreamBuffer.Status.UNKNOWN_STREAM,
                buffer.offer(sentence(1, SpeechStreamBuffer.MAX_PENDING + 2, "far", false))
                        .status());

        for (long stream = 2; stream <= SpeechStreamBuffer.MAX_STREAMS; stream++) {
            buffer.offer(sentence(stream, 0, "x", false));
        }
        assertEquals(
                SpeechStreamBuffer.Status.UNKNOWN_STREAM,
                buffer.offer(sentence(SpeechStreamBuffer.MAX_STREAMS + 1, 0, "new", false))
                        .status());
    }

    @Test
    void completedStreamsAreEvictedSoLongSessionsKeepAcceptingReplies() {
        SpeechStreamBuffer buffer = new SpeechStreamBuffer();
        buffer.activate();
        for (long stream = 1; stream <= SpeechStreamBuffer.MAX_STREAMS; stream++) {
            buffer.offer(sentence(stream, 0, "x", true));
        }
        var next = buffer.offer(sentence(SpeechStreamBuffer.MAX_STREAMS + 1, 0, "new", true));
        assertEquals(SpeechStreamBuffer.Status.DELIVERED, next.status());
    }

    @Test
    void aLastSentenceBeforeAnEarlierOneMarksTheStreamOnlyAfterTheGapFills() {
        SpeechStreamBuffer buffer = new SpeechStreamBuffer();
        buffer.activate();
        buffer.offer(sentence(1, 1, "end", true));
        assertTrue(buffer.incomplete(1));
        var result = buffer.offer(sentence(1, 0, "start", false));
        assertEquals(2, result.ready().size());
        assertFalse(buffer.incomplete(1));
    }

    @Test
    void tooLongTextIsRejectedBeforeItEntersTheBuffer() {
        try {
            new SpeechStreamBuffer.Sentence(1, 7, 0, "x".repeat(SpeechStreamBuffer.MAX_TEXT + 1), false);
            throw new AssertionError("expected rejection");
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }
}
