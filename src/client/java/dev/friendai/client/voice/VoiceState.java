package dev.friendai.client.voice;

import dev.friendai.features.speech.TranscriptText;
import dev.friendai.foundation.text.UserMessage;

/** What the voice pipeline is doing, for the HUD. */
public final class VoiceState {
    public enum Kind {
        IDLE,
        /** Hands-free listening for the wake word; the microphone is open but nothing is being transcribed. */
        LISTENING,
        RECORDING,
        TRANSCRIBING,
        /** A recognized line reached the connection; the companion's answer follows on its own. */
        SENT,
        ERROR
    }

    /** Longest recognition partial the HUD keeps; the recognizer caps before publishing, this is the display bound. */
    public static final int MAX_PARTIAL_CHARS = 240;

    /** @param partial replaceable local recognition text during recording; never a translation key or a turn */
    public record Snapshot(Kind kind, UserMessage message, long sinceMillis, String partial) {}

    private static volatile Snapshot current = new Snapshot(Kind.IDLE, null, System.currentTimeMillis(), null);

    private VoiceState() {}

    public static void set(Kind kind, UserMessage message) {
        set(kind, message, System.currentTimeMillis());
    }

    /** Sets the state with an explicit timestamp, for a caller or a test that already measured when it happened. */
    public static void set(Kind kind, UserMessage message, long sinceMillis) {
        current = new Snapshot(kind, message, sinceMillis, null);
    }

    /**
     * Replaces the recognition text shown while recording. Stale or blank updates are ignored, and the text is
     * capped by code points so a long decode never grows the HUD without bound.
     */
    public static void setPartial(String partial) {
        Snapshot shown = current;
        if (shown.kind() != Kind.RECORDING) {
            return;
        }
        String capped = TranscriptText.cap(partial, MAX_PARTIAL_CHARS);
        if (capped.isEmpty() || capped.equals(shown.partial())) {
            return;
        }
        current = new Snapshot(Kind.RECORDING, null, shown.sinceMillis(), capped);
    }

    public static Snapshot current() {
        return current;
    }
}
