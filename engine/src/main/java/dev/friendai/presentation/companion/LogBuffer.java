package dev.friendai.presentation.companion;

import dev.friendai.foundation.diagnostics.LogEntry;
import dev.friendai.foundation.diagnostics.LogKind;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Client-side accumulation of log entries received in snapshots. */
public final class LogBuffer {
    private final int capacity;
    private final Deque<LogEntry> entries = new ArrayDeque<>();
    private long lastId;

    public LogBuffer(int capacity) {
        this.capacity = capacity;
    }

    public synchronized void append(List<LogEntry> incoming) {
        for (LogEntry e : incoming) {
            if (e.id() <= lastId) {
                continue;
            }
            lastId = e.id();
            entries.addLast(e);
            while (entries.size() > capacity) {
                entries.removeFirst();
            }
        }
    }

    public synchronized List<LogEntry> view(Set<LogKind> kinds) {
        return view(new LogViewFilter(kinds, "", "", "", "", 0L, Long.MAX_VALUE));
    }

    /** One bounded view over kinds, body, severity, event, text search and time window. */
    public synchronized List<LogEntry> view(LogViewFilter filter) {
        LogViewFilter active = filter == null ? LogViewFilter.all() : filter;
        String needle = active.query().strip().toLowerCase(java.util.Locale.ROOT);
        List<LogEntry> result = new ArrayList<>();
        for (LogEntry e : entries) {
            if (!active.kinds().contains(e.kind())) continue;
            if (!active.companion().isEmpty() && !active.companion().equals(e.companion())) continue;
            if (!active.severity().isEmpty() && !active.severity().equalsIgnoreCase(e.severity())) continue;
            if (!active.event().isEmpty() && !active.event().equals(e.event())) continue;
            if (active.fromMillis() > 0L && e.timeMillis() < active.fromMillis()) continue;
            if (active.toMillis() < Long.MAX_VALUE && e.timeMillis() > active.toMillis()) continue;
            if (!needle.isEmpty()) {
                String haystack = (e.text() + " " + e.event() + " " + e.severity() + " " + e.companion())
                        .toLowerCase(java.util.Locale.ROOT);
                if (!haystack.contains(needle)) continue;
            }
            result.add(e);
        }
        return result;
    }

    /** Distinct companion identifiers present in the visible kinds, in first-seen order. */
    public synchronized List<String> companions(Set<LogKind> kinds) {
        LinkedHashSet<String> found = new LinkedHashSet<>();
        for (LogEntry e : entries) {
            if (kinds.contains(e.kind()) && !e.companion().isEmpty()) found.add(e.companion());
        }
        return new ArrayList<>(found);
    }

    /** Distinct event names present in the visible kinds, in first-seen order. */
    public synchronized List<String> events(Set<LogKind> kinds) {
        LinkedHashSet<String> found = new LinkedHashSet<>();
        for (LogEntry e : entries) {
            if (kinds.contains(e.kind()) && !e.event().isEmpty()) found.add(e.event());
        }
        return new ArrayList<>(found);
    }

    /** Looks up the parent row of a selected entry by its source sequence; empty when the parent is not buffered. */
    public synchronized java.util.Optional<LogEntry> parentOf(LogEntry entry) {
        if (entry == null || entry.causeSeq() <= 0L) return java.util.Optional.empty();
        for (LogEntry e : entries) {
            if (e.sourceSeq() == entry.causeSeq()) return java.util.Optional.of(e);
        }
        return java.util.Optional.empty();
    }

    /** The newest id appended so far; a view is unchanged while this does not move. */
    public synchronized long lastId() {
        return lastId;
    }

    public synchronized void clear() {
        entries.clear();
        lastId = 0;
    }
}
