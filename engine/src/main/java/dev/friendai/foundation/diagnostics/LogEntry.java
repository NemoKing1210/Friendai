package dev.friendai.foundation.diagnostics;

/**
 * One row of the companion menu log. The four historical fields stay first so an older wire payload or saved entry
 * decodes unchanged; the optional metadata carries the bounded event, severity, body, plan/task and parent sequence
 * the forensic view filters and expands. Unknown or absent values are exposed as empty strings or zero.
 */
public record LogEntry(
        long id,
        long timeMillis,
        LogKind kind,
        String text,
        String event,
        String severity,
        String companion,
        long sourceSeq,
        long causeSeq,
        long plan,
        long task) {
    public LogEntry(long id, long timeMillis, LogKind kind, String text) {
        this(id, timeMillis, kind, text, "", "", "", 0L, 0L, 0L, 0L);
    }

    public LogEntry {
        text = text == null ? "" : text;
        event = event == null ? "" : event;
        severity = severity == null ? "" : severity;
        companion = companion == null ? "" : companion;
    }

    @Override
    public String event() {
        return event == null ? "" : event;
    }

    @Override
    public String severity() {
        return severity == null ? "" : severity;
    }

    @Override
    public String companion() {
        return companion == null ? "" : companion;
    }

    /** True when this entry names a parent sequence that the visible log does not contain. */
    public boolean hasParent() {
        return causeSeq > 0L;
    }
}
