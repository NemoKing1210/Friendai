package dev.friendai.features.construction.board;

import java.util.Objects;

/** Pure pause/resume/cancel-confirm state machine for one build site board. */
public record BuildSiteBoardState(boolean paused, long cancelArmedUntilTick) {
    /** Ticks an armed cancel waits for the owner's second click. */
    public static final int CANCEL_CONFIRM_TICKS = 200;

    public record Transition(Action action, BuildSiteBoardState state) {
        public Transition {
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(state, "state");
        }
    }

    public enum Action {
        PAUSED,
        RESUMED,
        CANCEL_ARMED,
        CANCELLED,
        NO_CHANGE
    }

    public static BuildSiteBoardState idle() {
        return new BuildSiteBoardState(false, -1);
    }

    public boolean cancelArmed(long tick) {
        return cancelArmedUntilTick >= 0 && tick >= 0 && tick <= cancelArmedUntilTick;
    }

    public Transition pause() {
        if (paused && cancelArmedUntilTick < 0) return new Transition(Action.NO_CHANGE, this);
        return new Transition(Action.PAUSED, new BuildSiteBoardState(true, -1));
    }

    public Transition resume() {
        if (!paused && cancelArmedUntilTick < 0) return new Transition(Action.NO_CHANGE, this);
        return new Transition(Action.RESUMED, new BuildSiteBoardState(false, -1));
    }

    /** First click arms the cancel for a bounded window; a second click inside it cancels the build. */
    public Transition requestCancel(long tick) {
        if (tick < 0) return new Transition(Action.NO_CHANGE, this);
        if (cancelArmedUntilTick >= 0 && tick <= cancelArmedUntilTick) {
            return new Transition(Action.CANCELLED, idle());
        }
        return new Transition(Action.CANCEL_ARMED, new BuildSiteBoardState(paused, tick + CANCEL_CONFIRM_TICKS));
    }
}
