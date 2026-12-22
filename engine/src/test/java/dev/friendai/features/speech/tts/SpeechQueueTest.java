package dev.friendai.features.speech.tts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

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

    @Test
    void drainReturnsPriorityEntriesBeforeWaitingGuests() {
        SpeechQueue<String> queue = new SpeechQueue<>();
        queue.offer("guest", false);
        queue.offer("owner", true);
        assertEquals(java.util.List.of("owner", "guest"), queue.drain());
        assertEquals(0, queue.size());
    }
}
