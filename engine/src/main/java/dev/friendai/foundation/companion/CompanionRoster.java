package dev.friendai.foundation.companion;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The authoritative membership ledger for every owner's companions: who exists, in what lifecycle state, with
 * which name, and which one is the stable primary the legacy commands and packets resolve to.
 *
 * <p>A companion moves through exactly three states: {@link State#RESERVED} while a creation is in flight,
 * {@link State#PUBLISHED} once its body has been admitted, and {@link State#RETIRED} once dismissal has been
 * finalised. A reserved slot and a published slot both count against the owner's quota; a retired one does not.
 * Creation is the only transition that allocates a slot, so the reserve must happen before a body is spawned and
 * must be rolled back if the spawn is refused.
 *
 * <p>Pure on purpose: the Minecraft adapter persists this through {@code SavedData}, the protocol pages it, and the
 * engine tests pin its invariants without a world. It owns membership and the primary only; the per-companion
 * personal books (profile, transcript, bond, carry, anchor) live in their own stores and are keyed by
 * {@link CompanionId}.
 */
public final class CompanionRoster {
    /** The lifecycle of one registered slot. */
    public enum State {
        RESERVED,
        PUBLISHED,
        RETIRED
    }

    /** Why a creation was refused; exhaustive so every adapter can render a specific message. */
    public enum Refusal {
        NONE,
        LIMIT,
        NAME_TAKEN,
        ID_EXISTS,
        INVALID_NAME,
        READ_ONLY
    }

    /**
     * One registered companion.
     *
     * @param creationOrder the owner's stable ordering, so paging and primary promotion never depend on a clock
     * @param body the last admitted vanilla body; for a {@link State#RESERVED} entry it is the body the creation
     *     intends to insert, recorded before insertion so a callback from any other body is refused
     */
    public record Entry(
            CompanionId id, UUID owner, String name, State state, long creationOrder, Optional<UUID> body) {}

    /** The outcome of reserving a slot; a refusal carries no entry. */
    public record Admission(boolean admitted, Refusal refusal, CompanionId id, String reason) {
        static Admission ok(CompanionId id) {
            return new Admission(true, Refusal.NONE, id, "");
        }

        static Admission refused(Refusal refusal, CompanionId id, String reason) {
            return new Admission(false, refusal, id, reason);
        }

        /** A short, secret-free description for logs and tests. */
        public String describe() {
            return admitted ? "admitted " + id : "refused " + refusal + " for " + id;
        }
    }

    /** One page of an owner's roster in stable creation order, with a cursor for the next page. */
    public record Page(List<Entry> entries, Optional<CompanionId> next, boolean hasMore) {}

    /** One owner's slot count. */
    public record OwnerView(UUID owner, int counted, int published, int reserved, Optional<CompanionId> primary) {}

    private record Key(UUID owner, CompanionId id) {}

    private final Map<CompanionId, Entry> entries = new HashMap<>();
    /** Live (reserved or published) entries per owner, so active lookups never scan retired tombstones. */
    private final Map<UUID, Map<CompanionId, Entry>> active = new HashMap<>();
    /** Per owner, the creation counter and name index; creation order is dense and never reused. */
    private final Map<UUID, Long> nextCreationOrder = new HashMap<>();

    private final Map<UUID, Map<String, CompanionId>> names = new HashMap<>();
    private final Map<UUID, CompanionId> primary = new HashMap<>();

    private void store(Entry entry) {
        entries.put(entry.id(), entry);
        if (entry.state() == State.RETIRED) {
            Map<CompanionId, Entry> live = active.get(entry.owner());
            if (live != null) {
                live.remove(entry.id());
                if (live.isEmpty()) active.remove(entry.owner());
            }
        } else {
            active.computeIfAbsent(entry.owner(), ignored -> new HashMap<>()).put(entry.id(), entry);
        }
    }

    /** Reserves a slot with the default of no limit; see {@link #reserve(UUID, CompanionId, String, CompanionId, int)}. */
    public Admission reserve(UUID owner, CompanionId id, String name, CompanionId requestedId) {
        return reserve(owner, id, name, requestedId, 0);
    }

    /**
     * Reserves a slot for a creation about to be attempted. {@code cap} of 0 is unlimited, any positive number is
     * the maximum number of counted slots; lowering it below the current count never retires or rejects an
     * existing slot, it only blocks new ones.
     */
    public Admission reserve(UUID owner, CompanionId id, String name, CompanionId requestedId, int cap) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(id, "id");
        if (entries.containsKey(id)) {
            return Admission.refused(Refusal.ID_EXISTS, id, "identity already registered");
        }
        if (refuseOverCap(owner, cap)) {
            return Admission.refused(Refusal.LIMIT, id, "quota reached");
        }
        String normalized = normalize(name);
        if (normalized.isEmpty()) {
            return Admission.refused(Refusal.NAME_TAKEN, id, "empty name");
        }
        if (names.getOrDefault(owner, Map.of()).containsKey(normalized)) {
            return Admission.refused(Refusal.NAME_TAKEN, id, "name already reserved for this owner");
        }
        long order = nextCreationOrder.merge(owner, 1L, Long::sum) - 1;
        names.computeIfAbsent(owner, ignored -> new HashMap<>()).put(normalized, id);
        store(new Entry(id, owner, name, State.RESERVED, order, Optional.empty()));
        return Admission.ok(id);
    }

    /** Marks a reservation as having an admitted body; the first published entry becomes primary. */
    public void publish(CompanionId id, UUID body) {
        publish(id, body, false);
    }

    /**
     * Publishes a reservation, optionally only when the admitted body is the one the creation intended. The roster
     * records that expected body in the reservation, so a load callback from an unrelated body cannot complete a
     * half-finished creation; the regular path accepts any admitted body.
     */
    public void publish(CompanionId id, UUID body, boolean requireExpectedBody) {
        Entry current = entries.get(id);
        if (current == null || current.state() == State.RETIRED) {
            return;
        }
        if (requireExpectedBody
                && current.body().isPresent()
                && !current.body().get().equals(body)) {
            return;
        }
        Optional<UUID> bound = Optional.ofNullable(body);
        if (current.state() == State.PUBLISHED) {
            // A repeated publish (a duplicate load notification) is idempotent: it may refresh the body, never
            // steal the primary from a live one, and never allocates a second slot.
            if (bound.isPresent() && !bound.equals(current.body())) {
                store(withBody(current, bound));
            }
            return;
        }
        store(new Entry(
                current.id(), current.owner(), current.name(), State.PUBLISHED, current.creationOrder(), bound));
        primary.putIfAbsent(current.owner(), id);
    }

    /**
     * Makes one live companion its owner's primary, which is the leader the owner's crew and legacy owner-keyed
     * callers resolve to. An unknown or retired identity is ignored.
     *
     * @return true when the primary actually changed
     */
    public boolean promote(CompanionId id) {
        Entry current = id == null ? null : entries.get(id);
        if (current == null || current.state() != State.PUBLISHED) {
            return false;
        }
        CompanionId held = primary.get(current.owner());
        if (id.equals(held)) {
            return false;
        }
        primary.put(current.owner(), id);
        return true;
    }

    /**
     * Applies a leader selection restored from storage after the entries are in place. Only a live entry of the same
     * owner is accepted, so a stale or foreign row can never hand leadership to the wrong companion.
     */
    public void restoreLeader(UUID owner, CompanionId id) {
        if (owner == null || id == null) {
            return;
        }
        Entry current = entries.get(id);
        if (current == null || !current.owner().equals(owner) || current.state() != State.PUBLISHED) {
            return;
        }
        primary.put(owner, id);
    }

    /** Records the current vanilla body of a published companion after a respawn or dimension change. */
    public void bindBody(CompanionId id, UUID body) {
        Entry current = entries.get(id);
        if (current == null || current.state() == State.RETIRED) {
            return;
        }
        store(withBody(current, Optional.ofNullable(body)));
    }

    /** Finalises a dismissal: the identity is retired once, the slot and the name are released. */
    public void retire(CompanionId id) {
        Entry current = entries.get(id);
        if (current == null || current.state() == State.RETIRED) {
            return;
        }
        store(new Entry(current.id(), current.owner(), "", State.RETIRED, current.creationOrder(), Optional.empty()));
        names.getOrDefault(current.owner(), Map.of()).remove(normalize(current.name()));
        UUID owner = current.owner();
        if (current.id().equals(primary.get(owner))) {
            Optional<CompanionId> promoted = oldestPublished(owner);
            promoted.ifPresentOrElse(promotedId -> primary.put(owner, promotedId), () -> primary.remove(owner));
        }
    }

    /**
     * Records the vanilla body a reservation intends to insert, before insertion runs.
     *
     * <p>Creation knows the body's identity before the world accepts it, so the roster can hold that expectation
     * from the start: a load callback from any other body is then refused by {@link #publish(CompanionId, UUID,
     * boolean)} instead of completing the creation by coincidence.
     */
    public void expectBody(CompanionId id, UUID body) {
        Entry current = entries.get(id);
        if (current == null || current.state() != State.RESERVED) {
            return;
        }
        store(withBody(current, Optional.ofNullable(body)));
    }

    /** Rolls back a reservation whose spawn was refused; the slot and the name become free again. */
    public void rollback(CompanionId id) {
        Entry current = entries.get(id);
        if (current == null || current.state() == State.PUBLISHED) {
            return;
        }
        entries.remove(id);
        Map<CompanionId, Entry> live = active.get(current.owner());
        if (live != null) {
            live.remove(id);
            if (live.isEmpty()) active.remove(current.owner());
        }
        names.getOrDefault(current.owner(), Map.of()).remove(normalize(current.name()));
    }

    /** Imports the pre-roster primary once, using its deterministic identity; later calls are no-ops. */
    public void importLegacy(UUID owner, CompanionId legacy, String name) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(legacy, "legacy");
        if (entries.containsKey(legacy)) {
            return;
        }
        long order = nextCreationOrder.merge(owner, 1L, Long::sum) - 1;
        names.computeIfAbsent(owner, ignored -> new HashMap<>()).put(normalize(name), legacy);
        store(new Entry(legacy, owner, name, State.PUBLISHED, order, Optional.empty()));
        primary.putIfAbsent(owner, legacy);
    }

    /**
     * Makes sure an admitted body has a published roster row, creating one when the body's save predates the roster.
     *
     * <p>This is the load-time reconciliation: a body that loads from an old world (or from a save whose roster
     * write never completed) is admitted under its identity and gets exactly one row. A row already present is left
     * untouched, which keeps a duplicate load notification idempotent. Only a body the registry placed in the
     * world reaches here, so a stale chunk cannot invent a fresh identity.
     */
    public void ensurePublished(UUID owner, CompanionId id, UUID body, String name) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(id, "id");
        Entry existing = entries.get(id);
        if (existing != null) {
            if (existing.state() != State.RETIRED
                    && body != null
                    && !Optional.of(body).equals(existing.body())) {
                store(withBody(existing, Optional.of(body)));
            }
            return;
        }
        long order = nextCreationOrder.merge(owner, 1L, Long::sum) - 1;
        String displayName = name == null || name.isBlank() ? "companion-" + order : name;
        // A load-time reconciliation must not take an address another live companion already holds: overwriting the
        // name index would send the owner's spoken orders to the newcomer and leave the named companion unreachable.
        // The newcomer still gets a row and its quota slot, under a name nobody answers to.
        Map<String, CompanionId> index = names.computeIfAbsent(owner, ignored -> new HashMap<>());
        if (index.containsKey(normalize(displayName))) {
            displayName = unusedName(owner, index);
        }
        index.put(normalize(displayName), id);
        store(new Entry(id, owner, displayName, State.PUBLISHED, order, Optional.ofNullable(body)));
        primary.putIfAbsent(owner, id);
    }

    /** A name this owner's index does not hold yet; deterministic and bounded, so exhaustion never silently fails. */
    private String unusedName(UUID owner, Map<String, CompanionId> index) {
        for (int suffix = 2; ; suffix++) {
            String candidate = owner.toString().substring(0, 8) + "-" + suffix;
            if (!index.containsKey(normalize(candidate))) {
                return candidate;
            }
        }
    }

    /** Renames a companion, refusing a name another slot of the same owner already holds. */
    public Admission rename(CompanionId id, String name) {
        Entry current = entries.get(id);
        if (current == null || current.state() == State.RETIRED) {
            return Admission.refused(Refusal.ID_EXISTS, id, "unknown identity");
        }
        String normalized = normalize(name);
        Map<String, CompanionId> index = names.computeIfAbsent(current.owner(), ignored -> new HashMap<>());
        CompanionId holder = index.get(normalized);
        if (holder != null && !holder.equals(id)) {
            return Admission.refused(Refusal.NAME_TAKEN, id, "name already reserved for this owner");
        }
        index.remove(normalize(current.name()));
        index.put(normalized, id);
        store(new Entry(current.id(), current.owner(), name, current.state(), current.creationOrder(), current.body()));
        return Admission.ok(id);
    }

    public Optional<Entry> entry(CompanionId id) {
        return Optional.ofNullable(entries.get(id));
    }

    /** Whether the owner's roster already dispatches the normalized address to a slot. */
    public boolean holdsName(UUID owner, String name) {
        return names.getOrDefault(owner, Map.of()).containsKey(normalize(name));
    }

    /** The entry that holds one owner's normalized address, for targeted commands and chat routing. */
    public Optional<Entry> findByName(UUID owner, String name) {
        CompanionId id = names.getOrDefault(owner, Map.of()).get(normalize(name));
        return Optional.ofNullable(id).map(entries::get).filter(entry -> entry.state() != State.RETIRED);
    }

    /** Whether the identity is registered and not retired. */
    public boolean live(CompanionId id) {
        Entry current = entries.get(id);
        return current != null && current.state() != State.RETIRED;
    }

    /** The stable primary every legacy owner-keyed caller resolves to, if the owner still has one. */
    public Optional<CompanionId> primaryId(UUID owner) {
        return Optional.ofNullable(primary.get(owner)).filter(this::live);
    }

    /** How many slots count against the owner's quota: every reserved and published entry. */
    public int countedSlots(UUID owner) {
        Map<CompanionId, Entry> live = active.get(owner);
        return live == null ? 0 : live.size();
    }

    /** The owner's roster in stable creation order, paged after {@code after} (exclusive). */
    public Page page(UUID owner, Optional<CompanionId> after, int limit) {
        int size = Math.max(1, limit);
        List<Entry> ordered = ordered(owner);
        int start = 0;
        if (after.isPresent()) {
            Entry cursor = entries.get(after.get());
            start = ordered.size();
            if (cursor != null && cursor.owner().equals(owner)) {
                for (int i = 0; i < ordered.size(); i++) {
                    if (ordered.get(i).creationOrder() > cursor.creationOrder()) {
                        start = i;
                        break;
                    }
                }
            }
        }
        List<Entry> slice =
                start >= ordered.size() ? List.of() : ordered.subList(start, Math.min(ordered.size(), start + size));
        boolean more = start + size < ordered.size();
        Optional<CompanionId> next =
                more && !slice.isEmpty() ? Optional.of(slice.getLast().id()) : Optional.empty();
        return new Page(List.copyOf(slice), next, more);
    }

    /** The owner's slot counts and current primary, for the roster view. */
    public OwnerView ownerView(UUID owner) {
        Objects.requireNonNull(owner, "owner");
        int published = 0;
        int reserved = 0;
        for (Entry entry : active.getOrDefault(owner, Map.of()).values()) {
            if (entry.state() == State.PUBLISHED) {
                published++;
            } else if (entry.state() == State.RESERVED) {
                reserved++;
            }
        }
        return new OwnerView(owner, published + reserved, published, reserved, primaryId(owner));
    }

    /** Every entry, for persistence; not a live view. */
    public List<Entry> all() {
        List<Entry> all = new ArrayList<>(entries.values());
        all.sort(Comparator.comparing(Entry::owner).thenComparingLong(Entry::creationOrder));
        return all;
    }

    /** Restores a persisted entry verbatim, without touching the quota or the name index; used only by loads. */
    public void restore(Entry entry) {
        Entry normalized = entry.state() == State.RETIRED
                ? new Entry(entry.id(), entry.owner(), "", State.RETIRED, entry.creationOrder(), Optional.empty())
                : entry;
        store(normalized);
        if (normalized.state() != State.RETIRED) {
            names.computeIfAbsent(normalized.owner(), ignored -> new HashMap<>())
                    .putIfAbsent(normalize(normalized.name()), normalized.id());
            primary.putIfAbsent(normalized.owner(), normalized.id());
        }
        nextCreationOrder.merge(normalized.owner(), normalized.creationOrder() + 1, Math::max);
    }

    private Optional<CompanionId> oldestPublished(UUID owner) {
        return active.getOrDefault(owner, Map.of()).values().stream()
                .filter(entry -> entry.state() == State.PUBLISHED)
                .min(Comparator.comparingLong(Entry::creationOrder))
                .map(Entry::id);
    }

    private List<Entry> ordered(UUID owner) {
        return active.getOrDefault(owner, Map.of()).values().stream()
                .sorted(Comparator.comparingLong(Entry::creationOrder))
                .toList();
    }

    private boolean refuseOverCap(UUID owner, int cap) {
        return cap > 0 && countedSlots(owner) >= cap;
    }

    private static Entry withBody(Entry current, Optional<UUID> body) {
        return new Entry(current.id(), current.owner(), current.name(), current.state(), current.creationOrder(), body);
    }

    /** Addresses are compared the way chat and voice address them: case-insensitive, trimmed. */
    private static String normalize(String name) {
        return name == null ? "" : name.strip().toLowerCase(Locale.ROOT);
    }

    /** A stable, order-independent key for the persisted map; kept here so persistence and lookups agree. */
    public static Map<String, CompanionId> indexByName(UUID owner, List<Entry> entries) {
        Map<String, CompanionId> index = new LinkedHashMap<>();
        for (Entry entry : entries) {
            if (entry.owner().equals(owner) && entry.state() != State.RETIRED) {
                index.put(normalize(entry.name()), entry.id());
            }
        }
        return index;
    }
}
