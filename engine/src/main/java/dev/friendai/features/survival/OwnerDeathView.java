package dev.friendai.features.survival;

import java.util.ArrayList;
import java.util.List;

/**
 * Owner-only recovery view of the recent death places. Rows are newest first and carry only bounded, sanitized text
 * from {@link OwnerDeathLog}; the client renders this synced view, never server-only state.
 */
public record OwnerDeathView(List<Row> entries) {
    public record Row(
            int index, String dimension, int x, int y, int z, String cause, List<String> drops, long atMillis) {
        public Row {
            if (index < 1) throw new IllegalArgumentException("index starts at 1");
            dimension = dimension == null ? "" : dimension;
            cause = cause == null ? "" : cause;
            drops = drops == null ? List.of() : List.copyOf(drops);
        }

        /** One compact, already-sanitized line for the recovery list. */
        public String describe() {
            String where = x + " " + y + " " + z + " in " + dimension;
            return (cause.isEmpty() ? where : where + ", " + cause)
                    + (drops.isEmpty() ? "" : ", dropped " + String.join(", ", drops));
        }
    }

    public OwnerDeathView {
        entries = entries == null ? List.of() : List.copyOf(entries);
    }

    /** Builds the bounded newest-first view from stored entries. */
    public static OwnerDeathView from(List<OwnerDeathLog.Entry> stored) {
        if (stored == null || stored.isEmpty()) return new OwnerDeathView(List.of());
        int size = Math.min(stored.size(), OwnerDeathLog.MAX_ENTRIES);
        List<Row> rows = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            OwnerDeathLog.Entry entry = stored.get(stored.size() - 1 - i);
            rows.add(new Row(
                    i + 1,
                    entry.dimension(),
                    entry.x(),
                    entry.y(),
                    entry.z(),
                    entry.cause(),
                    entry.drops(),
                    entry.atMillis()));
        }
        return new OwnerDeathView(rows);
    }

    /** The newest entry's describe text, or empty when nothing is remembered. */
    public String summary() {
        if (entries.isEmpty()) return "No death places are remembered for you.";
        List<String> lines = new ArrayList<>(entries.size());
        for (Row row : entries) lines.add("#" + row.index() + " " + row.describe());
        return String.join("\n", lines);
    }
}
