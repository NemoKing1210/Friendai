package dev.friendai.features.speech.tts;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Whether a queued speech chunk may still play at its turn.
 *
 * <p>An unstarted reply keeps the stale cutoff: a chunk that waited longer than {@link #STALE_AFTER_NANOS} is dropped
 * instead of being spoken long after its turn. Once a reply has started playing, its remaining sentences are kept
 * together until the finite {@link #MAX_REPLY_BUDGET_NANOS} playback budget runs out, so a busy exchange does not
 * silence the middle of a sentence stream while the first words already reached the player. The state is bounded to
 * {@link #MAX_STARTED_REPLIES} groups and is cleared on a stop, session change or disconnect. Pure and thread-safe.
 */
public final class SpeechContinuity {
    /** The longest an unstarted queued chunk may wait before it is stale. */
    public static final long STALE_AFTER_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(10);

    /** The finite time a started reply may keep playing its continuation chunks. */
    public static final long MAX_REPLY_BUDGET_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(60);

    /** How many started reply groups are remembered before the oldest one is forgotten. */
    public static final int MAX_STARTED_REPLIES = 8;

    private final Map<Long, Long> startedAt = new LinkedHashMap<>();

    /** Records that a chunk of this reply group actually started playing at {@code nowNanos}. */
    public synchronized void playbackStarted(long replyGroup, long nowNanos) {
        if (replyGroup == 0L) {
            return;
        }
        if (!startedAt.containsKey(replyGroup)) {
            startedAt.put(replyGroup, nowNanos);
            while (startedAt.size() > MAX_STARTED_REPLIES) {
                var eldest = startedAt.keySet().iterator();
                eldest.next();
                eldest.remove();
            }
        }
    }

    /**
     * Whether a chunk with this reply group and enqueue time may play at {@code nowNanos}. A continuation of a
     * started reply is allowed while its finite playback budget remains; every other chunk keeps the stale cutoff.
     */
    public synchronized boolean mayPlay(long replyGroup, long queuedNanos, long nowNanos) {
        Long started = replyGroup == 0L ? null : startedAt.get(replyGroup);
        if (started != null) {
            if (nowNanos - started <= MAX_REPLY_BUDGET_NANOS) {
                return true;
            }
            startedAt.remove(replyGroup);
            return false;
        }
        return nowNanos - queuedNanos <= STALE_AFTER_NANOS;
    }

    /** Forgets a superseded or replaced reply group, so its old continuation loses the started-reply protection. */
    public synchronized void forget(long replyGroup) {
        if (replyGroup != 0L) {
            startedAt.remove(replyGroup);
        }
    }

    /** Drops every started reply reference on stop, session change or disconnect. */
    public synchronized void clear() {
        startedAt.clear();
    }

    /** How many started reply groups are currently remembered; for diagnostics and tests. */
    public synchronized int activeGroups() {
        return startedAt.size();
    }
}
