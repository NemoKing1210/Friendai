package dev.friendai.client.debug;

import dev.friendai.protocol.debug.ActionDebugView;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * What the action overlay knows: whether it is switched on (always off at the start of a connection) and the latest
 * view the server sent. The view and its timestamp live in one immutable snapshot, so a reader never pairs a new view
 * with an old age. The server sends every four ticks; a longer pause than {@link #STALE_AFTER_MS} means it stopped.
 */
public final class ActionDebugState {
    private static final long STALE_AFTER_MS = 5000;

    private static volatile boolean enabled;
    private static volatile Snapshot snapshot;
    private static volatile boolean requestFailed;
    private static volatile LongSupplier clock = System::currentTimeMillis;

    private record Snapshot(ActionDebugView view, long receivedAt) {}

    private ActionDebugState() {}

    public static boolean enabled() {
        return enabled;
    }

    public static void setEnabled(boolean on) {
        enabled = on;
        if (!on) {
            snapshot = null;
            requestFailed = false;
        }
    }

    /** The toggle request never left the client, so the switch must not claim the overlay is on. */
    public static void setRequestFailed(boolean failed) {
        requestFailed = failed;
    }

    public static boolean requestFailed() {
        return requestFailed;
    }

    /** Switched on but with no fresh view: the request is in flight, was dropped, or the server has nothing to show. */
    public static boolean awaitingView() {
        return enabled && view().isEmpty();
    }

    /** An empty companion list means the server has nothing to show; the previous view is dropped. */
    public static void onView(ActionDebugView view) {
        if (view == null || view.companions().isEmpty()) {
            snapshot = null;
            return;
        }
        snapshot = new Snapshot(view, now());
    }

    /** The latest view, unless it is switched off or the server stopped sending. */
    public static Optional<ActionDebugView> view() {
        Snapshot current = snapshot;
        if (!enabled || current == null || now() - current.receivedAt() > STALE_AFTER_MS) {
            return Optional.empty();
        }
        return Optional.of(current.view());
    }

    public static void reset() {
        enabled = false;
        snapshot = null;
        requestFailed = false;
    }

    /** Test seam: the stale window is measured, not slept through. */
    static void useClockForTests(LongSupplier testClock) {
        clock = testClock == null ? System::currentTimeMillis : testClock;
    }

    private static long now() {
        return clock.getAsLong();
    }
}
