package dev.friendai.agent.llm.stream;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Ordered speech delivery for streamed replies. Each stream id is independent: concurrent streams from different
 * companions buffer, deliver and complete separately, and each stream remembers the session identity it opened with
 * so an id reused by a newer request starts fresh. A sentence is spoken only once and only after every earlier
 * sentence of its stream. Out-of-order sentences are buffered up to a bound; a gap beyond the bound and a duplicate
 * are rejected. Invalidation (stop, disconnect) drops every buffered sentence and rejects later offers until the
 * buffer is activated again.
 */
public final class SpeechStreamBuffer {
    public static final int MAX_STREAMS = 16;
    public static final int MAX_PENDING = 32;
    /** Matches the speech protocol view's text bound: one frame carries at most this many characters. */
    public static final int MAX_TEXT = 2_000;

    public enum Status {
        DELIVERED,
        BUFFERED,
        DUPLICATE,
        STALE_SESSION,
        UNKNOWN_STREAM
    }

    public record Sentence(long streamId, long sessionId, long sequence, String text, boolean last) {
        public Sentence {
            if (streamId < 1 || sessionId < 1 || sequence < 0) throw new IllegalArgumentException("identity");
            text = text == null ? "" : text;
            if (text.length() > MAX_TEXT) throw new IllegalArgumentException("text");
        }
    }

    public record Result(Status status, List<Sentence> ready, boolean incomplete) {
        public Result {
            ready = List.copyOf(ready);
        }
    }

    private static final class Stream {
        final long sessionId;
        long next = 0;
        final Map<Long, Sentence> pending = new HashMap<>();
        boolean complete;
        long lastSequence = -1;

        Stream(long sessionId) {
            this.sessionId = sessionId;
        }
    }

    private final Map<Long, Stream> streams = new LinkedHashMap<>();
    private boolean active;

    /** Opens the buffer for a new client session; any buffered stream from before is gone. */
    public void activate() {
        active = true;
        streams.clear();
    }

    public boolean isOpen() {
        return active;
    }

    /** Rejects every later sentence until the next activation and drops buffered text. */
    public void invalidate() {
        active = false;
        streams.clear();
    }

    /** Accepts one sentence, releasing as many ordered sentences as the buffer now allows. */
    public Result offer(Sentence sentence) {
        if (sentence == null) return new Result(Status.DUPLICATE, List.of(), false);
        if (!active) {
            return new Result(Status.STALE_SESSION, List.of(), false);
        }
        Stream stream = streams.get(sentence.streamId());
        if (stream != null && stream.sessionId != sentence.sessionId()) {
            // An id reused by a newer request does not continue the older stream's state.
            stream = null;
        }
        if (stream == null) {
            if (!makeRoom()) {
                return new Result(Status.UNKNOWN_STREAM, List.of(), false);
            }
            stream = new Stream(sentence.sessionId());
            streams.put(sentence.streamId(), stream);
        }
        if (stream.complete || sentence.sequence() <= stream.lastSequence) {
            return new Result(Status.DUPLICATE, List.of(), streamIncomplete(stream));
        }
        if (sentence.sequence() > stream.next + MAX_PENDING) {
            return new Result(Status.UNKNOWN_STREAM, List.of(), streamIncomplete(stream));
        }
        stream.pending.putIfAbsent(sentence.sequence(), sentence);
        List<Sentence> ready = new ArrayList<>();
        while (true) {
            Sentence next = stream.pending.remove(stream.next);
            if (next == null) break;
            ready.add(next);
            stream.lastSequence = stream.next;
            stream.next++;
            if (next.last()) stream.complete = true;
        }
        if (stream.complete) stream.pending.clear();
        return new Result(ready.isEmpty() ? Status.BUFFERED : Status.DELIVERED, ready, streamIncomplete(stream));
    }

    /**
     * Cuts off every stream that has not delivered its final sentence without closing the buffer: stopped playback
     * drops the buffered sentences, the cancelled stream refuses its late ones, and the next reply opens as a fresh
     * stream. A disconnect, which ends the session itself, uses {@link #invalidate()} instead.
     */
    public void cancelOpenStreams() {
        for (Stream stream : streams.values()) {
            if (stream.complete) continue;
            stream.complete = true;
            stream.pending.clear();
        }
    }

    /** True when any opened stream has not yet delivered its final sentence. */
    public boolean hasIncomplete() {
        for (Stream stream : streams.values()) {
            if (streamIncomplete(stream)) return true;
        }
        return false;
    }

    /** True when a stream was opened but its final sentence has not been delivered. */
    public boolean incomplete(long streamId) {
        Stream stream = streams.get(streamId);
        return stream != null && streamIncomplete(stream);
    }

    public boolean known(long streamId) {
        return streams.containsKey(streamId);
    }

    public Optional<Long> nextSequence(long streamId) {
        Stream stream = streams.get(streamId);
        return stream == null ? Optional.empty() : Optional.of(stream.next);
    }

    public int buffered(long streamId) {
        Stream stream = streams.get(streamId);
        return stream == null ? 0 : stream.pending.size();
    }

    private boolean makeRoom() {
        while (streams.size() >= MAX_STREAMS) {
            if (!evictCompleted()) return false;
        }
        return true;
    }

    private boolean evictCompleted() {
        Iterator<Map.Entry<Long, Stream>> iterator = streams.entrySet().iterator();
        while (iterator.hasNext()) {
            if (iterator.next().getValue().complete) {
                iterator.remove();
                return true;
            }
        }
        return false;
    }

    private static boolean streamIncomplete(Stream stream) {
        return !stream.complete;
    }
}
