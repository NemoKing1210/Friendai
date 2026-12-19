package dev.friendai.client.render;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SpeakingIndicatorTest {
    private static final UUID COMPANION = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-0000000000bb");

    private final AtomicLong now = new AtomicLong();

    @BeforeEach
    void useManualClock() {
        SpeakingIndicator.useClockForTests(now::get);
        SpeakingIndicator.reset();
    }

    @AfterEach
    void restoreClock() {
        SpeakingIndicator.useClockForTests(null);
        SpeakingIndicator.reset();
    }

    @Test
    void markFadesInWhileTheClipPlays() {
        SpeakingIndicator.begin(COMPANION);

        assertEquals(0.0F, SpeakingIndicator.alpha(COMPANION), 0.001F);
        now.set(SpeakingIndicator.FADE_IN_NANOS / 2);
        assertEquals(0.5F, SpeakingIndicator.alpha(COMPANION), 0.01F);
        now.set(SpeakingIndicator.FADE_IN_NANOS);
        assertEquals(1.0F, SpeakingIndicator.alpha(COMPANION), 0.001F);
    }

    @Test
    void markFadesOutAfterTheClipEnds() {
        SpeakingIndicator.begin(COMPANION);
        now.set(SpeakingIndicator.FADE_IN_NANOS);
        SpeakingIndicator.end(COMPANION);

        assertEquals(1.0F, SpeakingIndicator.alpha(COMPANION), 0.001F);
        now.set(SpeakingIndicator.FADE_IN_NANOS + SpeakingIndicator.FADE_OUT_NANOS / 2);
        assertEquals(0.5F, SpeakingIndicator.alpha(COMPANION), 0.01F);
        now.set(SpeakingIndicator.FADE_IN_NANOS + SpeakingIndicator.FADE_OUT_NANOS);
        assertEquals(0.0F, SpeakingIndicator.alpha(COMPANION), 0.001F);
    }

    @Test
    void nextSentenceWhileFadingOutReturnsTheMarkToFull() {
        SpeakingIndicator.begin(COMPANION);
        now.set(SpeakingIndicator.FADE_IN_NANOS);
        SpeakingIndicator.end(COMPANION);
        now.set(SpeakingIndicator.FADE_IN_NANOS + SpeakingIndicator.FADE_OUT_NANOS / 2);

        SpeakingIndicator.begin(COMPANION);

        assertEquals(1.0F, SpeakingIndicator.alpha(COMPANION), 0.001F);
        now.set(SpeakingIndicator.FADE_IN_NANOS + SpeakingIndicator.FADE_OUT_NANOS);
        SpeakingIndicator.end(COMPANION);
        now.set(SpeakingIndicator.FADE_IN_NANOS + SpeakingIndicator.FADE_OUT_NANOS * 2);
        assertEquals(0.0F, SpeakingIndicator.alpha(COMPANION), 0.001F);
    }

    @Test
    void repeatedBeginDoesNotRestartTheFadeIn() {
        SpeakingIndicator.begin(COMPANION);
        now.set(SpeakingIndicator.FADE_IN_NANOS / 2);

        SpeakingIndicator.begin(COMPANION);

        assertEquals(0.5F, SpeakingIndicator.alpha(COMPANION), 0.01F);
    }

    @Test
    void anotherCompanionsClipEndsTheEarlierMark() {
        SpeakingIndicator.begin(COMPANION);
        now.set(SpeakingIndicator.FADE_IN_NANOS);

        SpeakingIndicator.switchTo(OTHER);
        now.addAndGet(SpeakingIndicator.FADE_OUT_NANOS);

        assertEquals(0.0F, SpeakingIndicator.alpha(COMPANION), 0.001F, "the first companion's mark is gone");
        assertEquals(1.0F, SpeakingIndicator.alpha(OTHER), 0.001F, "the speaking companion's mark is lit");
    }

    @Test
    void anotherChunkOfTheSameCompanionKeepsTheMarkLit() {
        SpeakingIndicator.begin(COMPANION);
        now.set(SpeakingIndicator.FADE_IN_NANOS);

        SpeakingIndicator.switchTo(COMPANION);

        assertEquals(1.0F, SpeakingIndicator.alpha(COMPANION), 0.001F, "a sentence break does not blink the mark");
    }

    @Test
    void endAllFadesEveryMarkWhenTheQueueDrains() {
        SpeakingIndicator.begin(COMPANION);
        SpeakingIndicator.begin(OTHER);
        now.set(SpeakingIndicator.FADE_IN_NANOS);

        SpeakingIndicator.endAll();
        now.addAndGet(SpeakingIndicator.FADE_OUT_NANOS);

        assertEquals(0.0F, SpeakingIndicator.alpha(COMPANION), 0.001F);
        assertEquals(0.0F, SpeakingIndicator.alpha(OTHER), 0.001F);
    }

    @Test
    void clearDropsTheMarkWithoutFading() {
        SpeakingIndicator.begin(COMPANION);
        now.set(SpeakingIndicator.FADE_IN_NANOS);

        SpeakingIndicator.clear();

        assertEquals(0.0F, SpeakingIndicator.alpha(COMPANION), 0.001F);
    }

    @Test
    void unknownAndMissingIdsAreSilent() {
        assertEquals(0.0F, SpeakingIndicator.alpha(null), 0.001F);
        assertEquals(0.0F, SpeakingIndicator.alpha(UUID.randomUUID()), 0.001F);
        SpeakingIndicator.begin(null);
        SpeakingIndicator.end(null);
        assertEquals(0.0F, SpeakingIndicator.alpha(COMPANION), 0.001F);
    }
}
