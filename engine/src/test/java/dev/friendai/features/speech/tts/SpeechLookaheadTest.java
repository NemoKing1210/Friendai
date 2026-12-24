package dev.friendai.features.speech.tts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class SpeechLookaheadTest {
    @Test
    void nextSynthesisStartsBeforeCurrentClipPlays() throws Exception {
        List<String> events = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch playEntered = new CountDownLatch(1);
        CountDownLatch releasePlay = new CountDownLatch(1);
        CountDownLatch secondSynthesisStarted = new CountDownLatch(1);
        FakeJob first = new FakeJob(
                () -> {
                    events.add("synth:first");
                    return CompletableFuture.completedFuture("one");
                },
                clip -> {
                    events.add("play:first:start");
                    playEntered.countDown();
                    await(releasePlay);
                    events.add("play:first:end");
                });
        FakeJob second = new FakeJob(
                () -> {
                    events.add("synth:second");
                    secondSynthesisStarted.countDown();
                    return CompletableFuture.completedFuture("two");
                },
                clip -> {
                    events.add("play:second:start");
                    events.add("play:second:end");
                });
        Iterator<FakeJob> jobs = List.of(first, second).iterator();

        CompletableFuture<Void> run =
                CompletableFuture.runAsync(() -> SpeechLookahead.play(() -> jobs.hasNext() ? jobs.next() : null));

        assertTrue(playEntered.await(2, TimeUnit.SECONDS), "the first clip started playing");
        assertTrue(
                secondSynthesisStarted.await(2, TimeUnit.SECONDS),
                "the second sentence starts synthesizing while the first clip is still playing");
        assertFalse(run.isDone(), "the first clip has not finished yet");
        releasePlay.countDown();
        run.get(2, TimeUnit.SECONDS);
        assertEquals(
                List.of(
                        "synth:first",
                        "synth:second",
                        "play:first:start",
                        "play:first:end",
                        "play:second:start",
                        "play:second:end"),
                events);
    }

    @Test
    void aFailedPrefetchStillPlaysTheCurrentClipThenFails() {
        List<String> events = Collections.synchronizedList(new ArrayList<>());
        FakeJob first = new FakeJob(
                () -> {
                    events.add("synth:first");
                    return CompletableFuture.completedFuture("one");
                },
                clip -> events.add("play:first"));
        FakeJob second = new FakeJob(
                () -> {
                    events.add("synth:second");
                    throw new IllegalStateException("missing key");
                },
                clip -> events.add("play:second"));
        Iterator<FakeJob> jobs = List.of(first, second).iterator();

        CompletionException failure = assertThrows(
                CompletionException.class, () -> SpeechLookahead.play(() -> jobs.hasNext() ? jobs.next() : null));

        assertTrue(failure.getCause() instanceof IllegalStateException, String.valueOf(failure.getCause()));
        assertEquals(List.of("synth:first", "synth:second", "play:first"), events);
    }

    @Test
    void aPlaybackFailureCancelsThePrefetchedSynthesis() {
        CompletableFuture<String> prefetched = new CompletableFuture<>();
        List<String> events = Collections.synchronizedList(new ArrayList<>());
        FakeJob first = new FakeJob(() -> CompletableFuture.completedFuture("one"), clip -> {
            events.add("play:first");
            throw new IllegalStateException("device failed");
        });
        FakeJob second = new FakeJob(
                () -> {
                    events.add("synth:second");
                    return prefetched;
                },
                clip -> events.add("play:second"));
        Iterator<FakeJob> jobs = List.of(first, second).iterator();

        assertThrows(
                IllegalStateException.class, () -> SpeechLookahead.play(() -> jobs.hasNext() ? jobs.next() : null));

        assertTrue(prefetched.isCancelled(), "the prefetched request is cancelled with the failed playback");
        assertEquals(List.of("synth:second", "play:first"), events);
    }

    @Test
    void aCancelledCurrentSynthesisNeverStartsTheNextOne() {
        CompletableFuture<String> cancelled = new CompletableFuture<>();
        cancelled.cancel(true);
        AtomicInteger polls = new AtomicInteger();
        AtomicInteger secondSyntheses = new AtomicInteger();
        FakeJob first = new FakeJob(() -> cancelled, clip -> {});
        FakeJob second = new FakeJob(
                () -> {
                    secondSyntheses.incrementAndGet();
                    return CompletableFuture.completedFuture("two");
                },
                clip -> {});

        assertThrows(
                CancellationException.class,
                () -> SpeechLookahead.play(() -> {
                    int index = polls.getAndIncrement();
                    return index == 0 ? first : index == 1 ? second : null;
                }));

        assertEquals(1, polls.get(), "the next utterance is not even polled after a cancelled synthesis");
        assertEquals(0, secondSyntheses.get());
    }

    @Test
    void aQueuedSpeakerAndMultiPartReplyKeepPlayingInOrderWithinTheBudget() {
        // Same queue and clip timings as the runtime model: one 9 s speaker clip before a two-part reply.
        SpeechLookahead.Job<String> speaker =
                new FakeJob(() -> CompletableFuture.completedFuture("speaker"), clip -> {});
        SpeechLookahead.Job<String> firstPart =
                new FakeJob(() -> CompletableFuture.completedFuture("part one"), clip -> {});
        SpeechLookahead.Job<String> secondPart =
                new FakeJob(() -> CompletableFuture.completedFuture("part two"), clip -> {});
        List<String> played = Collections.synchronizedList(new ArrayList<>());
        Iterator<SpeechLookahead.Job<String>> jobs =
                List.of(speaker, firstPart, secondPart).iterator();
        SpeechContinuity continuity = new SpeechContinuity();
        long[] now = {0L};
        long[] firstReplyPlay = {-1L};
        Supplier<SpeechLookahead.Job<String>> source = () -> {
            if (!jobs.hasNext()) return null;
            SpeechLookahead.Job<String> next = jobs.next();
            return new SpeechLookahead.Job<>() {
                @Override
                public CompletableFuture<String> synthesize() {
                    return next.synthesize();
                }

                @Override
                public String await(CompletableFuture<String> synthesis) {
                    return next.await(synthesis);
                }

                @Override
                public void play(String clip) {
                    long at = now[0];
                    long group = "speaker".equals(clip) ? -1L : 7L;
                    if (!continuity.mayPlay(group, 0L, at)) return;
                    if (group == 7L) {
                        if (firstReplyPlay[0] < 0) firstReplyPlay[0] = at;
                        continuity.playbackStarted(group, at);
                        now[0] += 4_000_000_000L;
                    } else {
                        now[0] += 9_000_000_000L;
                    }
                    played.add(clip);
                }
            };
        };

        SpeechLookahead.play(source);

        assertEquals(List.of("speaker", "part one", "part two"), played);
        assertEquals(9_000L, firstReplyPlay[0] / 1_000_000L, "first reply play waits behind the speaker clip");
        assertEquals(1, continuity.activeGroups(), "one started multi-part reply group is tracked once");
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(2, TimeUnit.SECONDS)) {
                throw new IllegalStateException("timed out waiting for the test latch");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while playing", e);
        }
    }

    private static final class FakeJob implements SpeechLookahead.Job<String> {
        private final Supplier<CompletableFuture<String>> synthesis;
        private final Consumer<String> playback;

        FakeJob(Supplier<CompletableFuture<String>> synthesis, Consumer<String> playback) {
            this.synthesis = synthesis;
            this.playback = playback;
        }

        @Override
        public CompletableFuture<String> synthesize() {
            return synthesis.get();
        }

        @Override
        public String await(CompletableFuture<String> synthesis) {
            return synthesis.join();
        }

        @Override
        public void play(String clip) {
            playback.accept(clip);
        }
    }
}
