package dev.friendai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class SpeechWorkerTest {
    @Test
    void clipConversionAndRecognitionRunOffTheCallingThread() throws Exception {
        AtomicReference<Thread> intake = new AtomicReference<>();
        AtomicReference<Thread> conversion = new AtomicReference<>();
        SpeechToText recognizer = new SpeechToText() {
            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public CompletableFuture<String> transcribe(float[] samples16k, String language) {
                conversion.set(Thread.currentThread());
                return CompletableFuture.completedFuture("ok " + samples16k.length + " " + language);
            }
        };
        byte[] pcm = new byte[320_000]; // ten seconds of 16 kHz mono PCM
        Thread caller = Thread.currentThread();
        CompletableFuture<String> result = recognizer.transcribeClip(pcm, "en");
        intake.set(caller);

        assertEquals(160_000, pcm.length / 2);
        assertTrue(result.get(5, TimeUnit.SECONDS).startsWith("ok "), result.join());
        assertNotEquals(intake.get(), conversion.get(), "clip conversion and recognition run on the speech worker");
        assertTrue(
                conversion.get().getName().equals("friendai-speech"),
                conversion.get().getName());
    }
}
