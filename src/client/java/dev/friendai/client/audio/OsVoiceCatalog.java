package dev.friendai.client.audio;

import dev.friendai.features.speech.tts.OsVoice;
import java.util.List;
import java.util.Optional;

/**
 * Application-wide operating-system voice detection: the platform is read once and the installed voice list is
 * discovered once per process on the calling speech worker, then reused for every later reply. The settings screen
 * only reads {@link #cached()} so it never blocks on a process launch.
 */
public final class OsVoiceCatalog {
    private static final Object LOCK = new Object();
    private static volatile OsVoice.Platform platform;
    private static volatile List<OsVoice.Voice> voices;

    private OsVoiceCatalog() {}

    /** The current platform, detected once per process. */
    public static OsVoice.Platform platform() {
        OsVoice.Platform current = platform;
        if (current == null) {
            current = OsVoice.detect();
            platform = current;
        }
        return current;
    }

    /** The installed system voices, discovered at most once per process; intended for a worker thread. */
    public static List<OsVoice.Voice> voices() {
        List<OsVoice.Voice> cached = voices;
        if (cached != null) return cached;
        synchronized (LOCK) {
            if (voices != null) return voices;
            List<OsVoice.Voice> discovered;
            try {
                discovered =
                        OsVoice.listVoices(platform(), OsVoice.DEFAULT_LIST_TIMEOUT, OsVoice.OutputRunner.system());
            } catch (RuntimeException unavailable) {
                discovered = List.of();
            }
            voices = List.copyOf(discovered);
            return voices;
        }
    }

    /** The voice list only when it has already been discovered, so the screen never launches a process itself. */
    public static Optional<List<OsVoice.Voice>> cached() {
        List<OsVoice.Voice> current = voices;
        return current == null ? Optional.empty() : Optional.of(current);
    }
}
