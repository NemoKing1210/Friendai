package dev.friendai.features.speech;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class SpeechTimingTest {
    private static final UUID NOVA = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID EMBER = UUID.fromString("00000000-0000-0000-0000-0000000000a2");

    @Test
    void separatesQueueEngineSynthesisAndPlaybackByBackendAndBody() {
        SpeechTiming timing = new SpeechTiming();
        timing.record(new SpeechTiming.Event("playback", "completed", "local", true, NOVA, 10, 20, 30, 40));
        timing.record(new SpeechTiming.Event("playback", "completed", "local", true, NOVA, 20, 30, 50, 60));
        timing.record(new SpeechTiming.Event("playback", "cancelled", "local", true, NOVA, 30, 40, 70, 0));
        timing.record(new SpeechTiming.Event("playback", "completed", "cloud", false, EMBER, 0, 0, 100, 120));

        var facts = timing.summaryFacts();
        assertEquals("4", facts.get("events"));
        assertEquals("local|local|" + NOVA, facts.get("speech.0.key"));
        assertEquals("3", facts.get("speech.0.samples"));
        assertEquals("20", facts.get("speech.0.queueP50Ms"));
        assertEquals("30", facts.get("speech.0.engineP50Ms"));
        assertEquals("50", facts.get("speech.0.synthesisP50Ms"));
        assertEquals("40", facts.get("speech.0.playbackP50Ms"));
        assertTrue(facts.get("speech.0.outcomes").contains("cancelled=1"));
        assertEquals("cloud|cloud|" + EMBER, facts.get("speech.1.key"));
        assertEquals("100", facts.get("speech.1.synthesisP95Ms"));
    }

    @Test
    void storageStaysBoundedAcrossManyKeysAndSamples() {
        SpeechTiming timing = new SpeechTiming();
        for (int i = 0; i < 200; i++) {
            timing.record(new SpeechTiming.Event("playback", "completed", "local", true, NOVA, i, i, i, i));
        }
        assertEquals(200, timing.eventCount());
        assertEquals("200", timing.summaryFacts().get("events"));
        assertTrue(timing.summaryFacts().get("speech.0.playbackMaxMs") != null);
    }
}
