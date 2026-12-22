package dev.friendai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.client.runtime.ClientLifecycle;
import dev.friendai.foundation.session.ClientSessionId;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class WhisperLocalSttTest {
    @Test
    void disconnectKeepsAcceptedTranscriptionContextAliveUntilTheQueuedWorkFinishes() {
        var backend = new FakeBackend();
        var executor = new ManualExecutorService();
        var stt = new WhisperLocalStt(Path.of("fake-model.bin"), backend, executor);
        var lifecycle = new ClientLifecycle();
        ClientSessionId session = lifecycle.onConnect();
        lifecycle.ownSession(session, stt);
        var deliveredResults = new ArrayList<String>();

        var result = stt.transcribe(new float[] {0.25f, -0.25f}, "en");
        result.thenAccept(text -> {
            if (lifecycle.accepts(session)) deliveredResults.add(text);
        });
        lifecycle.onDisconnect(session);
        lifecycle.onDisconnect(session);

        assertFalse(stt.isReady());
        executor.runAll();

        assertEquals("recognized speech", result.join());
        assertTrue(deliveredResults.isEmpty());
        assertEquals(List.of("open", "transcribe", "close"), backend.operations);
        assertSame(backend.context, backend.transcribedContext);
        assertSame(backend.context, backend.closedContext);
        assertEquals(1, backend.closeCount.get());
    }

    @Test
    void theModelIsOpenedOnTheWorkerAndOnlyAfterVerification() {
        var backend = new FakeBackend();
        var executor = new ManualExecutorService();
        var verified = new AtomicInteger();
        var stt = new WhisperLocalStt(Path.of("fake-model.bin"), backend, executor, () -> {
            verified.incrementAndGet();
            return true;
        });

        assertTrue(stt.isReady(), "a lazy recognizer is ready to try, not loaded yet");
        assertTrue(backend.operations.isEmpty(), "constructing it must not touch native code: " + backend.operations);

        var result = stt.transcribe(new float[] {0.5f, -0.5f}, "en");
        executor.runAll();

        assertEquals("recognized speech", result.join());
        assertEquals(List.of("open", "transcribe"), backend.operations, "open runs on the worker before use");
        assertEquals(1, verified.get(), "verification runs once, before the native open");
        stt.close();
        executor.runAll();
        assertEquals(1, verified.get(), "a closed recognizer does not reopen");
    }

    @Test
    void aSlowNativeOpenDoesNotBlockIsReadyOrClose() throws Exception {
        var backend = new BlockingBackend();
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var stt = new WhisperLocalStt(Path.of("fake-model.bin"), backend, executor, () -> true);
            var first = stt.transcribe(new float[] {0.5f}, "en");
            backend.opening.await(5, java.util.concurrent.TimeUnit.SECONDS);

            // While the native load runs, the client thread must still be able to ask readiness and to disconnect.
            long start = System.nanoTime();
            assertTrue(stt.isReady(), "readiness is answered without waiting for the model load");
            stt.close();
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            assertTrue(elapsedMs < 1_000L, "isReady/close waited for the native open: " + elapsedMs + " ms");

            backend.release.countDown();
            // The in-flight call was accepted before the disconnect, so it runs and settles once the open returns.
            assertEquals("recognized speech", first.get(5, java.util.concurrent.TimeUnit.SECONDS));
        } finally {
            backend.release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void aFailedVerificationNeverOpensTheModel() {
        var backend = new FakeBackend();
        var executor = new ManualExecutorService();
        var stt = new WhisperLocalStt(Path.of("fake-model.bin"), backend, executor, () -> false);

        var result = stt.transcribe(new float[] {0.5f, -0.5f}, "en");
        executor.runAll();

        assertTrue(result.isCompletedExceptionally(), "an unverified model must not transcribe");
        assertTrue(backend.operations.isEmpty(), "no native open: " + backend.operations);
    }

    private static final class FakeBackend implements WhisperLocalStt.Backend {
        private final Object context = new Object();
        private final List<String> operations = new ArrayList<>();
        private final AtomicInteger closeCount = new AtomicInteger();
        private Object transcribedContext;
        private Object closedContext;

        @Override
        public Object open(Path model) {
            assertEquals(Path.of("fake-model.bin"), model);
            operations.add("open");
            return context;
        }

        @Override
        public String transcribe(Object actualContext, float[] samples16k, String language) {
            transcribedContext = actualContext;
            assertEquals(2, samples16k.length);
            assertEquals("en", language);
            operations.add("transcribe");
            return "recognized speech";
        }

        @Override
        public void close(Object actualContext) {
            closedContext = actualContext;
            closeCount.incrementAndGet();
            operations.add("close");
        }
    }

    private static final class ManualExecutorService extends AbstractExecutorService {
        private final Queue<Runnable> queue = new ArrayDeque<>();
        private boolean shutdown;

        @Override
        public void shutdown() {
            shutdown = true;
        }

        @Override
        public List<Runnable> shutdownNow() {
            shutdown = true;
            var pending = new ArrayList<>(queue);
            queue.clear();
            return pending;
        }

        @Override
        public boolean isShutdown() {
            return shutdown;
        }

        @Override
        public boolean isTerminated() {
            return shutdown && queue.isEmpty();
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return isTerminated();
        }

        @Override
        public void execute(Runnable command) {
            if (shutdown) throw new IllegalStateException("executor is shut down");
            queue.add(command);
        }

        void runAll() {
            Runnable next;
            while ((next = queue.poll()) != null) next.run();
        }
    }

    /** Holds {@code open} until the test releases it, so the monitor-free path is observable. */
    private static final class BlockingBackend implements WhisperLocalStt.Backend {
        final java.util.concurrent.CountDownLatch opening = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);

        @Override
        public Object open(Path model) {
            opening.countDown();
            try {
                release.await(5, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return new Object();
        }

        @Override
        public String transcribe(Object context, float[] samples16k, String language) {
            return "recognized speech";
        }

        @Override
        public void close(Object context) {}
    }
}
