package dev.friendai.features.speech.tts;

import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * Plays a FIFO of utterances with one utterance of synthesis lookahead: the following utterance's synthesis starts
 * just before the current clip begins to play, so consecutive sentences meet without a provider round trip between
 * them. One speech worker drives the loop; stop and cancellation flow through the job's own generation and permit
 * checks and the synthesis future.
 */
public final class SpeechLookahead {
    /** One utterance in the loop: start synthesis, wait for its clip, then play it. */
    public interface Job<C> {
        /** Starts synthesis and returns its clip future; called once per utterance. */
        CompletableFuture<C> synthesize();

        /** Waits for the synthesized clip, translating synthesis failures and cancellation for this job. */
        C await(CompletableFuture<C> synthesis);

        /** Plays the clip and blocks until it has played or was stopped. */
        void play(C clip);
    }

    private SpeechLookahead() {}

    /**
     * Polls jobs from {@code source} until it returns null. The following job's synthesis starts before the current
     * job plays; a synchronous synthesis failure is carried as a failed future so the current clip still plays. A
     * failure while awaiting or playing cancels the prefetched synthesis and propagates.
     */
    public static <C> void play(Supplier<? extends Job<C>> source) {
        play(source, null);
    }

    /**
     * The same loop with an isolated failure handler. When a handler is supplied, a synthesis or playback failure for
     * one job is reported to it and the loop continues with the next healthy job (including an already prefetched
     * one, which is not cancelled); when the handler is null the failure propagates as before.
     */
    public static <C> void play(Supplier<? extends Job<C>> source, BiConsumer<Job<C>, Throwable> onFailure) {
        Job<C> current = source.get();
        if (current == null) {
            return;
        }
        CompletableFuture<C> currentSynthesis = start(current);
        while (true) {
            C clip;
            try {
                clip = current.await(currentSynthesis);
            } catch (RuntimeException | Error failure) {
                if (onFailure == null) {
                    throw failure;
                }
                onFailure.accept(current, failure);
                current = source.get();
                if (current == null) {
                    return;
                }
                currentSynthesis = start(current);
                continue;
            }
            Job<C> following = source.get();
            CompletableFuture<C> followingSynthesis = following == null ? null : start(following);
            boolean failed = false;
            try {
                current.play(clip);
            } catch (RuntimeException | Error failure) {
                if (onFailure == null) {
                    if (followingSynthesis != null) {
                        followingSynthesis.cancel(true);
                    }
                    throw failure;
                }
                onFailure.accept(current, failure);
                failed = true;
            }
            if (following == null) {
                return;
            }
            current = following;
            currentSynthesis = followingSynthesis;
        }
    }

    private static <C> CompletableFuture<C> start(Job<C> job) {
        try {
            CompletableFuture<C> future = job.synthesize();
            if (future == null) {
                return CompletableFuture.failedFuture(new IllegalStateException("missing synthesis"));
            }
            return future;
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }
}
