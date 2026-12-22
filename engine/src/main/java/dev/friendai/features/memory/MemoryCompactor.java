package dev.friendai.features.memory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Safe, deterministic compaction of a facts book. A merge keeps the newest and the distinct text, never touches a
 * promise, and never removes a fact without a non-blank replacement. The plan is a proposal; applying is the
 * caller's explicit act.
 */
public final class MemoryCompactor {
    public static final int DEFAULT_MAX_MERGES = 5;
    /** At most this many stale facts are scheduled by one plan, oldest first. */
    public static final int DEFAULT_MAX_STALE_CLEARS = 8;

    private MemoryCompactor() {}

    /** One replacement: the merged-away ids and the text that must survive in their place. */
    public record Merge(List<Integer> ids, Category category, Subject subject, String text, String reason) {
        public Merge {
            ids = List.copyOf(ids);
        }
    }

    /** One stale inferred fact that compaction may drop without a replacement, with why it decayed. */
    public record Stale(int id, Category category, String text, String reason) {}

    public record Plan(List<Merge> merges, List<Stale> stale, int before, int after) {
        public Plan {
            merges = List.copyOf(merges);
            stale = List.copyOf(stale);
        }

        public Plan(List<Merge> merges, int before, int after) {
            this(merges, List.of(), before, after);
        }

        public boolean empty() {
            return merges.isEmpty() && stale.isEmpty();
        }
    }

    public record Applied(
            int added,
            int removed,
            List<Integer> newIds,
            List<Merge> applied,
            List<Merge> skipped,
            List<Stale> cleared,
            int before,
            int after) {
        public Applied {
            newIds = List.copyOf(newIds);
            applied = List.copyOf(applied);
            skipped = List.copyOf(skipped);
            cleared = List.copyOf(cleared);
        }
    }

    public static Plan plan(
            MemoryBook book, UUID owner, Subject filter, MemoryLimits limits, boolean ownerRequested, int maxMerges) {
        return plan(book, owner, filter, limits, ownerRequested, maxMerges, 0L);
    }

    /**
     * Plans safe merges plus bounded deterministic stale clears for {@code now}. Only expired perishable facts
     * (PLACE/NOTE, and inferred PREFERENCE) qualify; promises are never touched and owner-authored facts require
     * {@code ownerRequested}.
     */
    public static Plan plan(
            MemoryBook book,
            UUID owner,
            Subject filter,
            MemoryLimits limits,
            boolean ownerRequested,
            int maxMerges,
            long now) {
        List<Fact> facts = book.allFacts().stream()
                .filter(fact -> filter == null || fact.subject().equals(filter))
                .sorted(Comparator.comparingInt(Fact::id))
                .toList();
        int before = facts.size();
        Set<Integer> claimed = new HashSet<>();
        List<Merge> merges = new ArrayList<>();
        int cap = Math.max(1, Math.min(DEFAULT_MAX_MERGES, maxMerges));

        Map<String, List<Fact>> groups = new LinkedHashMap<>();
        for (Fact fact : facts) {
            groups.computeIfAbsent(fact.subject().key() + "|" + fact.category().name(), key -> new ArrayList<>())
                    .add(fact);
        }
        for (List<Fact> group : groups.values()) {
            if (merges.size() >= cap) {
                break;
            }
            merges.addAll(exactDuplicates(group, owner, limits, ownerRequested, claimed, cap - merges.size()));
        }
        for (List<Fact> group : groups.values()) {
            if (merges.size() >= cap) {
                break;
            }
            merges.addAll(supersededNotes(group, owner, limits, ownerRequested, claimed, cap - merges.size()));
        }
        List<Stale> stale = staleClears(book, owner, filter, ownerRequested, claimed, now);
        int after = before;
        for (Merge merge : merges) {
            after -= merge.ids().size() - 1;
        }
        after -= stale.size();
        return new Plan(merges, stale, before, Math.max(0, after));
    }

    /** True when any subject book has reached the configured full share. */
    public static boolean atThreshold(MemoryBook book, UUID owner, MemoryLimits limits, int compactAtPercent) {
        if (book == null || limits == null) {
            return false;
        }
        int percent = Math.max(1, Math.min(100, compactAtPercent));
        Map<Subject, Integer> counts = new LinkedHashMap<>();
        for (Fact fact : book.allFacts()) {
            counts.merge(fact.subject(), 1, Integer::sum);
        }
        for (Map.Entry<Subject, Integer> entry : counts.entrySet()) {
            int max = entry.getKey() instanceof Subject.World ? limits.maxWorldFacts() : limits.maxFactsPerPlayer();
            int threshold = Math.max(1, Math.min(max, (int) Math.ceil(max * percent / 100.0)));
            if (entry.getValue() >= threshold) {
                return true;
            }
        }
        return false;
    }

    /**
     * The plan an automatic compaction runs at the configured threshold. It only drops stale facts no owner
     * authored (and never promises), so it is safe without a separate owner request; a book below the threshold or
     * with no stale fact yields an empty plan.
     */
    public static Plan autoPlan(MemoryBook book, UUID owner, MemoryLimits limits, long now, int compactAtPercent) {
        if (!atThreshold(book, owner, limits, compactAtPercent)) {
            return new Plan(
                    List.of(),
                    List.of(),
                    book == null ? 0 : book.allFacts().size(),
                    book == null ? 0 : book.allFacts().size());
        }
        Set<Integer> claimed = new HashSet<>();
        int before = book.allFacts().size();
        List<Stale> stale = staleClears(book, owner, null, false, claimed, now);
        return new Plan(List.of(), stale, before, Math.max(0, before - stale.size()));
    }

    private static List<Stale> staleClears(
            MemoryBook book, UUID owner, Subject filter, boolean ownerRequested, Set<Integer> claimed, long now) {
        if (now <= 0L || book == null) {
            return List.of();
        }
        List<Fact> candidates = new ArrayList<>();
        for (Fact fact : book.allFacts()) {
            if (filter != null && !fact.subject().equals(filter)) {
                continue;
            }
            if (claimed.contains(fact.id()) || !decayable(fact, owner, ownerRequested, now)) {
                continue;
            }
            candidates.add(fact);
        }
        candidates.sort(Comparator.comparingLong(Fact::createdAt).thenComparingInt(Fact::id));
        int cap = Math.min(DEFAULT_MAX_STALE_CLEARS, candidates.size());
        List<Stale> stale = new ArrayList<>(cap);
        for (int i = 0; i < cap; i++) {
            Fact fact = candidates.get(i);
            claimed.add(fact.id());
            String reason =
                    fact.category() == Category.PREFERENCE ? "stale inferred preference" : "stale inferred observation";
            stale.add(new Stale(fact.id(), fact.category(), fact.text(), reason));
        }
        return stale;
    }

    private static boolean decayable(Fact fact, UUID owner, boolean ownerRequested, long now) {
        if (fact == null || fact.category() == Category.PROMISE || fact.category() == Category.PROFILE) {
            return false;
        }
        boolean ownerAuthored =
                fact.source() != Fact.Source.INFERRED && owner != null && owner.equals(fact.authorUuid());
        if (ownerAuthored && !ownerRequested) {
            return false;
        }
        if (fact.category() == Category.PREFERENCE) {
            return !ownerAuthored
                    && fact.createdAt() > 0
                    && now - fact.createdAt() >= FactProvenance.STALE_AFTER_MILLIS;
        }
        return FactProvenance.expired(fact, now);
    }

    /**
     * Applies a plan. Every replacement reuses the newest fact's text, so {@link MemoryBook#addFact} updates that
     * fact in place (the duplicate path) instead of hitting the full cap; only then are the other ids removed.
     * A merge that cannot be applied is skipped and reported, never half-applied.
     */
    public static Applied apply(
            MemoryBook book, Plan plan, UUID authorUuid, String authorName, long now, MemoryLimits limits) {
        int before = book.allFacts().size();
        int added = 0;
        int removed = 0;
        List<Integer> newIds = new ArrayList<>();
        List<Merge> applied = new ArrayList<>();
        List<Merge> skipped = new ArrayList<>();
        List<Stale> cleared = new ArrayList<>();
        for (Stale stale : plan.stale()) {
            if (book.removeFact(stale.id())) {
                cleared.add(stale);
                removed++;
            }
        }
        for (Merge merge : plan.merges()) {
            Fact replacement;
            try {
                // A merge keeps the strongest provenance of what it replaces: it never promotes an inferred fact to
                // direct just because the compactor wrote the replacement.
                Fact.Source source = Fact.Source.INFERRED;
                for (int id : merge.ids()) {
                    Fact existing = book.fact(id).orElse(null);
                    if (existing != null && existing.source() == Fact.Source.DIRECT) {
                        source = Fact.Source.DIRECT;
                        break;
                    }
                }
                replacement = book.addFact(
                        merge.subject(), merge.category(), merge.text(), authorUuid, authorName, now, limits, source);
            } catch (RuntimeException e) {
                skipped.add(merge);
                continue;
            }
            added++;
            newIds.add(replacement.id());
            applied.add(merge);
            for (int id : merge.ids()) {
                if (id != replacement.id() && book.removeFact(id)) {
                    removed++;
                }
            }
        }
        return new Applied(
                added,
                removed,
                newIds,
                applied,
                skipped,
                cleared,
                before,
                book.allFacts().size());
    }

    private static List<Merge> exactDuplicates(
            List<Fact> group, UUID owner, MemoryLimits limits, boolean ownerRequested, Set<Integer> claimed, int room) {
        if (room < 1 || group.isEmpty() || group.get(0).category() == Category.PROMISE) {
            return List.of();
        }
        Map<String, List<Fact>> byText = new LinkedHashMap<>();
        for (Fact fact : group) {
            byText.computeIfAbsent(normalize(fact.text()), key -> new ArrayList<>())
                    .add(fact);
        }
        List<Merge> merges = new ArrayList<>();
        for (List<Fact> same : byText.values()) {
            if (merges.size() >= room) {
                break;
            }
            List<Fact> fresh =
                    same.stream().filter(fact -> !claimed.contains(fact.id())).toList();
            if (fresh.size() < 2 || !allowed(fresh, owner, ownerRequested, limits)) {
                continue;
            }
            Fact newest = fresh.get(fresh.size() - 1);
            List<Integer> ids = fresh.stream().map(Fact::id).toList();
            claimed.addAll(ids);
            merges.add(
                    new Merge(ids, newest.category(), newest.subject(), newest.text(), "same text, kept the newest"));
        }
        return merges;
    }

    private static List<Merge> supersededNotes(
            List<Fact> group, UUID owner, MemoryLimits limits, boolean ownerRequested, Set<Integer> claimed, int room) {
        if (room < 1 || group.isEmpty() || group.get(0).category() != Category.NOTE) {
            return List.of();
        }
        List<Merge> merges = new ArrayList<>();
        for (int i = 0; i < group.size() && merges.size() < room; i++) {
            Fact older = group.get(i);
            if (claimed.contains(older.id())) {
                continue;
            }
            for (int j = i + 1; j < group.size(); j++) {
                Fact newer = group.get(j);
                if (claimed.contains(newer.id())) {
                    continue;
                }
                Set<String> olderTokens = tokens(older.text());
                Set<String> newerTokens = tokens(newer.text());
                boolean superseded = !olderTokens.isEmpty() && newerTokens.containsAll(olderTokens);
                boolean near = jaccard(olderTokens, newerTokens) >= 0.85;
                if (!superseded && !near) {
                    continue;
                }
                Fact keep = newer;
                List<Integer> ids = List.of(older.id(), newer.id());
                if (!allowed(List.of(older, newer), owner, ownerRequested, limits)) {
                    continue;
                }
                claimed.addAll(ids);
                merges.add(new Merge(
                        ids,
                        keep.category(),
                        keep.subject(),
                        keep.text(),
                        superseded ? "superseded by a newer note" : "near-duplicate note"));
                break;
            }
        }
        return merges;
    }

    /** A merge must not remove a fact the owner authored when the owner did not ask for it. */
    private static boolean allowed(List<Fact> facts, UUID owner, boolean ownerRequested, MemoryLimits limits) {
        if (!ownerRequested) {
            for (Fact fact : facts) {
                if (fact.authorUuid() != null && fact.authorUuid().equals(owner)) {
                    return false;
                }
            }
        }
        for (Fact fact : facts) {
            if (fact.text().isBlank() || fact.text().length() > limits.maxFactChars()) {
                return false;
            }
        }
        return true;
    }

    private static Set<String> tokens(String text) {
        Set<String> tokens = new LinkedHashSet<>();
        for (String token : normalize(text).split(" ")) {
            if (!token.isBlank()) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private static double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) {
            return 0;
        }
        Set<String> union = new HashSet<>(a);
        union.addAll(b);
        Set<String> intersection = new HashSet<>(a);
        intersection.retainAll(b);
        return (double) intersection.size() / union.size();
    }

    private static String normalize(String text) {
        return MemoryBook.duplicateKey(text);
    }
}
