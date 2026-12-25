package dev.friendai.agent.coordination;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Bounded, expiring claims on crew stock, so two simultaneous orders cannot promise the same items twice.
 *
 * <p>A reservation names one source (a body or shared storage), one item and a quantity, belongs to a scope (the
 * objective or job that made it), and expires in ticks. The snapshot a planner reads subtracts every live reservation
 * before advertising stock, so the second order sees the remainder; a reservation is released when its scope ends,
 * settles, or expires. This is in-memory runtime state, not persisted: a reload starts with no claims and the next
 * plan re-measures the real stock.
 *
 * <p>Pure and server-thread owned: the caller measures real stock and passes it in; nothing here scans a world or
 * moves an item. The actual transfer still goes through the ordinary drop/pickup or container path.
 */
public final class CrewReservations {
    /** The most live reservations one owner keeps; bounded so a long session cannot grow the book. */
    public static final int MAX_PER_OWNER = 48;

    /** One claim: who holds it, from where, what and how much, and when it lapses. */
    public record Reservation(UUID owner, String scope, String source, String item, int count, long expiresAt) {
        public Reservation {
            scope = scope == null ? "" : scope;
            source = source == null ? "" : source;
            item = item == null || item.isBlank() ? null : item;
            count = Math.max(0, count);
        }

        public boolean live(long now) {
            return item != null && count > 0 && now < expiresAt;
        }
    }

    private final Map<UUID, List<Reservation>> byOwner = new LinkedHashMap<>();

    /**
     * Reserves {@code count} of {@code item} from {@code source} for {@code scope}. Re-reserving the same scope,
     * source and item <em>replaces</em> the count rather than adding to it, so re-planning a branch does not multiply
     * its claim (the reservation is the branch's current demand, not accumulated history); the expiry is extended.
     * The check prunes only expired claims, never live ones, so a full book refuses a new claim instead of silently
     * erasing another objective's live claims.
     */
    public void reserve(UUID owner, String scope, String source, String item, int count, long now, long expiresAt) {
        if (owner == null || item == null || item.isBlank() || count <= 0) return;
        List<Reservation> list = byOwner.computeIfAbsent(owner, ignored -> new ArrayList<>());
        String normalizedScope = scope == null ? "" : scope;
        String normalizedSource = source == null ? "" : source;
        for (int i = 0; i < list.size(); i++) {
            Reservation existing = list.get(i);
            if (existing.scope().equals(normalizedScope)
                    && existing.source().equals(normalizedSource)
                    && existing.item().equals(item)) {
                list.set(
                        i,
                        new Reservation(
                                owner,
                                existing.scope(),
                                existing.source(),
                                item,
                                count,
                                Math.max(existing.expiresAt(), expiresAt)));
                return;
            }
        }
        if (list.size() >= MAX_PER_OWNER) {
            // Only expired claims are droppable: a live claim belongs to an open objective and must not be lost.
            list.removeIf(entry -> !entry.live(now));
            if (list.size() >= MAX_PER_OWNER) return;
        }
        list.add(new Reservation(owner, normalizedScope, normalizedSource, item, count, expiresAt));
    }

    /**
     * Replaces one scope's claim on one item with an allocation across several sources (for example two carrying
     * companions). Rows for the same scope and item are replaced so a renewal cannot multiply a demand, while claims
     * of other scopes stay additive. When the bounded book cannot hold every row, only as many rows as fit are kept.
     */
    public void allocate(
            UUID owner, String scope, String item, Map<String, Integer> bySource, long now, long expiresAt) {
        if (owner == null || item == null || item.isBlank() || bySource == null || bySource.isEmpty()) return;
        List<Reservation> list = byOwner.computeIfAbsent(owner, ignored -> new ArrayList<>());
        list.removeIf(entry -> !entry.live(now));
        String normalizedScope = scope == null ? "" : scope;
        list.removeIf(
                entry -> entry.scope().equals(normalizedScope) && entry.item().equals(item));
        bySource.entrySet().stream()
                .filter(entry -> entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0)
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> {
                    if (list.size() >= MAX_PER_OWNER) return;
                    list.add(
                            new Reservation(owner, normalizedScope, entry.getKey(), item, entry.getValue(), expiresAt));
                });
        if (list.isEmpty()) byOwner.remove(owner);
    }

    /**
     * Consumes up to {@code count} from one scope/source claim as verified progress uses that stock. Returns the
     * quantity actually consumed; a claim whose demand is fully met is removed.
     */
    public int consume(UUID owner, String scope, String source, String item, int count) {
        if (owner == null || item == null || item.isBlank() || count <= 0) return 0;
        List<Reservation> list = byOwner.get(owner);
        if (list == null) return 0;
        String normalizedScope = scope == null ? "" : scope;
        String normalizedSource = source == null ? "" : source;
        for (int i = 0; i < list.size(); i++) {
            Reservation existing = list.get(i);
            if (!existing.scope().equals(normalizedScope)
                    || !existing.source().equals(normalizedSource)
                    || !existing.item().equals(item)) {
                continue;
            }
            int used = Math.min(existing.count(), count);
            int left = existing.count() - used;
            if (left <= 0) list.remove(i);
            else {
                list.set(
                        i,
                        new Reservation(
                                owner,
                                existing.scope(),
                                existing.source(),
                                existing.item(),
                                left,
                                existing.expiresAt()));
            }
            if (list.isEmpty()) byOwner.remove(owner);
            return used;
        }
        return 0;
    }

    /** Total live claim on one item for a scope, across every source it was allocated to. */
    public int reservedForScope(UUID owner, String scope, String item, long now) {
        if (owner == null || item == null) return 0;
        String normalizedScope = scope == null ? "" : scope;
        int total = 0;
        for (Reservation reservation : live(owner, now)) {
            if (reservation.scope().equals(normalizedScope)
                    && reservation.item().equals(item)) {
                total += reservation.count();
            }
        }
        return total;
    }

    /** The same reserve with the legacy "no clock" shape: nothing is expired, so a full book refuses. */
    public void reserve(UUID owner, String scope, String source, String item, int count, long expiresAt) {
        // No meaningful clock: nothing is expired, so a full book refuses rather than dropping a live claim.
        reserve(owner, scope, source, item, count, Long.MIN_VALUE, expiresAt);
    }

    /** Every live reservation for one owner, expired ones pruned. */
    public List<Reservation> live(UUID owner, long now) {
        List<Reservation> list = byOwner.get(owner);
        if (list == null) return List.of();
        list.removeIf(entry -> !entry.live(now));
        if (list.isEmpty()) {
            byOwner.remove(owner);
            return List.of();
        }
        return List.copyOf(list);
    }

    /** The reserved quantity per item that one source holds live; for a body's own shares or shared storage. */
    public Map<String, Integer> reservedBySource(UUID owner, String source, long now) {
        Map<String, Integer> totals = new LinkedHashMap<>();
        for (Reservation reservation : live(owner, now)) {
            if (reservation.source().equals(source == null ? "" : source)) {
                totals.merge(reservation.item(), reservation.count(), Integer::sum);
            }
        }
        return Map.copyOf(totals);
    }

    /** Releases every reservation that belongs to {@code scope}, on completion, failure, cancellation or stop. */
    public int releaseScope(UUID owner, String scope) {
        List<Reservation> list = byOwner.get(owner);
        if (list == null) return 0;
        int before = list.size();
        list.removeIf(entry -> entry.scope().equals(scope == null ? "" : scope));
        if (list.isEmpty()) byOwner.remove(owner);
        return before - list.size();
    }

    /** Releases every reservation the owner holds, for a stop or a shutdown. */
    public void releaseAll(UUID owner) {
        byOwner.remove(owner);
    }

    /** How many live reservations one owner holds; for diagnostics and tests. */
    public int size(UUID owner) {
        List<Reservation> list = byOwner.get(owner);
        return list == null ? 0 : list.size();
    }
}
