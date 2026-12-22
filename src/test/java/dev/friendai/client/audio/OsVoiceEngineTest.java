package dev.friendai.client.audio;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.speech.WavCodec;
import dev.friendai.features.speech.tts.OsVoice;
import dev.friendai.features.speech.tts.TtsClip;
import dev.friendai.foundation.text.UserFacingException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class OsVoiceEngineTest {
    private static final byte[] PCM = new byte[] {1, 2, 3, 4, 5, 6};

    private static OsVoiceEngine engine(
            OsVoice.Platform platform, String language, List<OsVoice.Voice> voices, OsVoice.ProcessRunner runner) {
        return new OsVoiceEngine(platform, language, Duration.ofSeconds(3), () -> voices, runner);
    }

    @Test
    void selectsTheMatchingVoiceSynthesizesOnTheWorkerAndDecodesItsWave() throws Exception {
        AtomicReference<OsVoice.Command> seenCommand = new AtomicReference<>();
        AtomicReference<Path> output = new AtomicReference<>();
        AtomicReference<Duration> timeout = new AtomicReference<>();
        byte[] wav = WavCodec.encode(PCM, 22_050);
        AtomicInteger listCalls = new AtomicInteger();
        OsVoiceEngine engine = new OsVoiceEngine(
                OsVoice.Platform.WINDOWS,
                "ru_ru",
                Duration.ofSeconds(4),
                () -> {
                    listCalls.incrementAndGet();
                    return List.of(new OsVoice.Voice("Anna", "ru-RU"), new OsVoice.Voice("David", "en-US"));
                },
                (command, file, limit) -> {
                    seenCommand.set(command);
                    output.set(file);
                    timeout.set(limit);
                    return wav;
                });

        TtsClip clip = engine.synthesize("Привет [[secret]]  world").join();

        assertEquals(22_050, clip.sampleRate());
        assertArrayEquals(PCM, clip.pcm16le());
        assertEquals(1, listCalls.get());
        assertEquals("powershell.exe", seenCommand.get().executable());
        assertFalse(seenCommand.get().arguments().stream().anyMatch(arg -> arg.contains("Привет")));
        assertTrue(seenCommand.get().arguments().stream().anyMatch(arg -> arg.contains("Anna")), "Anna is selected");
        assertEquals("Привет world", seenCommand.get().stdin());
        assertEquals(Duration.ofSeconds(4), timeout.get());
        assertFalse(Files.exists(output.get()), "the temp output is deleted after synthesis");
    }

    @Test
    void aBlockingSystemProcessDoesNotHoldTheCallingThread() throws Exception {
        // A system voice can take seconds. The call has to return a pending future immediately and synthesize on the
        // engine's own thread, or the speech worker's lookahead and playback would both stall behind it.
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        OsVoiceEngine engine = engine(
                OsVoice.Platform.MAC,
                "en_US",
                List.of(new OsVoice.Voice("David", "en-US")),
                (command, file, timeout) -> {
                    started.countDown();
                    try {
                        assertTrue(release.await(5, java.util.concurrent.TimeUnit.SECONDS), "the test released it");
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    return WavCodec.encode(PCM, 16_000);
                });

        long begin = System.nanoTime();
        var pending = engine.synthesize("Hello");
        long returnedMs = (System.nanoTime() - begin) / 1_000_000L;
        assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS), "synthesis started on its own thread");
        assertFalse(pending.isDone(), "a blocking system process must not complete the call inline");
        assertTrue(returnedMs < 1_000L, "synthesize returned without waiting for the process: " + returnedMs + " ms");
        release.countDown();
        assertEquals(16_000, pending.join().sampleRate());
        engine.close();
    }

    @Test
    void macSynthesisUsesSayWithTheMatchingLanguage() throws Exception {
        AtomicReference<OsVoice.Command> seen = new AtomicReference<>();
        OsVoiceEngine engine = engine(
                OsVoice.Platform.MAC,
                "en_US",
                List.of(new OsVoice.Voice("Haruka", "ja-JP"), new OsVoice.Voice("David", "en-US")),
                (command, file, timeout) -> {
                    seen.set(command);
                    return WavCodec.encode(PCM, 16_000);
                });

        TtsClip clip = engine.synthesize("Hello").join();

        assertEquals(16_000, clip.sampleRate());
        assertEquals("/usr/bin/say", seen.get().executable());
        assertTrue(seen.get().arguments().contains("David"));
        assertFalse(seen.get().arguments().stream().anyMatch(arg -> arg.contains("Hello")));
    }

    @Test
    void aMissingMatchingOrInstalledVoiceFailsAsNoSystemVoiceWithoutRunningAnything() {
        AtomicInteger runs = new AtomicInteger();
        for (OsVoiceEngine engine : List.of(
                engine(
                        OsVoice.Platform.WINDOWS,
                        "de_de",
                        List.of(new OsVoice.Voice("Anna", "ru-RU")),
                        (command, file, timeout) -> {
                            runs.incrementAndGet();
                            return WavCodec.encode(PCM, 16_000);
                        }),
                engine(OsVoice.Platform.WINDOWS, "en_us", List.of(), (command, file, timeout) -> {
                    runs.incrementAndGet();
                    return WavCodec.encode(PCM, 16_000);
                }),
                engine(
                        OsVoice.Platform.NONE,
                        "en_us",
                        List.of(new OsVoice.Voice("David", "en-US")),
                        (command, file, timeout) -> {
                            runs.incrementAndGet();
                            return WavCodec.encode(PCM, 16_000);
                        }))) {
            ExecutionException error = assertThrows(
                    ExecutionException.class, () -> engine.synthesize("Hello").get());
            UserFacingException failure = assertInstanceOf(UserFacingException.class, error.getCause());
            assertEquals(
                    "friendai.voice.tts.error.no_system_voice",
                    failure.userMessage().key());
        }
        assertEquals(0, runs.get(), "an unavailable system voice never launches a process");
    }

    @Test
    void malformedWaveAndAClosedEngineFailWithTypedErrors() {
        OsVoiceEngine malformed = engine(
                OsVoice.Platform.MAC, "en_us", List.of(new OsVoice.Voice("David", "en-US")), (command, file, timeout) ->
                        new byte[] {1, 2, 3});
        ExecutionException badWav = assertThrows(
                ExecutionException.class, () -> malformed.synthesize("Hello").get());
        assertEquals(
                "friendai.voice.tts.error.failed",
                assertInstanceOf(UserFacingException.class, badWav.getCause())
                        .userMessage()
                        .key());

        OsVoiceEngine closed = engine(
                OsVoice.Platform.MAC,
                "en_us",
                List.of(new OsVoice.Voice("David", "en-US")),
                (command, file, timeout) -> WavCodec.encode(PCM, 16_000));
        assertTrue(closed.isReady());
        closed.close();
        assertFalse(closed.isReady());
        ExecutionException afterClose = assertThrows(
                ExecutionException.class, () -> closed.synthesize("Hello").get());
        assertEquals(
                "friendai.voice.tts.error.failed",
                assertInstanceOf(UserFacingException.class, afterClose.getCause())
                        .userMessage()
                        .key());
    }
}
