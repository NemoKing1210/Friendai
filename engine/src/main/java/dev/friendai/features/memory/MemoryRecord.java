package dev.friendai.features.memory;

import dev.friendai.features.memory.retrieval.RetrievalIndex;
import dev.friendai.foundation.social.BondState;
import dev.friendai.foundation.social.Happening;
import dev.friendai.foundation.social.HappeningJournal;
import dev.friendai.foundation.social.Traits;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable persisted memory snapshot, on-disk format 8: format 7 plus each fact's provenance ({@code source}:
 * {@code DIRECT} or {@code INFERRED}) and its {@code supersededBy} id, which keep an older fact for history while a
 * newer one takes over.
 *
 * <p>The bond entry for one owner is a {@link BondState}, whose component names ({@code points}, {@code lastDay},
 * {@code awardedToday}, {@code reasons}, {@code peaks}) are the persisted field names. A format 1 file has no bond
 * map and reads as the current format with nothing lost: the fields it carries keep their values and the newer maps
 * start empty, which is a migration read. Any newer version is kept as read so the store still refuses it.
 *
 * <p>The {@code retrieval} map is a derived cache, not a source of truth: it holds numbers only (never fact text) and
 * {@link RetrievalIndex#matchesFacts} decides whether a stored index still describes these facts. A format 4 file has
 * no such map and gains an empty one, so old files read unchanged and the index is rebuilt on demand. Format 6 added
 * the per-companion drifted manner ({@code companionTraits}), format 7 the per-companion work experience
 * ({@code companionExperience}) and format 8 the fact provenance and supersession; an older file gains empty maps and
 * its facts read as direct and active.
 */
public record MemoryRecord(
        int formatVersion,
        long revision,
        int nextId,
        List<PlayerEntry> players,
        List<FactEntry> facts,
        Map<String, Boolean> foodRules,
        Map<String, BondState> bonds,
        Map<String, List<Happening>> happenings,
        Map<String, Traits> traits,
        Map<String, RetrievalIndex> retrieval,
        Map<String, Traits> companionTraits,
        Map<String, Map<String, Integer>> companionExperience,
        int nextPendingId,
        List<PendingEntry> pending) {
    public static final int FORMAT_VERSION = 9;

    /** The oldest format this build can read; everything between it and the current version is migrated on read. */
    private static final int OLDEST_FORMAT = 1;

    /** The pre-journal shape, so a reader that only knows the bonds keeps compiling. */
    public MemoryRecord(
            int formatVersion,
            long revision,
            int nextId,
            List<PlayerEntry> players,
            List<FactEntry> facts,
            Map<String, Boolean> foodRules,
            Map<String, BondState> bonds) {
        this(
                formatVersion,
                revision,
                nextId,
                players,
                facts,
                foodRules,
                bonds,
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                1,
                List.of());
    }

    /** The shape before per-companion verified work experience, kept for callers that build old snapshots. */
    public MemoryRecord(
            int formatVersion,
            long revision,
            int nextId,
            List<PlayerEntry> players,
            List<FactEntry> facts,
            Map<String, Boolean> foodRules,
            Map<String, BondState> bonds,
            Map<String, List<Happening>> happenings,
            Map<String, Traits> traits,
            Map<String, RetrievalIndex> retrieval,
            Map<String, Traits> companionTraits) {
        this(
                formatVersion,
                revision,
                nextId,
                players,
                facts,
                foodRules,
                bonds,
                happenings,
                traits,
                retrieval,
                companionTraits,
                Map.of(),
                1,
                List.of());
    }

    /** The shape before the traits map, so a reader that only knows the journal keeps compiling. */
    public MemoryRecord(
            int formatVersion,
            long revision,
            int nextId,
            List<PlayerEntry> players,
            List<FactEntry> facts,
            Map<String, Boolean> foodRules,
            Map<String, BondState> bonds,
            Map<String, List<Happening>> happenings) {
        this(
                formatVersion,
                revision,
                nextId,
                players,
                facts,
                foodRules,
                bonds,
                happenings,
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                1,
                List.of());
    }

    /** The shape before the derived retrieval index, so a reader that only knows traits keeps compiling. */
    public MemoryRecord(
            int formatVersion,
            long revision,
            int nextId,
            List<PlayerEntry> players,
            List<FactEntry> facts,
            Map<String, Boolean> foodRules,
            Map<String, BondState> bonds,
            Map<String, List<Happening>> happenings,
            Map<String, Traits> traits) {
        this(
                formatVersion,
                revision,
                nextId,
                players,
                facts,
                foodRules,
                bonds,
                happenings,
                traits,
                Map.of(),
                Map.of(),
                Map.of(),
                1,
                List.of());
    }

    public MemoryRecord {
        formatVersion = migrate(formatVersion);
        players = List.copyOf(players == null ? List.of() : players);
        facts = List.copyOf(facts == null ? List.of() : facts);
        foodRules = Map.copyOf(foodRules == null ? Map.of() : foodRules);
        bonds = copyBonds(bonds);
        happenings = copyHappenings(happenings);
        traits = copyTraits(traits);
        retrieval = copyRetrieval(retrieval);
        companionTraits = copyTraits(companionTraits);
        companionExperience = copyExperience(companionExperience);
        nextPendingId = Math.max(1, nextPendingId);
        pending = List.copyOf(pending == null ? List.of() : pending);
    }

    /** Conservative worst-case UTF-8 JSON size, used to bound one store flush without serializing on the caller. */
    public long estimatedEncodedBytes() {
        long bytes = 512;
        for (PlayerEntry entry : players) {
            bytes += 96 + textBytes(entry.lastName()) + textBytes(entry.language());
        }
        for (FactEntry entry : facts) {
            bytes += 128
                    + textBytes(entry.subject())
                    + textBytes(entry.category())
                    + textBytes(entry.text())
                    + textBytes(entry.authorName());
        }
        bytes += 256L
                * (foodRules.size()
                        + bonds.size()
                        + traits.size()
                        + companionTraits.size()
                        + companionExperience.size()
                        + happenings.size());
        for (List<Happening> entries : happenings.values()) bytes += 256L * entries.size();
        for (RetrievalIndex index : retrieval.values()) {
            if (index == null) continue;
            bytes += 96 + textBytes(index.backend());
            if (index.entries() != null) bytes += 4_096L * index.entries().size();
        }
        for (PendingEntry entry : pending) {
            bytes += 64
                    + textBytes(entry.category())
                    + textBytes(entry.text())
                    + 16L * entry.sourceEntryIds().size();
        }
        return bytes;
    }

    private static long textBytes(String text) {
        return text == null ? 4L : 2L + 6L * text.length();
    }

    public static MemoryRecord capture(MemoryBook book) {
        MemoryFile file = book.toFile();
        List<PlayerEntry> players = file.players.stream()
                .map(p -> new PlayerEntry(p.uuid, p.lastName, p.trusted, p.lastSeen, p.language))
                .toList();
        List<FactEntry> facts = file.facts.stream()
                .map(f -> new FactEntry(
                        f.id,
                        f.subject,
                        f.category,
                        f.text,
                        f.authorUuid,
                        f.authorName,
                        f.createdAt,
                        f.source == null ? "DIRECT" : f.source,
                        f.supersededBy))
                .toList();
        Map<String, Boolean> rules = file.foodRules.stream()
                .collect(java.util.stream.Collectors.toUnmodifiableMap(rule -> rule.item, rule -> rule.allowed));
        Map<String, BondState> bonds = new LinkedHashMap<>();
        book.bonds().forEach((owner, state) -> bonds.put(owner.toString(), state));
        Map<String, List<Happening>> happenings = new LinkedHashMap<>();
        book.journals()
                .forEach((owner, journal) ->
                        happenings.put(owner.toString(), journal.recent(HappeningJournal.MAX_ENTRIES)));
        Map<String, Traits> traits = new LinkedHashMap<>();
        book.traits().forEach((owner, value) -> traits.put(owner.toString(), value));
        Map<String, RetrievalIndex> retrieval = new LinkedHashMap<>();
        book.retrievalIndexes().forEach((owner, index) -> retrieval.put(owner.toString(), index));
        Map<String, Traits> companionTraits = new LinkedHashMap<>();
        book.companionTraits().forEach((companion, value) -> companionTraits.put(companion.toString(), value));
        Map<String, Map<String, Integer>> companionExperience = new LinkedHashMap<>();
        book.companionExperience()
                .forEach((companion, value) -> companionExperience.put(companion.toString(), value.persisted()));
        List<PendingEntry> pending = file.pending.stream()
                .map(p -> new PendingEntry(p.id, p.category, p.text, p.sourceEntryIds, p.createdAt))
                .toList();
        return new MemoryRecord(
                FORMAT_VERSION,
                book.revision(),
                file.nextId,
                players,
                facts,
                rules,
                bonds,
                happenings,
                traits,
                retrieval,
                companionTraits,
                companionExperience,
                file.nextPendingId,
                pending);
    }

    public MemoryFile toFile() {
        MemoryFile file = new MemoryFile();
        file.nextId = Math.max(1, nextId);
        file.nextPendingId = Math.max(1, nextPendingId);
        for (PendingEntry entry : pending) {
            MemoryFile.PendingEntry item = new MemoryFile.PendingEntry();
            item.id = entry.id();
            item.category = entry.category();
            item.text = entry.text();
            item.sourceEntryIds = new java.util.ArrayList<>(entry.sourceEntryIds());
            item.createdAt = entry.createdAt();
            file.pending.add(item);
        }
        for (PlayerEntry entry : players) {
            MemoryFile.PlayerEntry player = new MemoryFile.PlayerEntry();
            player.uuid = entry.uuid();
            player.lastName = entry.lastName();
            player.trusted = entry.trusted();
            player.lastSeen = entry.lastSeen();
            player.language = entry.language();
            file.players.add(player);
        }
        for (FactEntry entry : facts) {
            MemoryFile.FactEntry fact = new MemoryFile.FactEntry();
            fact.id = entry.id();
            fact.subject = entry.subject();
            fact.category = entry.category();
            fact.text = entry.text();
            fact.authorUuid = entry.authorUuid();
            fact.authorName = entry.authorName();
            fact.createdAt = entry.createdAt();
            fact.source = entry.source();
            fact.supersededBy = entry.supersededBy();
            file.facts.add(fact);
        }
        foodRules.forEach((item, allowed) -> {
            MemoryFile.FoodRuleEntry rule = new MemoryFile.FoodRuleEntry();
            rule.item = item;
            rule.allowed = allowed;
            file.foodRules.add(rule);
        });
        return file;
    }

    /**
     * A file from before the bond map or the journal is read as the current format: its fields keep their values and
     * the newer maps start empty. A newer file stays as read, so the store still refuses it rather than truncating it.
     */
    private static int migrate(int version) {
        return version >= OLDEST_FORMAT && version <= FORMAT_VERSION ? FORMAT_VERSION : version;
    }

    /** Copies the bonds without null entries, keeping the owner order so a save stays diffable. */
    private static Map<String, BondState> copyBonds(Map<String, BondState> bonds) {
        if (bonds == null || bonds.isEmpty()) {
            return Map.of();
        }
        Map<String, BondState> copied = new LinkedHashMap<>();
        bonds.forEach((owner, state) -> {
            if (owner != null && !owner.isBlank() && state != null) {
                copied.put(owner, state);
            }
        });
        return Collections.unmodifiableMap(copied);
    }

    /** Copies the journals without null entries, keeping the owner order and the bounded entry list. */
    private static Map<String, List<Happening>> copyHappenings(Map<String, List<Happening>> happenings) {
        if (happenings == null || happenings.isEmpty()) {
            return Map.of();
        }
        Map<String, List<Happening>> copied = new LinkedHashMap<>();
        happenings.forEach((owner, entries) -> {
            if (owner == null || owner.isBlank() || entries == null) {
                return;
            }
            List<Happening> bounded = entries.stream()
                    .filter(entry -> entry != null
                            && entry.text() != null
                            && !entry.key().isBlank())
                    .limit(HappeningJournal.MAX_ENTRIES)
                    .toList();
            if (!bounded.isEmpty()) {
                copied.put(owner, bounded);
            }
        });
        return Collections.unmodifiableMap(copied);
    }

    /**
     * Copies the derived indexes without null or unusable entries, keeping the owner order. An index that no longer
     * covers the facts is dropped here, so a forgotten fact's vectors never reach disk.
     */
    private static Map<String, RetrievalIndex> copyRetrieval(Map<String, RetrievalIndex> retrieval) {
        if (retrieval == null || retrieval.isEmpty()) {
            return Map.of();
        }
        Map<String, RetrievalIndex> copied = new LinkedHashMap<>();
        retrieval.forEach((owner, index) -> {
            if (owner != null && !owner.isBlank() && index != null && index.isUsable()) {
                copied.put(owner, index);
            }
        });
        return Collections.unmodifiableMap(copied);
    }

    /** Copies the traits without null entries, keeping the owner order. */
    private static Map<String, Map<String, Integer>> copyExperience(Map<String, Map<String, Integer>> experience) {
        if (experience == null || experience.isEmpty()) return Map.of();
        Map<String, Map<String, Integer>> copied = new LinkedHashMap<>();
        experience.forEach((companion, levels) -> {
            if (companion == null || companion.isBlank() || levels == null || levels.isEmpty()) return;
            Map<String, Integer> clean = new LinkedHashMap<>();
            levels.forEach((name, value) -> {
                if (name != null && !name.isBlank() && value != null && value > 0) {
                    clean.put(name, Math.min(dev.friendai.agent.coordination.WorkExperience.MAX, value));
                }
            });
            if (!clean.isEmpty()) copied.put(companion, Map.copyOf(clean));
        });
        return Collections.unmodifiableMap(copied);
    }

    private static Map<String, Traits> copyTraits(Map<String, Traits> traits) {
        if (traits == null || traits.isEmpty()) {
            return Map.of();
        }
        Map<String, Traits> copied = new LinkedHashMap<>();
        traits.forEach((owner, value) -> {
            if (owner != null && !owner.isBlank() && value != null) {
                copied.put(owner, value);
            }
        });
        return Collections.unmodifiableMap(copied);
    }

    public record PlayerEntry(String uuid, String lastName, boolean trusted, long lastSeen, String language) {}

    public record FactEntry(
            int id,
            String subject,
            String category,
            String text,
            String authorUuid,
            String authorName,
            long createdAt,
            String source,
            int supersededBy) {
        /** The pre-provenance shape: a direct, active fact. */
        public FactEntry(
                int id,
                String subject,
                String category,
                String text,
                String authorUuid,
                String authorName,
                long createdAt) {
            this(id, subject, category, text, authorUuid, authorName, createdAt, "DIRECT", 0);
        }
    }

    /** One pending inferred proposal in the persisted snapshot; source links are transcript entry ids only. */
    public record PendingEntry(int id, String category, String text, List<Long> sourceEntryIds, long createdAt) {
        public PendingEntry {
            sourceEntryIds = sourceEntryIds == null ? List.of() : List.copyOf(sourceEntryIds);
            createdAt = Math.max(0L, createdAt);
        }
    }
}
