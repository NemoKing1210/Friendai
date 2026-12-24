package dev.friendai.features.speech.tts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SpeechQueueTest {
    @Test
    void keepsTheNewestEightInOrder() {
        SpeechQueue<String> queue = new SpeechQueue<>();
        for (int i = 0; i < 10; i++) {
            queue.add("u" + i);
        }
        assertEquals(8, queue.size());
        for (int i = 2; i < 10; i++) {
            assertEquals("u" + i, queue.poll());
        }
    }

    @Test
    void clearEmptiesTheQueue() {
        SpeechQueue<String> queue = new SpeechQueue<>();
        queue.add("one");
        queue.add("two");
        queue.clear();
        assertEquals(0, queue.size());
        assertNull(queue.poll());
    }

    @Test
    void pollOnEmptyReturnsNull() {
        assertNull(new SpeechQueue<String>().poll());
    }

    @Test
    void keepsEntriesOfDifferentPlansInOrder() {
        SpeechQueue<String> queue = new SpeechQueue<>();
        queue.add("first");
        queue.add("second");
        assertEquals("first", queue.poll());
        assertEquals("second", queue.poll());
    }

    @Test
    void priorityEntriesAreServedFirstAndKeepTheirOwnOrder() {
        SpeechQueue<String> queue = new SpeechQueue<>();
        queue.offer("guest one", false);
        queue.offer("guest two", false);
        queue.offer("owner one", true);
        queue.offer("owner two", true);
        assertEquals("owner one", queue.poll());
        assertEquals("owner two", queue.poll());
        assertEquals("guest one", queue.poll());
        assertEquals("guest two", queue.poll());
    }

    @Test
    void offerReturnsTheEvictedEntryAndFullQueueDropsWaitingGuestFirst() {
        SpeechQueue<String> queue = new SpeechQueue<>();
        queue.offer("owner", true);
        for (int i = 0; i < SpeechQueue.CAPACITY - 1; i++) {
            assertNull(queue.offer("guest" + i, false));
        }
        assertEquals("guest0", queue.offer("guest-last", false), "oldest waiting guest line is evicted");
        assertEquals(SpeechQueue.CAPACITY, queue.size());
        assertEquals("owner", queue.poll(), "the urgent line survived guest eviction");
        assertEquals("guest1", queue.poll());
    }

    @Test
    void removeIfReturnsRemovedEntriesInQueueOrder() {
        SpeechQueue<String> queue = new SpeechQueue<>();
        queue.offer("owner:a", true);
        queue.offer("guest:a", false);
        queue.offer("owner:b", true);
        assertEquals(java.util.List.of("owner:a", "owner:b"), queue.removeIf(item -> item.startsWith("owner:")));
        assertEquals(1, queue.size());
        assertEquals("guest:a", queue.poll());
        assertNull(queue.poll());
    }

    private record Played(long group, long startNanos, long endNanos) {}

    /** Runs one deterministic queue/clip timeline and returns lost continuations and the first-play delay. */
    private static long[] timeline(boolean continuityPolicy) {
        SpeechQueue<Long> queue = new SpeechQueue<>();
        queue.offer(-1L, false);
        queue.offer(7L, false);
        queue.offer(7L, false);
        SpeechContinuity continuity = new SpeechContinuity();
        long now = 0L;
        long queuedAt = 0L;
        long firstReplyPlay = -1L;
        int lost = 0;
        while (true) {
            Long group = queue.poll();
            if (group == null) break;
            boolean allowed = continuityPolicy
                    ? continuity.mayPlay(group, queuedAt, now)
                    : now - queuedAt <= SpeechContinuity.STALE_AFTER_NANOS;
            if (!allowed) {
                lost++;
                continue;
            }
            if (group == 7L) {
                if (firstReplyPlay < 0) firstReplyPlay = now;
                continuity.playbackStarted(group, now);
                now += 4_000_000_000L; // 4 s continuation clip
            } else {
                now += 9_000_000_000L; // 9 s preceding speaker clip
            }
        }
        return new long[] {lost, firstReplyPlay / 1_000_000L};
    }

    @Test
    void aStartedReplyKeepsItsContinuationsWithoutChangingFirstPlayDelay() {
        long[] oldPolicy = timeline(false);
        long[] newPolicy = timeline(true);
        assertEquals(1, oldPolicy[0], "the old age cutoff lost the second continuation chunk");
        assertEquals(0, newPolicy[0], "a started reply keeps its own continuation chunks together");
        assertEquals(
                oldPolicy[1], newPolicy[1], "the first-play delay is identical under the same queue and clip timings");
        assertEquals(9_000L, newPolicy[1], "the reply waited behind the 9 s speaker clip");
    }

    @Test
    void aStartedReplyIsBoundedByItsFinitePlaybackBudget() {
        SpeechContinuity continuity = new SpeechContinuity();
        continuity.playbackStarted(9L, 0L);
        assertTrue(
                continuity.mayPlay(9L, 0L, SpeechContinuity.MAX_REPLY_BUDGET_NANOS),
                "the last tick inside the finite budget keeps the continuation");
        assertFalse(
                continuity.mayPlay(9L, 0L, SpeechContinuity.MAX_REPLY_BUDGET_NANOS + 1L),
                "past the finite playback budget the continuation is stale again");
        assertEquals(0, continuity.activeGroups(), "the expired group is forgotten");
    }

    @Test
    void replacementAndSessionChangeDropStartedReplyProtection() {
        SpeechContinuity continuity = new SpeechContinuity();
        continuity.playbackStarted(5L, 0L);
        continuity.forget(5L);
        assertFalse(
                continuity.mayPlay(5L, 0L, 13_000_000_000L),
                "a superseded reply group is not kept alive by its old start");
        continuity.playbackStarted(6L, 0L);
        continuity.clear();
        assertFalse(
                continuity.mayPlay(6L, 0L, 13_000_000_000L),
                "a session change or disconnect clears started reply groups");
    }

    @Test
    void drainReturnsPriorityEntriesBeforeWaitingGuests() {
        SpeechQueue<String> queue = new SpeechQueue<>();
        queue.offer("guest", false);
        queue.offer("owner", true);
        assertEquals(java.util.List.of("owner", "guest"), queue.drain());
        assertEquals(0, queue.size());
    }
}
