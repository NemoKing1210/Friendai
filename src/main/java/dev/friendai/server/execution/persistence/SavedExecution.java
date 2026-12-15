package dev.friendai.server.execution.persistence;

import dev.friendai.execution.queue.QueueSave;
import dev.friendai.server.execution.RetryCheckpoints;
import dev.friendai.task.TaskState;
import java.util.Map;

/**
 * Typed in-memory form of one companion's durable queue, the checkpoint of every activation that owns a running job,
 * the progress a retry resumes and the active budget each restored activation has already spent.
 */
public record SavedExecution(
        int version,
        QueueSave.Decoded queue,
        java.util.List<Activation> activations,
        boolean manualPause,
        boolean stoppedByOrder,
        Map<Long, RetryCheckpoints.Entry> retryProgress) {
    /**
     * The format that carries the owner's own stop beside the pause and the bounded team token on a queued job;
     * older documents read the stop as absent and every job as ordinary work.
     */
    public static final int CURRENT_VERSION = 7;
    /** The first format that writes the stop; a document that predates it cannot claim the owner ended the work. */
    public static final int STOP_VERSION = 6;
    /** The format before the stop was saved; the stop reads as absent. */
    public static final int PRE_STOP_VERSION = 5;
    /** The format before several activations travelled together; it carried one task, budget and timeout. */
    public static final int SINGLE_ACTIVATION_VERSION = 4;
    /** The format before the active clock was saved; such a document starts a fresh activation clock. */
    public static final int PREVIOUS_VERSION = 3;
    /** The earliest format that still loads: the queue and active checkpoint, without pause or retries. */
    public static final int LEGACY_VERSION = 1;
    /** The largest restored active budget a save may claim; a bigger number is a corrupt or hostile document. */
    public static final int MAX_ACTIVE_ELAPSED_TICKS = 1_000_000;
    /** The longest restored activation timeout a save may claim. */
    public static final int MAX_ACTIVE_TIMEOUT_SEC = 86_400;
    /** The most activations one save may carry: the most a body can have running or parked at once. */
    public static final int MAX_ACTIVATIONS = 8;

    /**
     * One activation a save carries: the job it belongs to (zero for a stand-alone task), its checkpoint, the active
     * work it spent and the timeout it ran under.
     */
    public record Activation(long jobId, TaskState state, int elapsedTicks, int timeoutSec) {
        public Activation {
            if (state == null) throw new IllegalArgumentException("an activation needs its checkpoint");
            if (elapsedTicks < 0 || elapsedTicks > MAX_ACTIVE_ELAPSED_TICKS) {
                throw new IllegalArgumentException("active elapsed ticks out of range");
            }
            if (timeoutSec < 0 || timeoutSec > MAX_ACTIVE_TIMEOUT_SEC) {
                throw new IllegalArgumentException("active timeout out of range");
            }
        }
    }

    public SavedExecution {
        if (version < LEGACY_VERSION || version > CURRENT_VERSION) {
            throw new IllegalArgumentException("unsupported execution format");
        }
        if (queue == null) throw new IllegalArgumentException("queue state is required");
        retryProgress = retryProgress == null ? Map.of() : Map.copyOf(retryProgress);
        activations = activations == null ? java.util.List.of() : java.util.List.copyOf(activations);
        if (activations.size() > MAX_ACTIVATIONS) {
            throw new IllegalArgumentException("too many saved activations");
        }
    }

    /** The first activation, the one whose task was active before the save; null when the save carried none. */
    public Activation activeTask() {
        return activations.isEmpty() ? null : activations.getFirst();
    }

    /** The active ticks the first activation spent, or zero. */
    public int activeElapsedTicks() {
        return activations.isEmpty() ? 0 : activations.getFirst().elapsedTicks();
    }

    /** The timeout the first activation ran under, or zero. */
    public int activeTimeoutSec() {
        return activations.isEmpty() ? 0 : activations.getFirst().timeoutSec();
    }

    /** The checkpoint of the first activation, or null. */
    public TaskState firstCheckpoint() {
        return activations.isEmpty() ? null : activations.getFirst().state();
    }

    /** A document from before the pause was saved: it cannot claim the owner paused or stopped the work. */
    public SavedExecution(int version, QueueSave.Decoded queue, TaskState activeTask) {
        this(
                version < LEGACY_VERSION ? LEGACY_VERSION : CURRENT_VERSION,
                queue,
                activeTask == null ? java.util.List.of() : java.util.List.of(new Activation(0, activeTask, 0, 0)),
                false,
                false,
                Map.of());
    }

    /** The same state at the current format version, carrying the owner's pause. */
    public SavedExecution(QueueSave.Decoded queue, TaskState activeTask, boolean manualPause) {
        this(
                CURRENT_VERSION,
                queue,
                activeTask == null ? java.util.List.of() : java.util.List.of(new Activation(0, activeTask, 0, 0)),
                manualPause,
                false,
                Map.of());
    }

    /** The same state at the current format version, carrying the owner's pause and stop. */
    public SavedExecution(QueueSave.Decoded queue, TaskState activeTask, boolean manualPause, boolean stoppedByOrder) {
        this(
                CURRENT_VERSION,
                queue,
                activeTask == null ? java.util.List.of() : java.util.List.of(new Activation(0, activeTask, 0, 0)),
                manualPause,
                stoppedByOrder,
                Map.of());
    }

    /** The same state at the current format version with the progress a failed attempt left for its next try. */
    public SavedExecution(
            QueueSave.Decoded queue,
            TaskState activeTask,
            boolean manualPause,
            Map<Long, RetryCheckpoints.Entry> retryProgress) {
        this(
                CURRENT_VERSION,
                queue,
                activeTask == null ? java.util.List.of() : java.util.List.of(new Activation(0, activeTask, 0, 0)),
                manualPause,
                false,
                retryProgress);
    }

    /** The same state with the active budget the restored activation already spent. */
    public SavedExecution(
            QueueSave.Decoded queue,
            TaskState activeTask,
            boolean manualPause,
            Map<Long, RetryCheckpoints.Entry> retryProgress,
            int activeElapsedTicks,
            int activeTimeoutSec) {
        this(
                CURRENT_VERSION,
                queue,
                activeTask == null
                        ? java.util.List.of()
                        : java.util.List.of(new Activation(0, activeTask, activeElapsedTicks, activeTimeoutSec)),
                manualPause,
                false,
                retryProgress);
    }
}
