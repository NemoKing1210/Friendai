package dev.friendai.features.memory.transcript;

import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.conversation.Audience;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/**
 * One owner's bounded conversation transcript: both sides, keyed by a monotonic id. Pure Java; the store decides
 * when to persist. Text is normalized and capped here, so a caller cannot grow the file by accident.
 */
public final class TranscriptBook {
    /** Most rolling summaries one owner's transcript keeps across principal/companion/audience keys. */
    public static final int MAX_SUMMARIES = 32;

    private record SummaryKey(UUID playerUuid, Audience audience, CompanionId companion) {}

    private TranscriptLimits limits;
    private final TreeMap<Long, TranscriptEntry> entries = new TreeMap<>();
    private final Map<SummaryKey, TranscriptSummary> summaries = new LinkedHashMap<>();
    private long nextId = 1;
    private long revision;
    private boolean dirty;

    public TranscriptBook(TranscriptLimits limits) {
        this.limits = Objects.requireNonNull(limits, "limits");
    }

    public TranscriptLimits limits() {
        return limits;
    }

    /** Appends a broadcast line, then prunes by age and count. Blank text and a missing player are ignored. */
    public synchronized TranscriptEntry add(
            UUID playerUuid, String playerName, Speaker speaker, String text, long now) {
        return add(playerUuid, playerName, speaker, text, now, Audience.PUBLIC);
    }

    /** Appends one line with its audience, then prunes by age and count. */
    public synchronized TranscriptEntry add(
            UUID playerUuid, String playerName, Speaker speaker, String text, long now, Audience audience) {
        return add(playerUuid, playerName, speaker, text, now, audience, null);
    }

    /**
     * Appends one line with its audience and the companion it belongs to.
     *
     * <p>A line with no companion is the owner's own single-companion history, read by every companion; a line with
     * one belongs to that companion alone, so a sibling's private conversation is never restored into another
     * companion's prompt.
     */
    public synchronized TranscriptEntry add(
            UUID playerUuid,
            String playerName,
            Speaker speaker,
            String text,
            long now,
            Audience audience,
            CompanionId companion) {
        if (playerUuid == null || speaker == null) {
            return null;
        }
        String normalized = normalize(text);
        if (normalized.isEmpty()) {
            return null;
        }
        TranscriptEntry entry = new TranscriptEntry(
                nextId++,
                now,
                playerUuid,
                playerName == null ? "" : normalizePlayerName(playerName.strip()),
                speaker,
                truncate(normalized),
                audience,
                companion);
        entries.put(entry.id(), entry);
        pruneLocked(now);
        dirty = true;
        revision++;
        return entry;
    }

    private static String normalizePlayerName(String name) {
        return name.length() <= TranscriptFile.MAX_PLAYER_NAME_CHARS
                ? name
                : name.substring(0, TranscriptFile.MAX_PLAYER_NAME_CHARS);
    }

    /**
     * Applies new bounds to this live book in place, so a reloaded config reaches a transcript the server already
     * opened. The object, its stored ids and {@link #nextId()} stay as they are; existing text is normalized and
     * capped, entries are pruned by the new age and count limits, and only a real data change marks the book dirty.
     */
    public synchronized void applyLimits(TranscriptLimits limits, long now) {
        if (limits == null) {
            return;
        }
        this.limits = limits;
        boolean changed = pruneLocked(now);
        for (java.util.Map.Entry<Long, TranscriptEntry> entry : entries.entrySet()) {
            TranscriptEntry capped = capped(entry.getValue());
            if (capped != entry.getValue()) {
                entry.setValue(capped);
                changed = true;
            }
        }
        for (java.util.Map.Entry<SummaryKey, TranscriptSummary> entry : summaries.entrySet()) {
            TranscriptSummary summary = entry.getValue();
            String capped = truncateSummary(normalize(summary.text()));
            if (!capped.equals(summary.text())) {
                entry.setValue(new TranscriptSummary(
                        summary.playerUuid(), summary.audience(), summary.companion(), capped, summary.atMillis()));
                changed = true;
            }
        }
        if (changed) {
            dirty = true;
            revision++;
        }
    }

    /** Drops entries older than the retention window, then the oldest entries beyond the count cap. */
    public synchronized void prune(long now) {
        if (pruneLocked(now)) {
            dirty = true;
            revision++;
        }
    }

    private boolean pruneLocked(long now) {
        boolean changed = false;
        if (limits.retentionMillis() > 0) {
            long cutoff = now - limits.retentionMillis();
            while (!entries.isEmpty() && entries.firstEntry().getValue().atMillis() < cutoff) {
                entries.pollFirstEntry();
                changed = true;
            }
        }
        while (entries.size() > limits.maxEntries()) {
            entries.pollFirstEntry();
            changed = true;
        }
        if (limits.retentionMillis() > 0) {
            long cutoff = now - limits.retentionMillis();
            int before = summaries.size();
            summaries.entrySet().removeIf(entry -> entry.getValue().atMillis() < cutoff);
            if (summaries.size() != before) changed = true;
        }
        return changed;
    }

    /** Entries of one player inside the window, oldest first unless {@code newestFirst}. */
    public synchronized List<TranscriptEntry> query(
            UUID playerUuid, long sinceMillis, long beforeId, int limit, boolean newestFirst) {
        return query(playerUuid, sinceMillis, beforeId, limit, newestFirst, null);
    }

    /**
     * The same query narrowed to one companion: its own lines plus the owner-wide lines that predate per-companion
     * transcripts. A {@code null} companion reads everything, which is what the owner's overview and the memory
     * panel do.
     */
    public synchronized List<TranscriptEntry> query(
            UUID playerUuid, long sinceMillis, long beforeId, int limit, boolean newestFirst, CompanionId companion) {
        if (playerUuid == null || limit < 1) {
            return List.of();
        }
        List<TranscriptEntry> matching = new ArrayList<>();
        for (TranscriptEntry entry : entries.values()) {
            if (companion != null && entry.companion() != null && !companion.equals(entry.companion())) {
                continue;
            }
            if (!playerUuid.equals(entry.playerUuid()) || entry.atMillis() < sinceMillis) {
                continue;
            }
            if (beforeId > 0 && entry.id() >= beforeId) {
                continue;
            }
            matching.add(entry);
        }
        if (matching.size() > limit) {
            matching = newestFirst
                    ? new ArrayList<>(matching.subList(matching.size() - limit, matching.size()))
                    : new ArrayList<>(matching.subList(0, limit));
        }
        if (newestFirst) {
            matching.sort(Comparator.comparingLong(TranscriptEntry::id).reversed());
        }
        return List.copyOf(matching);
    }

    /**
     * The same query with the audience class filtered before the row limit, so newer private rows cannot starve a
     * public restore seed.
     */
    public synchronized List<TranscriptEntry> query(
            UUID playerUuid,
            long sinceMillis,
            long beforeId,
            int limit,
            boolean newestFirst,
            CompanionId companion,
            boolean includePrivate) {
        if (includePrivate) return query(playerUuid, sinceMillis, beforeId, limit, newestFirst, companion);
        if (playerUuid == null || limit < 1) {
            return List.of();
        }
        List<TranscriptEntry> matching = new ArrayList<>();
        for (TranscriptEntry entry : entries.values()) {
            if (companion != null && entry.companion() != null && !companion.equals(entry.companion())) {
                continue;
            }
            if (!playerUuid.equals(entry.playerUuid())
                    || entry.atMillis() < sinceMillis
                    || !entry.audience().broadcast()) {
                continue;
            }
            if (beforeId > 0 && entry.id() >= beforeId) {
                continue;
            }
            matching.add(entry);
        }
        if (matching.size() > limit) {
            matching = newestFirst
                    ? new ArrayList<>(matching.subList(matching.size() - limit, matching.size()))
                    : new ArrayList<>(matching.subList(0, limit));
        }
        if (newestFirst) {
            matching.sort(Comparator.comparingLong(TranscriptEntry::id).reversed());
        }
        return List.copyOf(matching);
    }

    /**
     * The oldest timestamp a retained entry may carry at {@code now}; {@link Long#MIN_VALUE} when age never expires.
     * Every reader uses this one cutoff, so {@code recent_chat}, the memory panel and diagnostics agree.
     */
    public long retentionCutoff(long now) {
        return limits.cutoff(now);
    }

    /**
     * The newest {@code limit} entries inside the retention window at {@code now}, newest first. An entry that has
     * aged out is not returned even when no write or prune has removed it yet; the book itself is untouched.
     */
    public synchronized List<TranscriptEntry> all(int limit, long now) {
        long cutoff = retentionCutoff(now);
        List<TranscriptEntry> matching = new ArrayList<>();
        for (TranscriptEntry entry : entries.values()) {
            if (entry.atMillis() >= cutoff) {
                matching.add(entry);
            }
        }
        int cap = Math.max(0, limit);
        if (matching.size() > cap) {
            matching = new ArrayList<>(matching.subList(matching.size() - cap, matching.size()));
        }
        matching.sort(Comparator.comparingLong(TranscriptEntry::id).reversed());
        return List.copyOf(matching);
    }

    public synchronized List<TranscriptEntry> snapshot() {
        return List.copyOf(entries.values());
    }

    public synchronized int clearPlayer(UUID playerUuid) {
        if (playerUuid == null) {
            return 0;
        }
        int before = entries.size();
        entries.entrySet().removeIf(entry -> playerUuid.equals(entry.getValue().playerUuid()));
        int removed = before - entries.size();
        int summaryCount = summaries.size();
        summaries.keySet().removeIf(key -> playerUuid.equals(key.playerUuid()));
        if (removed > 0 || summaries.size() != summaryCount) {
            dirty = true;
            revision++;
        }
        return removed;
    }

    public synchronized int clearAll() {
        int removed = entries.size();
        if (removed > 0 || !summaries.isEmpty()) {
            entries.clear();
            summaries.clear();
            dirty = true;
            revision++;
        }
        return removed;
    }

    /** The stored rolling summary for this principal, audience class and companion, or empty. */
    public synchronized Optional<String> summary(UUID playerUuid, Audience audience, CompanionId companion) {
        if (playerUuid == null) return Optional.empty();
        TranscriptSummary summary =
                summaries.get(new SummaryKey(playerUuid, audience == null ? Audience.PUBLIC : audience, companion));
        return summary == null ? Optional.empty() : Optional.of(summary.text());
    }

    /**
     * Stores or replaces one bounded rolling summary. Blank text removes it; the map stays at
     * {@link #MAX_SUMMARIES} entries by dropping the oldest summary.
     */
    public synchronized void setSummary(
            UUID playerUuid, Audience audience, CompanionId companion, String text, long now) {
        if (playerUuid == null) return;
        SummaryKey key = new SummaryKey(playerUuid, audience == null ? Audience.PUBLIC : audience, companion);
        String normalized = normalize(text);
        if (normalized.isEmpty()) {
            if (summaries.remove(key) != null) {
                dirty = true;
                revision++;
            }
            return;
        }
        String bounded = truncateSummary(normalized);
        TranscriptSummary old = summaries.get(key);
        if (old != null && old.text().equals(bounded)) {
            return;
        }
        summaries.put(key, new TranscriptSummary(playerUuid, key.audience(), companion, bounded, now));
        while (summaries.size() > MAX_SUMMARIES) {
            summaries.remove(summaries.keySet().iterator().next());
        }
        dirty = true;
        revision++;
    }

    /** All stored summaries, for versioned encoding; oldest updated first. */
    public synchronized List<TranscriptSummary> summaries() {
        return List.copyOf(summaries.values());
    }

    synchronized void restoreSummary(TranscriptSummary summary, long now) {
        if (summary == null || summary.playerUuid() == null) return;
        SummaryKey key = new SummaryKey(summary.playerUuid(), summary.audience(), summary.companion());
        if (summaries.containsKey(key) || summaries.size() >= MAX_SUMMARIES) return;
        summaries.put(
                key,
                new TranscriptSummary(
                        summary.playerUuid(),
                        summary.audience(),
                        summary.companion(),
                        truncateSummary(normalize(summary.text())),
                        summary.atMillis()));
    }

    private String truncateSummary(String text) {
        int max = limits.maxSummaryChars();
        if (text.length() <= max) return text;
        return text.substring(0, Math.max(0, max - 1)) + "…";
    }

    public synchronized long revision() {
        return revision;
    }

    public synchronized boolean isDirty() {
        return dirty;
    }

    public synchronized void markClean() {
        dirty = false;
    }

    public synchronized long nextId() {
        return nextId;
    }

    /** Restores one entry from a file; malformed values are rejected by the caller. */
    synchronized void restore(TranscriptEntry entry) {
        entries.put(entry.id(), entry);
        nextId = Math.max(nextId, entry.id() + 1);
    }

    synchronized void restoreNextId(long value) {
        nextId = Math.max(nextId, value);
    }

    private String normalize(String text) {
        return text == null ? "" : text.strip().replaceAll("\\s+", " ");
    }

    private String truncate(String text) {
        if (text.length() <= limits.maxTextChars()) {
            return text;
        }
        return text.substring(0, Math.max(0, limits.maxTextChars() - 1)) + "…";
    }

    /** The same entry with its text re-normalized and capped, or the entry itself when nothing would change. */
    private TranscriptEntry capped(TranscriptEntry entry) {
        String text = truncate(normalize(entry.text()));
        return text.equals(entry.text())
                ? entry
                : new TranscriptEntry(
                        entry.id(),
                        entry.atMillis(),
                        entry.playerUuid(),
                        entry.playerName(),
                        entry.speaker(),
                        text,
                        entry.audience(),
                        entry.companion());
    }
}
