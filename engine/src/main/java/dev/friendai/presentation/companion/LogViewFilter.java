package dev.friendai.presentation.companion;

import dev.friendai.foundation.diagnostics.LogKind;
import java.util.Set;

/** Bounded client-side filter over the received log rows; an empty field means no restriction. */
public record LogViewFilter(
        Set<LogKind> kinds,
        String companion,
        String severity,
        String event,
        String query,
        long fromMillis,
        long toMillis) {
    public LogViewFilter {
        kinds = kinds == null ? Set.of() : Set.copyOf(kinds);
        companion = companion == null ? "" : companion;
        severity = severity == null ? "" : severity;
        event = event == null ? "" : event;
        query = query == null ? "" : query;
    }

    public static LogViewFilter all() {
        return new LogViewFilter(Set.of(LogKind.values()), "", "", "", "", 0L, Long.MAX_VALUE);
    }

    /** True when the metadata exists but predates this entry (an older client or an older server). */
    public boolean hasNoMetadata() {
        return companion.isEmpty() && severity.isEmpty() && event.isEmpty();
    }
}
