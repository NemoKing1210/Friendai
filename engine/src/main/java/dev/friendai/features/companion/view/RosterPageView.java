package dev.friendai.features.companion.view;

import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * One bounded page of an owner's companion roster, ordered by stable creation sequence.
 *
 * <p>The page carries membership facts only: a short neutral state code, never a task body or another owner's
 * data. {@code next} is the cursor the client sends back as the next request's {@code after}; it is null on the
 * last page. {@code counted} and {@code limit} are the owner's current slot count and quota (0 is unlimited), so
 * the create control can show what adding one companion would do without a second request.
 */
public record RosterPageView(
        long revision, List<Entry> entries, CompanionId next, boolean hasMore, int counted, int limit) {
    public static final int MAX_ENTRIES = 32;

    public RosterPageView {
        // Tolerate a null element so the codec's validator, not this constructor, rejects it.
        entries = entries == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(entries));
    }

    /** A page written before the count and quota existed: it carries only what its entries show. */
    public RosterPageView(long revision, List<Entry> entries, CompanionId next, boolean hasMore) {
        this(revision, entries, next, hasMore, entries == null ? 0 : entries.size(), 0);
    }

    /** The cursor for the next request, empty when this is the last page. */
    public Optional<CompanionId> nextId() {
        return Optional.ofNullable(next);
    }

    /**
     * One companion's membership facts; {@code present} means a loaded body currently stands for it and {@code leader}
     * marks the owner's primary companion. A page written before the leader field existed decodes as {@code false}.
     */
    public record Entry(
            CompanionId id, String name, boolean present, String status, long creationOrder, boolean leader) {
        public Entry(CompanionId id, String name, boolean present, String status, long creationOrder) {
            this(id, name, present, status, creationOrder, false);
        }
    }
}
