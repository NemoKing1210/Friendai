package dev.friendai.foundation.diagnostics;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A bounded Markdown summary of one log file: what was asked, what was done, every error with its cause chain, the
 * outcome and the counters. The digest is never the source of truth; it is regenerated from the records.
 */
public final class LogDigest {
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC);
    private static final String TRUNCATED = "[truncated]";
    private static final int MAX_CHAIN = 6;

    private LogDigest() {}

    public static String render(LogFileHeader header, List<LogRecord> records, int maxChars) {
        return render(header, records, 0L, false, maxChars);
    }

    public static String render(
            LogFileHeader header, List<LogRecord> records, long dropped, boolean skippedLine, int maxChars) {
        List<LogRecord> ordered = new ArrayList<>(records == null ? List.of() : records);
        ordered.sort(Comparator.comparingLong(LogRecord::timeMillis)
                .thenComparingLong(LogRecord::seq)
                .thenComparing(LogRecord::boot)
                .thenComparing(LogRecord::source));
        Map<String, LogRecord> bySeq = new HashMap<>();
        for (LogRecord record : ordered) {
            bySeq.put(scopeKey(record, record.seq()), record);
        }

        StringBuilder text = new StringBuilder();
        text.append("# Session ")
                .append(STAMP.format(Instant.ofEpochMilli(header.started())))
                .append('\n');
        text.append("owner: ")
                .append(header.owner() == null ? "server" : header.owner())
                .append('\n');
        text.append("name: ").append(header.name()).append('\n');
        text.append("boot: ").append(header.boot()).append('\n');
        if (!header.world().isEmpty())
            text.append("world: ").append(header.world()).append('\n');
        text.append("mod: ").append(header.mod()).append('\n');
        text.append("minecraft: ").append(header.minecraft()).append('\n');
        text.append("level: ").append(header.level()).append('\n');
        text.append("categories: ")
                .append(String.join(", ", header.categories()))
                .append("\n\n");

        appendOverview(text, ordered);

        text.append("## What was asked\n");
        for (LogRecord record : ordered) {
            if (record.kind() == LogKind.USER) {
                line(text, record, 0);
            }
        }
        text.append('\n');

        text.append("## What was done\n");
        for (LogRecord record : ordered) {
            if (record.level() == LogLevel.ERROR || record.kind() == LogKind.USER) continue;
            if (LogEvents.ASSISTANT_DELIVERED.equals(record.event())
                    || LogEvents.TASK_FINISH.equals(record.event())
                    || LogEvents.TASK_CANCEL.equals(record.event())) continue;
            line(text, record, 0);
        }
        text.append('\n');

        text.append("## Errors and chains\n");
        for (LogRecord record : ordered) {
            if (record.level() != LogLevel.ERROR) continue;
            List<LogRecord> chain = chain(record, bySeq);
            LogRecord first = chain.get(0);
            if (first.cause() != 0 && (!bySeq.containsKey(first.cause()) || chain.size() == MAX_CHAIN)) {
                text.append("(root)\n");
            }
            for (int depth = 0; depth < chain.size(); depth++) {
                line(text, chain.get(depth), depth);
            }
        }
        if (ordered.stream().noneMatch(record -> record.level() == LogLevel.ERROR)) {
            text.append("- none\n");
        }
        text.append('\n');

        text.append("## Outcome\n");
        boolean anyOutcome = false;
        for (LogRecord record : ordered) {
            if (LogEvents.ASSISTANT_DELIVERED.equals(record.event())) {
                text.append("- delivered: ").append(record.message()).append('\n');
                anyOutcome = true;
            } else if (LogEvents.TASK_FINISH.equals(record.event()) || LogEvents.TASK_CANCEL.equals(record.event())) {
                text.append("- ")
                        .append(record.event())
                        .append(": ")
                        .append(record.message())
                        .append('\n');
                anyOutcome = true;
            }
        }
        if (!anyOutcome) text.append("- none\n");
        text.append('\n');

        long errors = ordered.stream()
                .filter(record -> record.level() == LogLevel.ERROR)
                .count();
        long warnings = ordered.stream()
                .filter(record -> record.level() == LogLevel.WARN)
                .count();
        text.append("## Counters\n");
        text.append("records: ").append(ordered.size()).append('\n');
        text.append("errors: ").append(errors).append('\n');
        text.append("warnings: ").append(warnings).append('\n');
        text.append("dropped: ").append(dropped).append('\n');
        text.append("skipped lines: ").append(skippedLine ? 1 : 0).append('\n');

        return bound(text.toString(), maxChars);
    }

    /**
     * The compact session overview: which bodies appeared, what verified work succeeded, the most repeated typed
     * blockers and any activation that never reached a terminal. It summarizes the same records the detailed sections
     * below carry, so a multi-companion session can be triaged before reading every line.
     */
    private static void appendOverview(StringBuilder text, List<LogRecord> ordered) {
        text.append("## Overview\n");
        Map<UUID, int[]> bodies = new HashMap<>();
        int successes = 0;
        int failures = 0;
        Map<String, int[]> blockers = new HashMap<>();
        Map<String, String> blockerText = new HashMap<>();
        Map<String, Long> started = new java.util.LinkedHashMap<>();
        Map<String, String> startedTool = new HashMap<>();
        java.util.Set<String> finished = new java.util.HashSet<>();
        for (LogRecord record : ordered) {
            if (record.companion() != null) {
                int[] row = bodies.computeIfAbsent(record.companion(), ignored -> new int[2]);
                row[0]++;
                row[1] = (int) Math.max(row[1], record.seq());
            }
            if (LogEvents.TASK_FINISH.equals(record.event())) {
                boolean ok = "INFO".equals(record.level().name())
                        || "success".equalsIgnoreCase(record.data().getOrDefault("status", ""));
                if (ok) successes++;
                else failures++;
            }
            if (record.level() == LogLevel.WARN || record.level() == LogLevel.ERROR) {
                String key = dev.friendai.agent.autonomy.ShiftBlocker.key(record.message());
                if (!key.isEmpty()) {
                    int[] row = blockers.computeIfAbsent(key, ignored -> new int[2]);
                    row[0] = (int) Math.min(Integer.MAX_VALUE, row[0] + 1L);
                    row[1] = (int) Math.max(row[1], record.seq());
                    blockerText.put(key, record.message());
                }
            }
            String execution = record.data().get("execution");
            String scope = record.boot() + "|" + (execution == null || execution.isBlank() ? "seq" : execution);
            if (LogEvents.TASK_START.equals(record.event())) {
                started.putIfAbsent(scope, record.seq());
                startedTool.putIfAbsent(scope, record.toolCall());
            } else if (LogEvents.TASK_FINISH.equals(record.event())
                    || LogEvents.TASK_CANCEL.equals(record.event())
                    || LogEvents.TASK_REJECT.equals(record.event())) {
                finished.add(scope);
            }
        }
        text.append("- companions: ").append(bodies.size()).append("\n");
        for (Map.Entry<UUID, int[]> row : bodies.entrySet()) {
            text.append("  - ")
                    .append(row.getKey())
                    .append(": records=")
                    .append(row.getValue()[0])
                    .append(", lastSeq=")
                    .append(row.getValue()[1])
                    .append('\n');
        }
        text.append("- verified task successes: ").append(successes).append("\n");
        text.append("- failed task terminals: ").append(failures).append("\n");
        List<Map.Entry<String, int[]>> repeated = new ArrayList<>();
        for (Map.Entry<String, int[]> entry : blockers.entrySet()) {
            if (entry.getValue()[0] >= 2) repeated.add(entry);
        }
        repeated.sort((left, right) -> {
            int byCount = Integer.compare(right.getValue()[0], left.getValue()[0]);
            return byCount != 0 ? byCount : Integer.compare(right.getValue()[1], left.getValue()[1]);
        });
        text.append("- repeated blockers: ").append(repeated.size()).append("\n");
        for (int i = 0; i < Math.min(8, repeated.size()); i++) {
            var entry = repeated.get(i);
            text.append("  - ")
                    .append(entry.getValue()[0])
                    .append("× ")
                    .append(truncate(blockerText.getOrDefault(entry.getKey(), entry.getKey()), 120))
                    .append(" (last seq ")
                    .append(entry.getValue()[1])
                    .append(")\n");
        }
        int open = 0;
        for (Map.Entry<String, Long> entry : started.entrySet()) {
            if (finished.contains(entry.getKey())) continue;
            open++;
            if (open <= 8) {
                text.append("  - unfinished task ")
                        .append(startedTool.getOrDefault(entry.getKey(), "?"))
                        .append(" at seq ")
                        .append(entry.getValue())
                        .append('\n');
            }
        }
        text.append("- unfinished activations: ").append(open).append("\n\n");
    }

    private static String truncate(String text, int max) {
        String value = text == null ? "" : text.replaceAll("[\\r\\n]+", " ").strip();
        return value.length() <= max ? value : value.substring(0, max - 1) + "…";
    }

    private static List<LogRecord> chain(LogRecord error, Map<String, LogRecord> bySeq) {
        List<LogRecord> chain = new ArrayList<>();
        LogRecord cursor = error;
        while (cursor != null && chain.size() < MAX_CHAIN) {
            chain.add(0, cursor);
            long cause = cursor.cause();
            if (cause == 0 || cause == cursor.seq()) break;
            cursor = bySeq.get(scopeKey(cursor, cause));
        }
        return chain;
    }

    private static String scopeKey(LogRecord record, long seq) {
        return record.boot() + "|" + record.source() + "|" + seq;
    }

    private static void line(StringBuilder text, LogRecord record, int depth) {
        text.append("  ".repeat(Math.max(0, depth)))
                .append("- [")
                .append(record.seq())
                .append("] ")
                .append(record.category().token())
                .append('/')
                .append(record.event())
                .append(": ")
                .append(record.message());
        if (record.durationMs() >= 0) {
            text.append(" (").append(record.durationMs()).append(" ms)");
        }
        text.append('\n');
    }

    private static String bound(String text, int maxChars) {
        if (maxChars <= 0 || text.length() <= maxChars) return text;
        if (maxChars <= TRUNCATED.length()) return TRUNCATED.substring(0, maxChars);
        return text.substring(0, maxChars - TRUNCATED.length()) + TRUNCATED;
    }
}
