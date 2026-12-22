package dev.friendai.client.audio;

import dev.friendai.features.speech.WavCodec;
import dev.friendai.features.speech.tts.OsVoice;
import dev.friendai.features.speech.tts.SpeechEngine;
import dev.friendai.features.speech.tts.TtsClip;
import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Operating-system voices running through the fixed {@code powershell.exe}/SAPI or {@code /usr/bin/say} commands in
 * {@link OsVoice}. Synthesis runs on a private single-thread daemon executor, so the speech worker stays free for
 * playback and lookahead while a slow system voice (up to the process timeout) is still bounded to one utterance at
 * a time. The result enters the normal PCM playback queue, spatial mix and stop path. The installed voice list is read
 * once through the supplier and only a voice matching the configured language is ever used.
 */
public final class OsVoiceEngine implements SpeechEngine {
    private final OsVoice.Platform platform;
    private final String language;
    private final Duration timeout;
    private final Supplier<List<OsVoice.Voice>> voices;
    private final OsVoice.ProcessRunner runner;
    private final java.util.concurrent.ExecutorService worker =
            java.util.concurrent.Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "friendai-os-voice");
                thread.setDaemon(true);
                return thread;
            });
    private final Object lock = new Object();
    private boolean closed;

    public OsVoiceEngine(
            OsVoice.Platform platform,
            String language,
            Duration timeout,
            Supplier<List<OsVoice.Voice>> voices,
            OsVoice.ProcessRunner runner) {
        this.platform = platform == null ? OsVoice.Platform.NONE : platform;
        this.language = language == null ? "" : language;
        this.timeout = timeout == null ? Duration.ofSeconds(OsVoice.DEFAULT_TIMEOUT_SECONDS) : timeout;
        this.voices = voices;
        this.runner = runner;
    }

    @Override
    public boolean isReady() {
        synchronized (lock) {
            return !closed && platform != OsVoice.Platform.NONE;
        }
    }

    @Override
    public CompletableFuture<TtsClip> synthesize(String text) {
        synchronized (lock) {
            if (closed) {
                return CompletableFuture.failedFuture(uf("friendai.voice.tts.error.failed"));
            }
        }
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        return generate(text);
                    } catch (UserFacingException error) {
                        throw new java.util.concurrent.CompletionException(error);
                    } catch (RuntimeException | LinkageError error) {
                        throw new java.util.concurrent.CompletionException(uf("friendai.voice.tts.error.failed"));
                    }
                },
                worker);
    }

    private TtsClip generate(String text) {
        if (platform == OsVoice.Platform.NONE) {
            throw uf("friendai.voice.tts.error.no_system_voice");
        }
        List<OsVoice.Voice> available;
        try {
            available = voices == null ? List.of() : voices.get();
        } catch (RuntimeException unavailable) {
            available = List.of();
        }
        Optional<OsVoice.Voice> voice = OsVoice.selectVoice(language, language, available);
        if (voice.isEmpty()) {
            throw uf("friendai.voice.tts.error.no_system_voice");
        }
        byte[] wav = OsVoice.synthesize(platform, voice.get(), text, timeout, runner);
        try {
            return WavCodec.decodeClip(wav);
        } catch (IllegalArgumentException invalid) {
            throw uf("friendai.voice.tts.error.failed");
        }
    }

    @Override
    public void close() {
        synchronized (lock) {
            closed = true;
        }
        worker.shutdownNow();
    }

    private static UserFacingException uf(String key) {
        return new UserFacingException(UserMessage.of(key));
    }
}
