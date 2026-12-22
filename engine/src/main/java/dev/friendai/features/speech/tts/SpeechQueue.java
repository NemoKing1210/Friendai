package dev.friendai.features.speech.tts;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Predicate;

/**
 * A bounded utterance queue: urgent entries (owner-directed replies) are served before ordinary ones, each class stays
 * FIFO, and the oldest waiting ordinary entry is evicted when full. An eviction is returned so the caller can report
 * the dropped line instead of losing it silently.
 */
public final class SpeechQueue<T> {
    public static final int CAPACITY = 8;

    private final Deque<T> urgent = new ArrayDeque<>();
    private final Deque<T> ordinary = new ArrayDeque<>();

    public void add(T item) {
        offer(item, false);
    }

    /** Adds an entry and returns the entry evicted for capacity, or null when there was room. */
    public T offer(T item, boolean urgentPriority) {
        T evicted = null;
        if (size() >= CAPACITY) {
            evicted = ordinary.isEmpty() ? urgent.pollFirst() : ordinary.pollFirst();
        }
        (urgentPriority ? urgent : ordinary).addLast(item);
        return evicted;
    }

    public T poll() {
        return urgent.isEmpty() ? ordinary.pollFirst() : urgent.pollFirst();
    }

    public void clear() {
        urgent.clear();
        ordinary.clear();
    }

    /** Removes and returns entries matching the predicate, in service order. */
    public List<T> removeIf(Predicate<T> test) {
        List<T> removed = new ArrayList<>();
        removeFrom(urgent, test, removed);
        removeFrom(ordinary, test, removed);
        return removed;
    }

    private static <T> void removeFrom(Deque<T> queue, Predicate<T> test, List<T> removed) {
        queue.removeIf(item -> {
            if (!test.test(item)) {
                return false;
            }
            removed.add(item);
            return true;
        });
    }

    /** Removes and returns every waiting item in service order, so a caller can report why they were dropped. */
    public List<T> drain() {
        List<T> drained = new ArrayList<>(urgent.size() + ordinary.size());
        drained.addAll(urgent);
        drained.addAll(ordinary);
        urgent.clear();
        ordinary.clear();
        return drained;
    }

    public int size() {
        return urgent.size() + ordinary.size();
    }
}
