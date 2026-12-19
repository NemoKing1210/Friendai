package dev.friendai.infrastructure.config;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import java.util.Objects;

/**
 * Compares the client voice settings before and after a save, so only the runtime that owns a changed part is
 * restarted: recognition settings restart the recognizer, synthesis settings restart speech, and wake settings re-arm
 * the listener. Logging, social and other settings leave every voice runtime alone.
 */
public final class VoiceConfigChanges {
    private static final Gson GSON = new Gson();

    /** What changed between two voice configurations. */
    public record Changes(boolean recognition, boolean speech, boolean wake) {
        public boolean any() {
            return recognition || speech || wake;
        }
    }

    /**
     * Immutable copy of one voice configuration, taken at save time. It is never printed: the cloud sections it
     * holds contain API keys, like the live configuration they were copied from.
     */
    public static final class Snapshot {
        private final JsonElement stt;
        private final JsonElement tts;
        private final JsonElement wake;
        private final boolean streamReplies;

        private Snapshot(JsonElement stt, JsonElement tts, JsonElement wake, boolean streamReplies) {
            this.stt = stt;
            this.tts = tts;
            this.wake = wake;
            this.streamReplies = streamReplies;
        }

        public static Snapshot of(ClientConfig.VoiceSection voice) {
            Objects.requireNonNull(voice, "voice");
            return new Snapshot(tree(voice.stt), tree(voice.tts), tree(voice.wake), voice.streamReplies);
        }

        private static JsonElement tree(Object section) {
            return section == null ? JsonNull.INSTANCE : GSON.toJsonTree(section);
        }
    }

    private VoiceConfigChanges() {}

    public static Changes changes(Snapshot previous, ClientConfig.VoiceSection next) {
        Objects.requireNonNull(previous, "previous");
        Snapshot current = Snapshot.of(next);
        return new Changes(
                !previous.stt.equals(current.stt),
                !previous.tts.equals(current.tts) || previous.streamReplies != current.streamReplies,
                !previous.wake.equals(current.wake));
    }
}
