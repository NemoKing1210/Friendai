package dev.friendai.foundation.diagnostics;

import java.util.List;

/**
 * What one bounded scan of a log file produced, together with the file's own boot/source identity so callers can
 * order records and resolve causes without confusing equal sequence numbers from different boots.
 */
public record LogScanResult(
        List<LogRecord> records,
        boolean truncated,
        boolean skippedLine,
        long oldestSeq,
        long newestSeq,
        String boot,
        String source,
        boolean headerPresent,
        long startedMillis) {
    /** The historical shape for callers that only need records and counters. */
    public LogScanResult(
            List<LogRecord> records, boolean truncated, boolean skippedLine, long oldestSeq, long newestSeq) {
        this(records, truncated, skippedLine, oldestSeq, newestSeq, "", "", false, 0L);
    }

    public LogScanResult {
        records = records == null ? List.of() : List.copyOf(records);
        boot = boot == null ? "" : boot;
        source = source == null ? "" : source;
    }

    public static LogScanResult empty() {
        return new LogScanResult(List.of(), false, false, 0L, 0L, "", "", false, 0L);
    }
}
