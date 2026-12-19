package dev.friendai.client.voice;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One daemon worker for speech clip preparation, so conversions never block the client thread. */
public final class SpeechWorker {
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "friendai-speech");
        thread.setDaemon(true);
        return thread;
    });

    private SpeechWorker() {}

    public static ExecutorService executor() {
        return EXECUTOR;
    }
}
