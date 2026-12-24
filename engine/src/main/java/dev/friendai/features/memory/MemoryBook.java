package dev.friendai.features.memory;

import dev.friendai.foundation.social.BondState;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Everything one owner's companion remembers: player records with trust, facts about players and the
 * world, and the owner's food rules. Pure Java; the store decides when to persist.
 */
public final class MemoryBook {
    private final Map<UUID, PlayerRecord> players = new LinkedHashMap<>();
    private final TreeMap<Integer, Fact> facts = new TreeMap<>();
    /** Small bounded set of inferred facts awaiting the owner's review; never read by prompts or retrieval. */
    private final TreeMap<Integer, PendingFact> pendingFacts = new TreeMap<>();

    public static final int MAX_PENDING_FACTS = 8;
    /**
     * The owner's bond with the companion, keyed by the owner so a guest or another player never reads it. Only the
     * server writes it; the book just remembers it.
     */
    private final Map<UUID, BondState> bonds = new LinkedHashMap<>();

    private final Map<UUID, dev.friendai.foundation.social.HappeningJournal> journals = new LinkedHashMap<>();
    private final Map<UUID, dev.friendai.foundation.social.Traits> traits = new LinkedHashMap<>();
    /** Per-companion manner, so siblings under one owner develop independently; keyed by permanent identity. */
    private final Map<dev.friendai.foundation.companion.CompanionId, dev.friendai.foundation.social.Traits>
            companionTraits = new LinkedHashMap<>();
    /** Bounded verified work experience per permanent companion identity. */
    private final Map<
                    dev.friendai.foundation.companion.CompanionId,
                    dev.friendai.agent.coordination.WorkExperience.Experience>
            companionExperience = new LinkedHashMap<>();
    /** Item id to allowed: true when the owner allowed a food the companion refuses by default, false to ban one. */
    private final TreeMap<String, Boolean> foodRules = new TreeMap<>();
    /**
     * Derived retrieval vectors per owner. A cache beside the facts, never a source of truth: it is only read while it
     * matches the current facts and is dropped as soon as one is added, edited or forgotten.
     */
    private final Map<UUID, dev.friendai.features.memory.retrieval.RetrievalIndex> retrievalIndexes =
            new LinkedHashMap<>();
    /** This book belongs to one owner; the cap only guards against a caller storing an index for others. */
    private static final int MAX_RETRIEVAL_OWNERS = 4;

    private int nextId = 1;
    private int nextPendingId = 1;
    private long revision;
    private boolean dirty;
    /** Derived indexes are notified at the mutation itself, so erased text leaves memory before the next prompt. */
    private final List<Runnable> factsChanged = new ArrayList<>(1);

    /** Changes on every mutation; the menu compares it with the last revision it sent. Not persisted. */
    public long revision() {
        return revision;
    }

    public Optional<PlayerRecord> player(UUID uuid) {
        return Optional.ofNullable(players.get(uuid));
    }

    /** The language the owner writes in, once it was learned from their own messages. */
    public Optional<String> ownerLanguage(UUID uuid) {
        return Optional.ofNullable(players.get(uuid)).map(PlayerRecord::language);
    }

    /**
     * Stores the owner's language on an existing record.
     *
     * @return whether the stored value changed
     */
    public boolean setOwnerLanguage(UUID uuid, String language) {
        PlayerRecord existing = players.get(uuid);
        if (existing == null) {
            return false;
        }
        String normalized = language == null || language.isBlank() ? null : language.strip();
        if (java.util.Objects.equals(existing.language(), normalized)) {
            return false;
        }
        players.put(
                uuid, new PlayerRecord(uuid, existing.lastName(), existing.trusted(), existing.lastSeen(), normalized));
        dirty = true;
        revision++;
        return true;
    }

    /** Case-insensitive name lookup; among records sharing the name the most recently seen wins. */
    public Optional<PlayerRecord> findByName(String name) {
        if (name == null) {
            return Optional.empty();
        }
        String needle = name.toLowerCase(Locale.ROOT);
        return players.values().stream()
                .filter(p -> p.lastName() != null
                        && p.lastName().toLowerCase(Locale.ROOT).equals(needle))
                .max(Comparator.comparingLong(PlayerRecord::lastSeen));
    }

    /** All records, in insertion order. */
    public List<PlayerRecord> players() {
        return List.copyOf(players.values());
    }

    /** Creates a record if the player is unknown, otherwise refreshes the name. Trust and lastSeen are kept. */
    public void ensurePlayer(UUID uuid, String name) {
        PlayerRecord existing = players.get(uuid);
        if (existing == null) {
            players.put(uuid, new PlayerRecord(uuid, name, false, 0));
            dirty = true;
            revision++;
            return;
        }
        if (name != null && !name.equals(existing.lastName())) {
            players.put(
                    uuid, new PlayerRecord(uuid, name, existing.trusted(), existing.lastSeen(), existing.language()));
            dirty = true;
            revision++;
        }
    }

    /** Records that the player spoke to the companion. Trust and the learned language are kept. */
    public void touch(UUID uuid, String name, long now) {
        PlayerRecord existing = players.get(uuid);
        boolean trusted = existing != null && existing.trusted();
        players.put(uuid, new PlayerRecord(uuid, name, trusted, now, existing == null ? null : existing.language()));
        dirty = true;
        revision++;
    }

    /** Creates or updates the record. Returns whether the trust flag actually changed. */
    public boolean setTrusted(UUID uuid, String name, boolean trusted, long now) {
        PlayerRecord existing = players.get(uuid);
        if (existing != null && existing.trusted() == trusted) {
            if (name != null && !name.equals(existing.lastName())) {
                players.put(uuid, new PlayerRecord(uuid, name, trusted, existing.lastSeen(), existing.language()));
                dirty = true;
                revision++;
            }
            return false;
        }
        long lastSeen = existing == null ? now : existing.lastSeen();
        players.put(
                uuid, new PlayerRecord(uuid, name, trusted, lastSeen, existing == null ? null : existing.language()));
        dirty = true;
        revision++;
        return true;
    }

    public boolean isTrusted(UUID uuid) {
        PlayerRecord record = players.get(uuid);
        return record != null && record.trusted();
    }

    /** Trusted players, sorted by name. */
    public List<PlayerRecord> trusted() {
        return players.values().stream()
                .filter(PlayerRecord::trusted)
                .sorted(Comparator.comparing(PlayerRecord::lastName, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    /** The owner's rule for one food: true if allowed, false if forbidden; empty when the default applies. */
    public Optional<Boolean> foodRule(String itemId) {
        return Optional.ofNullable(foodRules.get(itemId));
    }

    /** Every food rule, sorted by item id. */
    public Map<String, Boolean> foodRules() {
        return Collections.unmodifiableMap(new TreeMap<>(foodRules));
    }

    /** Sets or replaces the rule for one food. Returns whether the stored value changed. */
    public boolean setFoodRule(String itemId, boolean allowed) {
        checkItemId(itemId);
        Boolean previous = foodRules.put(itemId, allowed);
        if (previous != null && previous == allowed) {
            return false;
        }
        dirty = true;
        revision++;
        return true;
    }

    /** Removes the rule for one food, so the default applies again. Returns whether a rule was removed. */
    public boolean clearFoodRule(String itemId) {
        checkItemId(itemId);
        if (foodRules.remove(itemId) == null) {
            return false;
        }
        dirty = true;
        revision++;
        return true;
    }

    private static void checkItemId(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            throw new IllegalArgumentException("A food rule needs an item id.");
        }
    }

    /**
     * The owner's bond with the companion. Empty until the first deed is saved, and empty for anyone who is not the
     * owner: a guest has no bond of their own.
     */
    public Optional<BondState> bond(UUID owner) {
        return Optional.ofNullable(bonds.get(owner));
    }

    /**
     * Stores or replaces the owner's bond. A null state forgets it, which is what a reset does; the revision only
     * moves when the stored value actually changes, so a save loop that re-stores the same snapshot stays quiet.
     */
    public void putBond(UUID owner, BondState state) {
        if (owner == null) {
            throw new IllegalArgumentException("A bond needs an owner id.");
        }
        BondState previous = state == null ? bonds.remove(owner) : bonds.put(owner, state);
        if (!Objects.equals(previous, state)) {
            dirty = true;
            revision++;
        }
    }

    /** Every stored bond, in insertion order. Package-private: the record codec is the only writer. */
    Map<UUID, BondState> bonds() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(bonds));
    }

    /** The owner's happenings journal; empty until something worth mentioning happens. */
    public dev.friendai.foundation.social.HappeningJournal journal(UUID owner) {
        if (owner == null) {
            throw new IllegalArgumentException("A journal needs an owner id.");
        }
        return journals.computeIfAbsent(owner, ignored -> new dev.friendai.foundation.social.HappeningJournal());
    }

    /** Records one happening for the owner; a repeated key replaces the older entry instead of growing the journal. */
    public void recordHappening(UUID owner, dev.friendai.foundation.social.Happening happening) {
        if (happening == null) {
            return;
        }
        journal(owner).add(happening);
        dirty = true;
        revision++;
    }

    /** The owner's drifted manner, neutral until something moves it. */
    public dev.friendai.foundation.social.Traits traits(UUID owner) {
        return traits.getOrDefault(owner, dev.friendai.foundation.social.Traits.NEUTRAL);
    }

    /** Stores the owner's manner; the revision only moves when the value actually changes. */
    public void setTraits(UUID owner, dev.friendai.foundation.social.Traits next) {
        if (owner == null || next == null) {
            return;
        }
        var previous = traits.put(owner, next);
        if (!next.equals(previous)) {
            dirty = true;
            revision++;
        }
    }

    /** Every owner's manner, in insertion order. Package-private: the record codec is the only writer. */
    Map<UUID, dev.friendai.foundation.social.Traits> traits() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(traits));
    }

    /** The saved independent manner of one companion, empty when it has never been stored. */
    public java.util.Optional<dev.friendai.foundation.social.Traits> companionTraits(
            dev.friendai.foundation.companion.CompanionId companion) {
        return companion == null
                ? java.util.Optional.empty()
                : java.util.Optional.ofNullable(companionTraits.get(companion));
    }

    /** Stores one companion's independent manner; only a real change marks the book dirty. */
    public void setCompanionTraits(
            dev.friendai.foundation.companion.CompanionId companion, dev.friendai.foundation.social.Traits next) {
        if (companion == null || next == null) {
            return;
        }
        var previous = companionTraits.put(companion, next);
        if (!next.equals(previous)) {
            dirty = true;
            revision++;
        }
    }

    /** The saved work experience of one companion, empty when it has not earned any. */
    public dev.friendai.agent.coordination.WorkExperience.Experience companionExperience(
            dev.friendai.foundation.companion.CompanionId companion) {
        if (companion == null) return dev.friendai.agent.coordination.WorkExperience.EMPTY;
        return companionExperience.getOrDefault(companion, dev.friendai.agent.coordination.WorkExperience.EMPTY);
    }

    /**
     * Drops the individual traits and work experience of a companion whose roster identity was retired. The
     * tombstone stays in the roster so stale bodies can never revive the identity; only the personal growth maps
     * are released, keeping repeated create/retire churn from growing the owner's bounded memory record forever.
     */
    public void clearCompanionData(dev.friendai.foundation.companion.CompanionId companion) {
        if (companion == null) return;
        boolean changed = companionTraits.remove(companion) != null;
        changed |= companionExperience.remove(companion) != null;
        if (changed) {
            dirty = true;
            revision++;
        }
    }

    /** Stores one companion's bounded work experience; only a real change marks the book dirty. */
    public void setCompanionExperience(
            dev.friendai.foundation.companion.CompanionId companion,
            dev.friendai.agent.coordination.WorkExperience.Experience next) {
        if (companion == null) return;
        var value = next == null ? dev.friendai.agent.coordination.WorkExperience.EMPTY : next;
        var previous =
                value.empty() ? companionExperience.remove(companion) : companionExperience.put(companion, value);
        if (!value.equals(previous == null ? dev.friendai.agent.coordination.WorkExperience.EMPTY : previous)) {
            dirty = true;
            revision++;
        }
    }

    Map<dev.friendai.foundation.companion.CompanionId, dev.friendai.agent.coordination.WorkExperience.Experience>
            companionExperience() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(companionExperience));
    }

    /** Every companion's manner, in insertion order. Package-private: the record codec is the only writer. */
    Map<dev.friendai.foundation.companion.CompanionId, dev.friendai.foundation.social.Traits> companionTraits() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(companionTraits));
    }

    /** Every journal, in insertion order. Package-private: the record codec is the only writer. */
    Map<UUID, dev.friendai.foundation.social.HappeningJournal> journals() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(journals));
    }

    /**
     * The owner's derived retrieval index, but only while it still covers exactly the facts in this book. A derived
     * index is a cache, not a source of truth: an add, edit or forget moves the digest, so the stale index is dropped
     * here and rebuilt on demand, and a forgotten fact's vectors never reach disk.
     */
    public Optional<dev.friendai.features.memory.retrieval.RetrievalIndex> retrievalIndex(UUID owner) {
        if (owner == null) {
            return Optional.empty();
        }
        var index = retrievalIndexes.get(owner);
        if (index == null) {
            return Optional.empty();
        }
        if (!index.matchesFacts(retrievalFactsDigest())) {
            retrievalIndexes.remove(owner);
            return Optional.empty();
        }
        return Optional.of(index);
    }

    /**
     * Stores the derived index for one owner, or forgets it when {@code index} is null. An index that does not match
     * the current facts is refused rather than stored, and the revision moves only when the stored value changed, so a
     * reader that rebuilds the same index twice does not make the book look dirty forever.
     *
     * @return whether the stored value changed
     */
    public boolean putRetrievalIndex(UUID owner, dev.friendai.features.memory.retrieval.RetrievalIndex index) {
        if (owner == null) {
            return false;
        }
        if (index == null) {
            return retrievalIndexes.remove(owner) != null;
        }
        if (!index.matchesFacts(retrievalFactsDigest())) {
            return false;
        }
        var previous = retrievalIndexes.put(owner, index);
        while (retrievalIndexes.size() > MAX_RETRIEVAL_OWNERS) {
            retrievalIndexes.remove(retrievalIndexes.keySet().iterator().next());
        }
        if (index.equals(previous)) {
            return false;
        }
        dirty = true;
        revision++;
        return true;
    }

    /** The indexes still matching the facts, keyed by owner. Package-private: the record codec is the only writer. */
    Map<UUID, dev.friendai.features.memory.retrieval.RetrievalIndex> retrievalIndexes() {
        long facts = retrievalFactsDigest();
        Map<UUID, dev.friendai.features.memory.retrieval.RetrievalIndex> fresh = new LinkedHashMap<>();
        retrievalIndexes.forEach((owner, index) -> {
            if (index.matchesFacts(facts)) {
                fresh.put(owner, index);
            }
        });
        return Collections.unmodifiableMap(fresh);
    }

    /** The digest of the bounded fact set an index may cover: ascending id, capped like the index itself. */
    private long retrievalFactsDigest() {
        List<dev.friendai.features.memory.retrieval.RetrievalIndex.Source> sources = new ArrayList<>();
        for (Fact fact : facts.values()) {
            if (sources.size() == dev.friendai.features.memory.retrieval.RetrievalIndex.MAX_ENTRIES) {
                break;
            }
            sources.add(new dev.friendai.features.memory.retrieval.RetrievalIndex.Source(fact.id(), fact.text()));
        }
        return dev.friendai.features.memory.retrieval.RetrievalIndex.digest(sources);
    }

    public Optional<Fact> fact(int id) {
        return Optional.ofNullable(facts.get(id));
    }

    /** Active facts about one subject, ascending id; superseded preferences are excluded unless history is asked for. */
    public List<Fact> facts(Subject subject) {
        return facts.values().stream()
                .filter(f -> f.subject().equals(subject) && f.active())
                .toList();
    }

    /** Every active fact, ascending id. */
    public List<Fact> activeFacts() {
        return facts.values().stream().filter(Fact::active).toList();
    }

    /** Every fact, active or superseded, ascending id: for forget, compaction and history, never for a prompt. */
    public List<Fact> allFacts() {
        return List.copyOf(facts.values());
    }

    /** The superseded facts about one subject, oldest first, for the audit and "you used to prefer" answers. */
    public List<Fact> history(Subject subject) {
        return facts.values().stream()
                .filter(f -> f.subject().equals(subject) && !f.active())
                .toList();
    }

    /** Pending inferred facts awaiting owner approval, oldest first; outside all active retrieval and prompts. */
    public List<PendingFact> pendingFacts() {
        return List.copyOf(pendingFacts.values());
    }

    public Optional<PendingFact> pendingFact(int id) {
        return Optional.ofNullable(pendingFacts.get(id));
    }

    /**
     * Stages one inferred conversational fact for review after the same text validation as a stored fact, bounded to
     * {@link #MAX_PENDING_FACTS}; a duplicate of an existing or pending fact is skipped and returns empty.
     */
    public Optional<PendingFact> stagePendingFact(
            Category category, String text, List<Long> sourceEntryIds, long now, MemoryLimits limits) {
        if (category == null) throw new IllegalArgumentException("a pending fact needs a category");
        String normalized = normalize(text);
        checkText(normalized, limits);
        String key = duplicateKey(normalized);
        if (facts.values().stream().anyMatch(fact -> duplicateKey(fact.text()).equals(key))) return Optional.empty();
        if (pendingFacts.values().stream()
                .anyMatch(fact -> duplicateKey(fact.text()).equals(key))) {
            return Optional.empty();
        }
        while (pendingFacts.size() >= MAX_PENDING_FACTS) {
            pendingFacts.pollFirstEntry();
        }
        PendingFact pending = new PendingFact(nextPendingId++, category, normalized, sourceEntryIds, now);
        pendingFacts.put(pending.id(), pending);
        dirty = true;
        revision++;
        return Optional.of(pending);
    }

    /** Approves one pending fact by its stable id through the ordinary fact validation path. */
    public Optional<Fact> approvePendingFact(int id, UUID owner, String ownerName, long now, MemoryLimits limits) {
        PendingFact pending = pendingFacts.get(id);
        if (pending == null) return Optional.empty();
        Fact fact = addFact(
                Subject.player(owner),
                pending.category(),
                pending.text(),
                owner,
                "conversation",
                now,
                limits,
                Fact.Source.INFERRED);
        pendingFacts.remove(id);
        dirty = true;
        revision++;
        return Optional.of(fact);
    }

    /** Rejects one pending fact by its stable id; false when it was already resolved or never existed. */
    public boolean rejectPendingFact(int id) {
        if (pendingFacts.remove(id) == null) return false;
        dirty = true;
        revision++;
        return true;
    }

    /** Drops every pending proposal, e.g. when the owner clears the transcript that was their only evidence. */
    public int clearPendingFacts() {
        int removed = pendingFacts.size();
        if (removed == 0) return 0;
        pendingFacts.clear();
        dirty = true;
        revision++;
        return removed;
    }

    /**
     * Adds a fact, or replaces the same subject's fact with the same text key (case, whitespace and punctuation
     * folded) in place. Throws {@link IllegalArgumentException} with a message written for the model.
     */
    public Fact addFact(
            Subject subject,
            Category category,
            String text,
            UUID authorUuid,
            String authorName,
            long now,
            MemoryLimits limits) {
        return addFact(subject, category, text, authorUuid, authorName, now, limits, Fact.Source.DIRECT);
    }

    /**
     * Adds a fact with its provenance. An exact duplicate is refreshed in place; a fact naming the same text keeps its
     * id. When a newer PREFERENCE supersedes an older active one of the same subject, the older is marked superseded by
     * the new one and stays for history: a direct statement is never overwritten by an inferred duplicate, and an
     * inferred preference never displaces a direct one it only rephrases.
     */
    public Fact addFact(
            Subject subject,
            Category category,
            String text,
            UUID authorUuid,
            String authorName,
            long now,
            MemoryLimits limits,
            Fact.Source source) {
        String normalized = normalize(text);
        checkText(normalized, limits);
        Fact.Source effectiveSource = source == null ? Fact.Source.DIRECT : source;
        String key = duplicateKey(normalized);
        Optional<Fact> duplicate = facts.values().stream()
                .filter(f ->
                        f.subject().equals(subject) && duplicateKey(f.text()).equals(key))
                .findFirst();
        if (duplicate.isPresent()) {
            Fact old = duplicate.get();
            // Remembering a retired preference again brings it back: the owner just said it, so keeping it superseded
            // would store an inactive fact and answer nothing. Provenance only rises, never silently drops from DIRECT
            // to INFERRED, so a later extraction cannot erase who really said it.
            Fact.Source keptSource = old.source() == Fact.Source.DIRECT ? Fact.Source.DIRECT : effectiveSource;
            Fact updated =
                    new Fact(old.id(), subject, category, normalized, authorUuid, authorName, now, keptSource, 0);
            facts.put(old.id(), updated);
            dirty = true;
            revision++;
            factsMutated();
            return updated;
        }
        int max = subject instanceof Subject.World ? limits.maxWorldFacts() : limits.maxFactsPerPlayer();
        if (facts(subject).size() >= max) {
            throw new MemoryLimitException(
                    MemoryLimitException.Kind.FULL,
                    "Memory about " + label(subject) + " is full (" + max + " facts). Forget something first.",
                    List.of(subject, max));
        }
        Fact fact = new Fact(nextId++, subject, category, normalized, authorUuid, authorName, now, effectiveSource, 0);
        facts.put(fact.id(), fact);
        dirty = true;
        revision++;
        factsMutated();
        return fact;
    }

    /**
     * Marks an older active fact of the same subject as superseded by {@code newerId}: the owner confirmed the newer
     * one replaces it (a changed preference, a corrected promise). The older fact stays for history but is no longer
     * active. Only a fact of the same subject is superseded, and a fact cannot supersede itself.
     */
    public boolean supersede(int olderId, int newerId) {
        Fact older = facts.get(olderId);
        Fact newer = facts.get(newerId);
        if (older == null || newer == null || olderId == newerId || !older.active() || !newer.active()) return false;
        if (!older.subject().equals(newer.subject())) return false;
        // A fact the companion inferred from a conversation cannot retire one the owner stated outright: an inference
        // is weaker evidence, and letting it win would erase what the owner actually said.
        if (older.source() == Fact.Source.DIRECT && newer.source() == Fact.Source.INFERRED) return false;
        facts.put(olderId, older.supersededBy(newerId));
        pruneHistory(older.subject());
        dirty = true;
        revision++;
        factsMutated();
        return true;
    }

    /**
     * At most {@link #MAX_HISTORY_PER_SUBJECT} superseded facts stay for one subject. The active cap does not count
     * history, so without this bound a repeatedly corrected preference grew the record and the saved file forever.
     */
    static final int MAX_HISTORY_PER_SUBJECT = 32;

    private void pruneHistory(Subject subject) {
        List<Fact> superseded = facts.values().stream()
                .filter(f -> f.subject().equals(subject) && !f.active())
                .sorted(java.util.Comparator.comparingInt(Fact::id).reversed())
                .toList();
        if (superseded.size() <= MAX_HISTORY_PER_SUBJECT) return;
        for (Fact old : superseded.subList(MAX_HISTORY_PER_SUBJECT, superseded.size())) {
            facts.remove(old.id());
        }
    }

    /**
     * Replaces a fact's category, text, author and time, keeping its id and subject. Editing a fact to its
     * own current text is allowed; another fact of the same subject with that text is a duplicate.
     */
    public Fact editFact(
            int id, Category category, String text, UUID authorUuid, String authorName, long now, MemoryLimits limits) {
        Fact existing = facts.get(id);
        if (existing == null) {
            throw new MemoryLimitException(
                    MemoryLimitException.Kind.NO_FACT, "There is no fact [" + id + "].", List.of(id));
        }
        String normalized = normalize(text);
        checkText(normalized, limits);
        String key = duplicateKey(normalized);
        Optional<Fact> duplicate = facts.values().stream()
                .filter(f -> f.id() != id
                        && f.subject().equals(existing.subject())
                        && duplicateKey(f.text()).equals(key))
                .findFirst();
        if (duplicate.isPresent()) {
            int otherId = duplicate.get().id();
            throw new MemoryLimitException(
                    MemoryLimitException.Kind.DUPLICATE,
                    "This is already remembered as [" + otherId + "].",
                    List.of(otherId));
        }
        // An edit changes the wording, not the fact's history: its provenance and the fact that superseded it are
        // preserved, so an edited inferred fact does not become a direct owner claim and a superseded one stays
        // retired.
        Fact updated = new Fact(
                id,
                existing.subject(),
                category,
                normalized,
                authorUuid,
                authorName,
                now,
                existing.source(),
                existing.supersededBy());
        facts.put(id, updated);
        dirty = true;
        revision++;
        factsMutated();
        return updated;
    }

    private static String normalize(String text) {
        return text == null ? "" : text.strip().replaceAll("\\s+", " ");
    }

    /**
     * The comparison key shared with compaction: lowercase with punctuation and runs of whitespace collapsed to
     * one space. Display text keeps its original punctuation; only duplicate detection folds it.
     */
    static String duplicateKey(String text) {
        return (text == null ? "" : text)
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ")
                .strip()
                .replaceAll("\\s+", " ");
    }

    private static void checkText(String normalized, MemoryLimits limits) {
        if (normalized.isBlank()) {
            throw new MemoryLimitException(MemoryLimitException.Kind.EMPTY, "Fact text is empty.", List.of());
        }
        if (normalized.length() > limits.maxFactChars()) {
            throw new MemoryLimitException(
                    MemoryLimitException.Kind.TOO_LONG,
                    "Fact is too long (" + normalized.length() + " chars, max " + limits.maxFactChars()
                            + "). Shorten it.",
                    List.of(normalized.length(), limits.maxFactChars()));
        }
    }

    public boolean removeFact(int id) {
        Fact removed = facts.remove(id);
        if (removed == null) {
            return false;
        }
        forgetLanguageIfMirrored(removed);
        dirty = true;
        revision++;
        factsMutated();
        return true;
    }

    /** Removes every fact about the subject and, for a player, the learned language. Returns the facts removed. */
    public int clearFacts(Subject subject) {
        // Every stored fact about the subject goes, including the superseded history: clearing is the owner asking to
        // forget a subject, and leaving retired rows behind kept them in the file and out of the active-fact cap.
        List<Fact> matching =
                facts.values().stream().filter(f -> f.subject().equals(subject)).toList();
        matching.forEach(f -> facts.remove(f.id()));
        boolean languageCleared = subject instanceof Subject.Player player && forgetLanguage(player.uuid());
        if (!matching.isEmpty() || languageCleared) {
            dirty = true;
            revision++;
            if (!matching.isEmpty()) factsMutated();
        }
        return matching.size();
    }

    /** Removes every fact and every learned language. The next id keeps growing, so old references never point at a new fact. */
    public int clearAllFacts() {
        int removed = facts.size();
        facts.clear();
        boolean languageCleared = false;
        for (PlayerRecord record : players.values()) {
            if (record.language() != null) {
                languageCleared = true;
                break;
            }
        }
        if (languageCleared) {
            players.replaceAll((uuid, record) -> record.language() == null
                    ? record
                    : new PlayerRecord(uuid, record.lastName(), record.trusted(), record.lastSeen(), null));
        }
        if (removed > 0 || languageCleared) {
            dirty = true;
            revision++;
            if (removed > 0) factsMutated();
        }
        return removed;
    }

    /** Forgetting the fact that mirrors the learned language forgets the language itself. */
    private void forgetLanguageIfMirrored(Fact fact) {
        if (fact.subject() instanceof Subject.Player player && AutoProfile.isLanguageFact(fact.text())) {
            forgetLanguage(player.uuid());
        }
    }

    /** @return whether a language was stored and is now gone */
    private boolean forgetLanguage(UUID uuid) {
        PlayerRecord existing = players.get(uuid);
        if (existing == null || existing.language() == null) {
            return false;
        }
        players.put(uuid, new PlayerRecord(uuid, existing.lastName(), existing.trusted(), existing.lastSeen(), null));
        return true;
    }

    private String label(Subject subject) {
        if (subject instanceof Subject.World) {
            return "the world";
        }
        UUID uuid = ((Subject.Player) subject).uuid();
        return player(uuid)
                .map(PlayerRecord::lastName)
                .filter(name -> name != null && !name.isBlank())
                .orElse("unknown player");
    }

    /**
     * Subscribes a derived index to fact changes; the returned handle unsubscribes and may be run twice. A listener
     * must not mutate this book.
     */
    public Runnable onFactsChanged(Runnable listener) {
        Objects.requireNonNull(listener);
        factsChanged.add(listener);
        return () -> factsChanged.remove(listener);
    }

    /**
     * Runs after a fact was added, edited, removed or cleared. The persisted derived index is dropped here rather than
     * on the next read, and every subscriber drops what its own facts no longer cover.
     */
    private void factsMutated() {
        retrievalIndexes.clear();
        if (factsChanged.isEmpty()) {
            return;
        }
        for (Runnable listener : List.copyOf(factsChanged)) {
            listener.run();
        }
    }

    public boolean isDirty() {
        return dirty;
    }

    public void markClean() {
        dirty = false;
    }

    public MemoryFile toFile() {
        MemoryFile file = new MemoryFile();
        file.nextId = nextId;
        file.nextPendingId = nextPendingId;
        for (PendingFact pending : pendingFacts.values()) {
            MemoryFile.PendingEntry entry = new MemoryFile.PendingEntry();
            entry.id = pending.id();
            entry.category = pending.category().name();
            entry.text = pending.text();
            entry.sourceEntryIds = new ArrayList<>(pending.sourceEntryIds());
            entry.createdAt = pending.createdAt();
            file.pending.add(entry);
        }
        for (Fact fact : facts.values()) {
            MemoryFile.FactEntry entry = new MemoryFile.FactEntry();
            entry.id = fact.id();
            entry.subject = fact.subject().key();
            entry.category = fact.category().name();
            entry.text = fact.text();
            entry.authorUuid =
                    fact.authorUuid() == null ? null : fact.authorUuid().toString();
            entry.authorName = fact.authorName();
            entry.createdAt = fact.createdAt();
            entry.source = fact.source().name();
            entry.supersededBy = fact.supersededBy();
            file.facts.add(entry);
        }
        for (PlayerRecord record : players.values()) {
            MemoryFile.PlayerEntry entry = new MemoryFile.PlayerEntry();
            entry.uuid = record.uuid().toString();
            entry.lastName = record.lastName();
            entry.trusted = record.trusted();
            entry.lastSeen = record.lastSeen();
            entry.language = record.language();
            file.players.add(entry);
        }
        foodRules.forEach((item, allowed) -> {
            MemoryFile.FoodRuleEntry entry = new MemoryFile.FoodRuleEntry();
            entry.item = item;
            entry.allowed = allowed;
            file.foodRules.add(entry);
        });
        return file;
    }

    /** Loads a file, skipping entries whose UUID is missing or unparsable. The result is clean. */
    public static MemoryBook fromFile(MemoryFile file) {
        MemoryBook book = new MemoryBook();
        if (file != null && file.players != null) {
            for (MemoryFile.PlayerEntry entry : file.players) {
                if (entry == null || entry.uuid == null) {
                    continue;
                }
                UUID uuid;
                try {
                    uuid = UUID.fromString(entry.uuid);
                } catch (IllegalArgumentException e) {
                    continue;
                }
                book.players.put(
                        uuid, new PlayerRecord(uuid, entry.lastName, entry.trusted, entry.lastSeen, entry.language));
            }
        }
        if (file != null && file.facts != null) {
            int maxId = 0;
            for (MemoryFile.FactEntry entry : file.facts) {
                if (entry == null || entry.id < 1) {
                    continue;
                }
                Subject subject = Subject.parse(entry.subject).orElse(null);
                Category category = Category.parse(entry.category).orElse(null);
                if (subject == null || category == null || entry.text == null || entry.text.isBlank()) {
                    continue;
                }
                UUID author = null;
                if (entry.authorUuid != null) {
                    try {
                        author = UUID.fromString(entry.authorUuid);
                    } catch (IllegalArgumentException e) {
                        // keep the fact, it just loses the link to its author
                    }
                }
                Fact.Source source = Fact.Source.DIRECT;
                if ("INFERRED".equalsIgnoreCase(entry.source)) source = Fact.Source.INFERRED;
                book.facts.put(
                        entry.id,
                        new Fact(
                                entry.id,
                                subject,
                                category,
                                entry.text,
                                author,
                                entry.authorName,
                                entry.createdAt,
                                source,
                                Math.max(0, entry.supersededBy)));
                maxId = Math.max(maxId, entry.id);
            }
            book.nextId = Math.max(file.nextId, maxId + 1);
        }
        if (file != null && file.foodRules != null) {
            for (MemoryFile.FoodRuleEntry entry : file.foodRules) {
                if (entry == null || entry.item == null || entry.item.isBlank()) {
                    continue;
                }
                book.foodRules.put(entry.item, entry.allowed);
            }
        }
        if (file != null && file.pending != null) {
            int maxPending = 0;
            for (MemoryFile.PendingEntry entry : file.pending) {
                if (entry == null || entry.id < 1) continue;
                Category category = Category.parse(entry.category).orElse(null);
                if (category == null || entry.text == null || entry.text.isBlank()) continue;
                book.pendingFacts.put(
                        entry.id,
                        new PendingFact(entry.id, category, entry.text, entry.sourceEntryIds, entry.createdAt));
                maxPending = Math.max(maxPending, entry.id);
            }
            book.nextPendingId = Math.max(Math.max(1, file.nextPendingId), maxPending + 1);
        }
        book.dirty = false;
        return book;
    }

    /**
     * Restores the monotonic persisted revision for an immutable target-format snapshot. The bonds arrive with the
     * snapshot rather than the file shape, and an owner id that no longer parses is skipped like a bad player entry.
     */
    public static MemoryBook fromRecord(MemoryRecord record) {
        MemoryBook book = fromFile(record.toFile());
        for (Map.Entry<String, List<dev.friendai.foundation.social.Happening>> entry :
                record.happenings().entrySet()) {
            UUID owner = parseUuid(entry.getKey());
            if (owner != null && entry.getValue() != null) {
                var journal = book.journals.computeIfAbsent(
                        owner, ignored -> new dev.friendai.foundation.social.HappeningJournal());
                // The record stores newest first; the journal already keeps that order when replayed oldest first.
                for (int i = entry.getValue().size() - 1; i >= 0; i--) {
                    journal.add(entry.getValue().get(i));
                }
            }
        }
        for (Map.Entry<String, dev.friendai.foundation.social.Traits> entry :
                record.traits().entrySet()) {
            UUID owner = parseUuid(entry.getKey());
            if (owner != null && entry.getValue() != null) {
                book.traits.put(owner, entry.getValue());
            }
        }
        for (Map.Entry<String, dev.friendai.foundation.social.Traits> entry :
                record.companionTraits().entrySet()) {
            dev.friendai.foundation.companion.CompanionId id = dev.friendai.foundation.companion.CompanionId.parse(
                            entry.getKey())
                    .orElse(null);
            if (id != null && entry.getValue() != null) {
                book.companionTraits.put(id, entry.getValue());
            }
        }
        for (Map.Entry<String, Map<String, Integer>> entry :
                record.companionExperience().entrySet()) {
            dev.friendai.foundation.companion.CompanionId id = dev.friendai.foundation.companion.CompanionId.parse(
                            entry.getKey())
                    .orElse(null);
            if (id != null && entry.getValue() != null && !entry.getValue().isEmpty()) {
                book.companionExperience.put(
                        id, dev.friendai.agent.coordination.WorkExperience.Experience.fromPersisted(entry.getValue()));
            }
        }
        for (Map.Entry<String, BondState> entry : record.bonds().entrySet()) {
            UUID owner = parseUuid(entry.getKey());
            if (owner != null && entry.getValue() != null) {
                book.bonds.put(owner, entry.getValue());
            }
        }
        // A derived index is restored only while it still covers the facts just loaded; a stale one is dropped, and
        // the next prompt rebuilds it. Its write bumps the revision, which is overwritten below by the stored one.
        for (Map.Entry<String, dev.friendai.features.memory.retrieval.RetrievalIndex> entry :
                record.retrieval().entrySet()) {
            UUID owner = parseUuid(entry.getKey());
            if (owner != null) {
                book.putRetrievalIndex(owner, entry.getValue());
            }
        }
        book.revision = Math.max(0, record.revision());
        book.dirty = false;
        return book;
    }

    private static UUID parseUuid(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
