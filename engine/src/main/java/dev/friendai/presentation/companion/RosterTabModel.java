package dev.friendai.presentation.companion;

import dev.friendai.features.companion.view.RosterPageView;
import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The companion tab's state: the pages received so far, the selected identity, the request in flight and the last
 * failure. Pure Java, so the awkward transitions — a late page, a changed membership revision, a selection that
 * outlives its page — are unit-tested without a game.
 *
 * <p>Every response is correlated with the request that asked for it: a page whose id is not the latest request is
 * dropped, so a slow answer can never overwrite a newer page or reselect an identity the owner has already left.
 * Membership changes restart pagination rather than mixing rows from two revisions, and the selected identity is
 * kept as long as it is still part of the roster.
 */
public final class RosterTabModel {
    /** No request was made yet; a response cannot match it. */
    private static final long NO_REQUEST = -1;

    private long revision = NO_REQUEST;
    private List<RosterPageView.Entry> entries = List.of();
    private CompanionId selected;
    private int counted;
    private int limit;
    private boolean loading;
    private long lastRequestId = NO_REQUEST;
    private boolean lastRequestWasFirstPage;
    private boolean restartRequired;
    private boolean hasMore;
    private String errorKey;

    /** A request is on its way; its response will be accepted only if no later request replaced it. */
    public void beginRequest(long requestId, boolean firstPage) {
        loading = true;
        errorKey = null;
        lastRequestId = requestId;
        lastRequestWasFirstPage = firstPage;
    }

    /**
     * Takes one page for the matching request. A stale response, or one that arrives with nothing in flight, is
     * dropped. A first page replaces the list; a continuation appends to it. A continuation whose membership
     * revision differs from the held one starts pagination over, so rows from two revisions never mix.
     *
     * @return whether the page was applied
     */
    public boolean onPage(long requestId, RosterPageView page) {
        if (page == null || !loading || requestId != lastRequestId) return false;
        loading = false;
        counted = page.counted();
        limit = page.limit();
        if (lastRequestWasFirstPage) {
            revision = page.revision();
            entries = List.copyOf(page.entries());
            hasMore = page.hasMore();
            restartRequired = false;
            pruneSelection(!page.hasMore());
            return true;
        }
        if (page.revision() != revision) {
            restartRequired = true;
            return true;
        }
        Map<CompanionId, RosterPageView.Entry> merged = new LinkedHashMap<>();
        for (RosterPageView.Entry entry : entries) merged.put(entry.id(), entry);
        for (RosterPageView.Entry entry : page.entries()) merged.putIfAbsent(entry.id(), entry);
        entries = List.copyOf(new ArrayList<>(merged.values()));
        hasMore = page.hasMore();
        pruneSelection(!page.hasMore());
        return true;
    }

    /** Records a failure for the request in flight; a stale failure is dropped with its stale request. */
    public boolean onFailure(long requestId, String key) {
        if (!loading || requestId != lastRequestId) return false;
        loading = false;
        errorKey = Objects.requireNonNull(key, "key");
        return true;
    }

    /** Records a failure that never left the client, such as a closed connection. */
    public void fail(String key) {
        loading = false;
        errorKey = Objects.requireNonNull(key, "key");
    }

    /** True once a continuation revealed a changed roster and the first page has to be fetched again. */
    public boolean restartRequired() {
        return restartRequired;
    }

    /** The first page was applied again, so the restart was served. */
    public void restartServed() {
        restartRequired = false;
    }

    public List<RosterPageView.Entry> entries() {
        return entries;
    }

    public boolean loading() {
        return loading;
    }

    /** Whether the last page said more companions exist past the ones loaded, so the strip pages instead of ending. */
    public boolean hasMore() {
        return hasMore;
    }

    public Optional<String> errorKey() {
        return Optional.ofNullable(errorKey);
    }

    /** The owner's slot count and quota from the last page; a quota of 0 is unlimited. */
    public int counted() {
        return counted;
    }

    public int limit() {
        return limit;
    }

    /** Whether another companion fits: an unlimited quota always has room until the page says otherwise. */
    public boolean canCreate() {
        return limit == 0 || counted < limit;
    }

    /** The selected identity, or null. It survives pages that do not hold it yet. */
    public CompanionId selectedId() {
        return selected;
    }

    public Optional<RosterPageView.Entry> selected() {
        if (selected == null) return Optional.empty();
        for (RosterPageView.Entry entry : entries) {
            if (entry.id().equals(selected)) return Optional.of(entry);
        }
        return Optional.empty();
    }

    /** Selects one listed identity; an id the loaded pages do not hold is ignored. */
    public boolean select(CompanionId id) {
        if (id == null || entries.stream().noneMatch(entry -> entry.id().equals(id))) return false;
        selected = id;
        return true;
    }

    /** Drops the selection when the selected identity is gone from a completely loaded roster. */
    public void pruneSelection(boolean complete) {
        if (complete && selected != null && selected().isEmpty()) {
            selected = null;
        }
    }

    public void reset() {
        revision = NO_REQUEST;
        entries = List.of();
        selected = null;
        counted = 0;
        limit = 0;
        loading = false;
        lastRequestId = NO_REQUEST;
        lastRequestWasFirstPage = false;
        restartRequired = false;
        hasMore = false;
        errorKey = null;
    }
}
