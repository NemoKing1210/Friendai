package dev.friendai.client.build;

import dev.friendai.features.construction.catalogue.GhostPreview;
import dev.friendai.protocol.build.BuildGhostView;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * Client-side state of the owner's active ghost placement and its last server outcome. The server owns the session
 * and its two-minute expiry; the client only mirrors the synced view until the advertised remaining time runs out,
 * then stops drawing and sending controls for it.
 */
public final class BuildGhostState {
    private record Active(BuildGhostView view, long expiresAt) {}

    private static volatile Active active;
    private static volatile BuildGhostView notice;
    private static volatile LongSupplier clock = System::currentTimeMillis;

    private BuildGhostState() {}

    /** Applies one synced ghost view; an active view replaces the ghost, a refusal keeps a still-valid ghost. */
    public static synchronized void onView(BuildGhostView view) {
        if (view == null) return;
        long now = clock.getAsLong();
        switch (view.outcome()) {
            case ACTIVE -> {
                active = new Active(view, now + Math.max(0L, view.expiresInMillis()));
                notice = view;
            }
            case CONFIRMED, CANCELLED -> {
                active = null;
                notice = view;
            }
            case REFUSED -> {
                notice = view;
                Optional<GhostPreview.ConfirmResult.Reason> reason = view.refusal();
                boolean clear = reason.isPresent()
                        && switch (reason.get()) {
                            case STALE, EXPIRED, FOREIGN_OWNER -> true;
                            default -> false;
                        };
                if (clear) active = null;
            }
        }
    }

    /** The currently valid ghost, or empty when none was started or its advertised remaining time ran out. */
    public static Optional<BuildGhostView> active() {
        Active current = active;
        if (current == null) return Optional.empty();
        if (clock.getAsLong() >= current.expiresAt()) {
            synchronized (BuildGhostState.class) {
                if (active == current) active = null;
            }
            return Optional.empty();
        }
        return Optional.of(current.view());
    }

    /** The latest outcome, including a refusal, for the Build tab to show. */
    public static Optional<BuildGhostView> notice() {
        return Optional.ofNullable(notice);
    }

    public static Optional<GhostPreview.ConfirmResult.Reason> lastRefusal() {
        BuildGhostView current = notice;
        if (current == null || current.outcome() != BuildGhostView.Outcome.REFUSED) return Optional.empty();
        return current.refusal();
    }

    public static synchronized void clearNotice() {
        notice = null;
    }

    public static synchronized void reset() {
        active = null;
        notice = null;
    }

    /** Test seam: the remaining-time window is measured, not slept through. */
    public static void useClockForTests(LongSupplier testClock) {
        clock = testClock == null ? System::currentTimeMillis : testClock;
    }
}
