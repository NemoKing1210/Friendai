package dev.friendai.features.memory.transcript;

/**
 * Hard bounds for one owner's transcript file. Entries are pruned by age and count when they are written and
 * again when they are read, so a lowered config never leaves an oversized file unreadable.
 */
public record TranscriptLimits(int maxEntries, int maxTextChars, long retentionMillis, long maxFileBytes) {
    public static final TranscriptLimits DEFAULTS =
            new TranscriptLimits(200, 400, 7L * 24 * 60 * 60 * 1000, 2L * 1024 * 1024);

    public TranscriptLimits {
        if (maxEntries < 1) {
            throw new IllegalArgumentException("maxEntries must be positive");
        }
        if (maxTextChars < 1) {
            throw new IllegalArgumentException("maxTextChars must be positive");
        }
        if (retentionMillis < 0) {
            throw new IllegalArgumentException("retention must not be negative");
        }
        if (maxFileBytes < 1) {
            throw new IllegalArgumentException("maxFileBytes must be positive");
        }
    }

    /** Worst-case JSON-escaped UTF-8 bytes one stored character can take (control character becomes \\uXXXX). */
    public static final int WORST_CHAR_BYTES = 6;

    /** Bytes of per-entry framing: ids, timestamps, UUID, names, speaker, audience and companion fields. */
    public static final int ENTRY_FRAMING_BYTES = 768;

    /**
     * Builds the bounds from the config values. The file cap is derived from the worst-case JSON-escaped UTF-8
     * width of the configured entry and summary maxima, so a book at the validated limits always fits; the floor
     * keeps a lowered cap from emptying an existing file.
     */
    public static TranscriptLimits fromConfig(int maxEntries, int maxTextChars, int retentionDays) {
        int entries = Math.max(1, maxEntries);
        int chars = Math.max(1, maxTextChars);
        int summaryChars = new TranscriptLimits(entries, chars, 0, 1).maxSummaryChars();
        long entryBytes = (long) entries * ((long) chars * WORST_CHAR_BYTES + ENTRY_FRAMING_BYTES);
        long summaryBytes = (long) TranscriptBook.MAX_SUMMARIES * ((long) summaryChars * WORST_CHAR_BYTES + 256);
        long derived = entryBytes + summaryBytes + 1_024;
        long bytes = Math.max(2L * 1024 * 1024, derived);
        return new TranscriptLimits(entries, chars, Math.max(0, retentionDays) * 24L * 60 * 60 * 1000, bytes);
    }

    /**
     * The oldest timestamp a transcript line may carry at {@code now}: the one age rule behind the book, the
     * {@code recent_chat} window, the memory panel and diagnostics.
     */
    public long cutoff(long now) {
        return retentionMillis > 0 ? now - retentionMillis : Long.MIN_VALUE;
    }

    /** Longest stored rolling summary text for these limits, bounded independently of a single transcript line. */
    public int maxSummaryChars() {
        return Math.min(2_000, Math.max(200, maxTextChars() * 2));
    }
}
