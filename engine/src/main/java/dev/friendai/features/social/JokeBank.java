package dev.friendai.features.social;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Bounded joke/anecdote bank with a user-editable file parser (line-per-joke or {@code # format: blocks} separated by
 * {@code ---}), UTF-8 BOM tolerance, limits and duplicate rejection, status counts, retention of the last good set on
 * a failed reload, and quiet-moment selection that suppresses repeats within an hour or twice in a row while weighting
 * entries by recent context themes. Pure: file I/O and speech stay adapters.
 */
public final class JokeBank {
    public static final int MAX_FILE_BYTES = 2 * 1024 * 1024;
    public static final int MAX_STORIES = 10_000;
    public static final int MAX_WORDS = 150;
    public static final int MAX_CHARS = 1_500;
    public static final long REPEAT_COOLDOWN_MILLIS = 60L * 60L * 1_000L;
    private static final Pattern CONTROLS = Pattern.compile("[\\p{Cntrl}&&[^\\n\\r\\t]]");
    private static final Pattern MARKUP = Pattern.compile("(<[^>]+>|\\[\\[[^\\]]*\\]\\]|\\{[^{}]*})");

    public record Entry(int id, String text, Set<String> themes) {
        public Entry {
            text = text == null ? "" : text;
            themes = themes == null ? Set.of() : Set.copyOf(themes);
        }
    }

    public record LoadResult(List<Entry> entries, int skippedInvalid, int skippedDuplicate, boolean retainedPrevious) {}

    public record History(int lastId, long lastHeardMillis, List<Long> recentIdsAndTimes) {
        public static History empty() {
            return new History(-1, 0L, List.of());
        }
    }

    public record Selection(Entry entry, History history) {}

    private JokeBank() {}

    /** Parses a file body; a malformed or oversized block is skipped and counted rather than throwing. */
    public static LoadResult parse(String body, List<Entry> previous) {
        if (body == null) return new LoadResult(previous == null ? List.of() : List.copyOf(previous), 0, 0, true);
        if (body.length() > MAX_FILE_BYTES) {
            return new LoadResult(previous == null ? List.of() : List.copyOf(previous), 1, 0, true);
        }
        if (body.startsWith("\uFEFF")) body = body.substring(1);
        boolean blocks = false;
        for (String line : body.split("\\R")) {
            String trimmed = line.strip();
            if (trimmed.toLowerCase(Locale.ROOT).matches("#\\s*format\\s*:\\s*blocks")) {
                blocks = true;
                break;
            }
        }
        List<String> rawStories = new ArrayList<>();
        if (blocks) {
            StringBuilder block = new StringBuilder();
            for (String line : body.split("\\R", -1)) {
                String trimmed = line.strip();
                if (trimmed.startsWith("#")) {
                    continue;
                }
                if (trimmed.equals("---")) {
                    if (!block.isEmpty()) rawStories.add(block.toString());
                    block.setLength(0);
                } else if (!trimmed.isEmpty()) {
                    if (!block.isEmpty()) block.append('\n');
                    block.append(trimmed);
                }
            }
            if (!block.isEmpty()) rawStories.add(block.toString());
        } else {
            for (String line : body.split("\\R")) {
                String trimmed = line.strip();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                rawStories.add(trimmed);
            }
        }
        List<Entry> entries = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int invalid = 0;
        int duplicate = 0;
        int nextId = 1;
        for (Entry old : previous == null ? List.<Entry>of() : previous) nextId = Math.max(nextId, old.id() + 1);
        for (String raw : rawStories) {
            if (entries.size() >= MAX_STORIES) break;
            String normalized = raw.strip().replaceAll("[\\t ]+", " ").replaceAll(" *\\n *", "\n");
            if (!valid(normalized)) {
                invalid++;
                continue;
            }
            String key = normalized.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
            if (!seen.add(key)) {
                duplicate++;
                continue;
            }
            Set<String> themes = new HashSet<>();
            for (String phrase :
                    List.of("creeper", "village", "cave", "farm", "rain", "chicken", "dog", "cat", "mine")) {
                if (key.contains(phrase)) themes.add(phrase);
            }
            entries.add(new Entry(nextId++, normalized, themes));
        }
        return new LoadResult(List.copyOf(entries), invalid, duplicate, false);
    }

    private static boolean valid(String text) {
        if (text.isEmpty() || text.length() > MAX_CHARS) return false;
        if (CONTROLS.matcher(text).find()) return false;
        if (MARKUP.matcher(text).find()) return false;
        int words = text.split("\\s+").length;
        return words <= MAX_WORDS;
    }

    /** Chooses a quiet-moment story; danger, work, speaking-disabled and a short gap since the last story suppress it. */
    public static Optional<Selection> choose(
            List<Entry> entries,
            History history,
            String context,
            long nowMillis,
            long minGapMillis,
            boolean quietEligible) {
        if (!quietEligible || entries == null || entries.isEmpty()) return Optional.empty();
        History current = history == null ? History.empty() : history;
        if (current.lastHeardMillis() > 0 && nowMillis - current.lastHeardMillis() < Math.max(0L, minGapMillis)) {
            return Optional.empty();
        }
        String contextKey = context == null ? "" : context.toLowerCase(Locale.ROOT);
        Entry best = null;
        int bestWeight = Integer.MIN_VALUE;
        for (Entry entry : entries) {
            if (entry.id() == current.lastId()) continue;
            boolean recent = false;
            for (int i = 0; i + 1 < current.recentIdsAndTimes().size(); i += 2) {
                if (current.recentIdsAndTimes().get(i) == entry.id()
                        && nowMillis - current.recentIdsAndTimes().get(i + 1) < REPEAT_COOLDOWN_MILLIS) {
                    recent = true;
                    break;
                }
            }
            if (recent) continue;
            int weight = 0;
            for (String theme : entry.themes()) {
                if (contextKey.contains(theme)) weight += 3;
            }
            if (best == null || weight > bestWeight || (weight == bestWeight && entry.id() < best.id())) {
                best = entry;
                bestWeight = weight;
            }
        }
        if (best == null) return Optional.empty();
        List<Long> recent = new ArrayList<>(current.recentIdsAndTimes());
        recent.add((long) best.id());
        recent.add(nowMillis);
        while (recent.size() > 64) recent.remove(0);
        return Optional.of(new Selection(best, new History(best.id(), nowMillis, List.copyOf(recent))));
    }
}
