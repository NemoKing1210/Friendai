package dev.friendai.client.tts;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class PlaybackPresenceTest {
    @Test
    void centredSpeechKeepsPlayingWhenTheCompanionBodyIsGone() {
        assertEquals(
                PlaybackPresence.Action.KEEP_CENTRED,
                PlaybackPresence.tickAction(false, false),
                "a centred reply must not be cut off by a dead, unloaded or untracked body");
    }

    @Test
    void spatialSpeechStopsWhenTheCompanionBodyIsGone() {
        assertEquals(
                PlaybackPresence.Action.STOP,
                PlaybackPresence.tickAction(true, false),
                "a spatial reply depends on the companion's position and stops with its body");
    }

    @Test
    void spatialSpeechTracksALiveCompanionBody() {
        assertEquals(
                PlaybackPresence.Action.TRACK_SPATIAL,
                PlaybackPresence.tickAction(true, true),
                "a live body keeps the spatial mix up to date");
    }
}
