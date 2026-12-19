package dev.friendai.agent.turn;

import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.foundation.diagnostics.LogFilter;
import dev.friendai.foundation.diagnostics.LogNames;
import dev.friendai.foundation.diagnostics.LogRecord;
import dev.friendai.foundation.diagnostics.LogScan;
import dev.friendai.foundation.diagnostics.LogScanResult;
import dev.friendai.foundation.diagnostics.ScanLimits;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * The logic behind {@code logs_search}: an owner-only, redacted, bounded window over the durable JSONL files of the
 * owner and the two most recent UTC days. The result carries sequence ids, boot/source identity and a continuation.
 */
public final class LogSearch {
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);
    private static final long DAY_MILLIS = 86_400_000L;
    /** Bounded newest matches read from one file before the merged search pages globally. */
    private static final int FILE_MATCH_BUDGET = 5_000;

    private LogSearch() {}

    private record Located(LogRecord record, String boot, String source, long fileStarted, int fileOrder) {}

    public static String request(
            Caller caller,
            UUID owner,
            Path ownerLogRoot,
            LogFilter filter,
            long before,
            int limit,
            boolean newestFirst,
            int maxChars,
            UnaryOperator<String> redactor,
            long nowMillis) {
        return request(
                caller, owner, ownerLogRoot, filter, before, "", limit, newestFirst, maxChars, redactor, nowMillis);
    }

    /**
     * The same search with an optional boot-qualified legacy cursor. {@code beforeBoot} empty keeps the historical
     * unambiguous {@code before} behavior; a boot token narrows a continuation when two boots reused sequence ids.
     */
    public static String request(
            Caller caller,
            UUID owner,
            Path ownerLogRoot,
            LogFilter filter,
            long before,
            String beforeBoot,
            int limit,
            boolean newestFirst,
            int maxChars,
            UnaryOperator<String> redactor,
            long nowMillis) {
        if (owner == null) {
            throw new IllegalArgumentException("The companion has no owner to read logs for.");
        }
        if (caller == null || caller.access() != AccessLevel.OWNER || !owner.equals(caller.uuid())) {
            throw new IllegalArgumentException("Only the owner may search the log files.");
        }
        if (ownerLogRoot == null || !Files.isDirectory(ownerLogRoot)) {
            return "No files yet";
        }
        List<Path> files = files(ownerLogRoot, nowMillis);
        if (files.isEmpty()) {
            return "File logging is off";
        }
        int capped = Math.max(1, Math.min(200, limit));
        List<Located> located = new ArrayList<>();
        boolean truncated = false;
        int order = 0;
        for (Path file : files) {
            // Keep a bounded newest window per file; paging happens only after every file is merged, so the
            // oldest-first per-file cap can never hide the newest records or break the before cursor.
            LogScanResult result = LogScan.scan(
                    file,
                    new ScanLimits(ScanLimits.DEFAULT.maxBytes(), FILE_MATCH_BUDGET),
                    filter == null ? LogFilter.all() : filter,
                    FILE_MATCH_BUDGET,
                    true);
            for (LogRecord record : result.records()) {
                String boot = record.boot().isBlank() ? result.boot() : record.boot();
                String source = record.source().isBlank() ? result.source() : record.source();
                located.add(new Located(record, boot, source, result.startedMillis(), order));
            }
            order++;
            truncated |= result.truncated();
        }
        located.sort(Comparator.comparingLong((Located item) -> item.record().timeMillis())
                .thenComparingLong(item -> item.record().seq())
                .thenComparing(Located::boot)
                .thenComparing(Located::source)
                .thenComparingInt(Located::fileOrder));
        if (before > 0) {
            List<Located> older = new ArrayList<>();
            int cursor = -1;
            for (int i = located.size() - 1; i >= 0; i--) {
                Located item = located.get(i);
                if (item.record().seq() == before
                        && (beforeBoot == null || beforeBoot.isBlank() || beforeBoot.equals(item.boot()))) {
                    cursor = i;
                    break;
                }
            }
            if (cursor >= 0) {
                for (int i = 0; i < located.size(); i++) {
                    if (i < cursor) older.add(located.get(i));
                    else if (i == cursor) truncated = true;
                }
            } else {
                for (Located item : located) {
                    if (item.record().seq() < before) older.add(item);
                    else truncated = true;
                }
            }
            located = older;
        }
        if (located.size() > capped) {
            truncated = true;
            located = newestFirst
                    ? new ArrayList<>(located.subList(located.size() - capped, located.size()))
                    : new ArrayList<>(located.subList(0, capped));
        }
        Located oldestRecord = located.isEmpty() ? null : located.getFirst();
        if (newestFirst) {
            java.util.Collections.reverse(located);
        }
        if (located.isEmpty()) {
            return "No records match";
        }
        UnaryOperator<String> clean = redactor == null ? text -> text : redactor;
        List<String> lines = new ArrayList<>();
        long oldest = Long.MAX_VALUE;
        long newest = Long.MIN_VALUE;
        for (Located item : located) {
            LogRecord record = item.record();
            oldest = Math.min(oldest, record.seq());
            newest = Math.max(newest, record.seq());
            StringBuilder line = new StringBuilder("[")
                    .append(record.seq())
                    .append("] ")
                    .append(STAMP.format(Instant.ofEpochMilli(record.timeMillis())))
                    .append(' ')
                    .append(record.level().token())
                    .append(' ')
                    .append(record.category().token())
                    .append(' ')
                    .append(record.event())
                    .append(' ')
                    .append(record.message())
                    .append(" boot=")
                    .append(item.boot().isBlank() ? "unknown" : item.boot());
            if (record.cause() > 0L) line.append(" cause=").append(record.cause());
            int facts = 0;
            for (Map.Entry<String, String> entry : record.data().entrySet()) {
                if (facts++ >= 8) {
                    line.append(" …");
                    break;
                }
                line.append(' ')
                        .append(entry.getKey())
                        .append('=')
                        .append(
                                entry.getValue().length() > 80
                                        ? entry.getValue().substring(0, 77) + "..."
                                        : entry.getValue());
            }
            lines.add(clean.apply(line.toString()));
        }
        StringBuilder text = new StringBuilder("Log files: ")
                .append(located.size())
                .append(" shown, ")
                .append(newestFirst ? "newest first" : "oldest first")
                .append(", seq ")
                .append(oldest)
                .append("..")
                .append(newest)
                .append("; truncated: ")
                .append(truncated);
        int used = text.length();
        boolean cut = false;
        for (String line : lines) {
            if (used + line.length() + 1 > maxChars) {
                cut = true;
                break;
            }
            text.append('\n').append(line);
            used += line.length() + 1;
        }
        if (cut || truncated) {
            text.append("\ntruncated: ").append(true);
            if (newestFirst && oldestRecord != null) {
                text.append("\ncontinuation: logs_search before=")
                        .append(oldestRecord.record().seq());
                if (!oldestRecord.boot().isBlank()) text.append(" before_boot=").append(oldestRecord.boot());
            }
        }
        return text.toString();
    }

    private static List<Path> files(Path ownerLogRoot, long nowMillis) {
        List<Path> files = new ArrayList<>();
        for (long day : new long[] {nowMillis, nowMillis - DAY_MILLIS}) {
            Path dir = ownerLogRoot.resolve(LogNames.dayDir(day));
            if (!Files.isDirectory(dir)) continue;
            try (Stream<Path> paths = Files.list(dir)) {
                paths.filter(path -> path.toString().endsWith(".jsonl"))
                        .sorted()
                        .forEach(files::add);
            } catch (IOException ignored) {
                // An unreadable day is skipped; another day may still answer.
            }
        }
        return files;
    }
}
