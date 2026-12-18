package dev.friendai.presentation.companion;

import dev.friendai.features.companion.view.TeamPlanView;
import java.util.Objects;

/**
 * The Crew section's state: the latest correlated view, whether a request is in flight and when the next refresh is
 * due. A response is applied only for the request that is still in flight, so a stale view from before a Stop or
 * before a reconnect never overwrites a newer plan.
 */
public final class TeamPlanTabModel {
    private static final long NO_REQUEST = -1;

    private TeamPlanView view = TeamPlanView.EMPTY;
    private long lastRequestId = NO_REQUEST;
    private boolean loading;
    private long lastAttemptMillis;
    private boolean attempted;
    private String errorKey;

    /** Records an outgoing refresh; a non-positive request id starts no load but still paces the next poll. */
    public void beginRequest(long requestId, long nowMillis) {
        lastRequestId = requestId;
        loading = requestId > 0;
        lastAttemptMillis = nowMillis;
        attempted = true;
        errorKey = null;
    }

    /** Applies one view only when its request is the one still awaited; a late response is dropped. */
    public boolean onView(long requestId, TeamPlanView received) {
        if (received == null || !loading || requestId != lastRequestId) return false;
        loading = false;
        view = received;
        return true;
    }

    /** Records a failure for the request in flight; a stale failure is dropped with its stale request. */
    public boolean onFailure(long requestId, String key) {
        if (!loading || requestId != lastRequestId) return false;
        loading = false;
        errorKey = Objects.requireNonNull(key, "key");
        return true;
    }

    /** Whether another poll is due at the configured interval. */
    public boolean due(long nowMillis, long intervalMillis) {
        return !loading && (!attempted || nowMillis - lastAttemptMillis >= Math.max(1, intervalMillis));
    }

    public TeamPlanView view() {
        return view;
    }

    public boolean loading() {
        return loading;
    }

    public String errorKey() {
        return errorKey == null ? "" : errorKey;
    }

    public void reset() {
        view = TeamPlanView.EMPTY;
        lastRequestId = NO_REQUEST;
        loading = false;
        lastAttemptMillis = 0;
        attempted = false;
        errorKey = null;
    }
}
