package dev.friendai.task;

import java.util.Optional;

/** Narrow task-runner operations used by world-feature policies without exposing the server execution coordinator. */
public interface TaskExecutionPort {
    boolean paused();

    boolean suspended();

    /**
     * Whether automatic work (a reflex, an errand) must not start or pre-empt anything: the runner is paused, held,
     * or the body is suspended by the owner's Menu Pause or logout. A reflex that only consulted {@link #paused()}
     * started work the runner then refused to tick.
     */
    default boolean automaticBlocked() {
        return paused() || suspended();
    }

    String currentToolName();

    Optional<Task> current();

    void interrupt(Task task, String toolName);

    void notice(String text);

    Hold acquireCombatHold();

    /** A hold for drinking or eating: the runner is frozen for the few ticks the item needs. */
    Hold acquireSelfCareHold();

    interface Hold extends AutoCloseable {
        @Override
        void close();
    }
}
