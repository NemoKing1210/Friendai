package dev.friendai.protocol.control;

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
 * last page. The codec caps the whole frame at {@link RosterPageProtocolCodec#MAX_FRAME_BYTES}.
 */
public record RosterPageView(long revision, List<Entry> entries, CompanionId next, boolean hasMore) {
    public static final int MAX_ENTRIES = 32;

    public RosterPageView {
        // Tolerate a null element so the codec's validator, not this constructor, rejects it.
        entries = entries == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(entries));
    }

    /** The cursor for the next request, empty when this is the last page. */
    public Optional<CompanionId> nextId() {
        return Optional.ofNullable(next);
    }

    /** One companion's membership facts; {@code present} means a loaded body currently stands for it. */
    public record Entry(CompanionId id, String name, boolean present, String status, long creationOrder) {}
}
