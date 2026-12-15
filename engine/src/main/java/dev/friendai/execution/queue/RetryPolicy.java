package dev.friendai.execution.queue;

import java.util.Locale;
import java.util.Optional;

/**
 * Whether the owner's Retry belongs to the job they are looking at. Pure: the caller supplies what the queue still
 * lists under the requested id, what the runner remembers about its last direct job and what is running now.
 *
 * <p>A replay repeats a step exactly as it was queued, so it is only safe when that step ended without doing the
 * work: a success must never repeat, a job that is still live already has its chance, a step whose measured result
 * says part of the work already happened would repeat that part, and a step refused before it started would be refused
 * again.
 *
 * <p>A history row can name a job older than the newest one. Such a row is resolved against what the queue still
 * lists — a failed job is retried in place, keeping its plan link and the checkpoint its failed attempt saved — and
 * never against the newest activation, which would replay a different request.
 */
public final class RetryPolicy {
    /** What the owner asked for: the job id they saw, and the outcome label the history showed. */
    public record Request(long jobId, String expectedOutcome) {
        public Request {
            expectedOutcome =
                    expectedOutcome == null ? "" : expectedOutcome.strip().toUpperCase(Locale.ROOT);
        }

        /** An older client sends no target; the remembered job is used instead. */
        public static Request untargeted() {
            return new Request(0, "");
        }

        public boolean targeted() {
            return jobId > 0;
        }
    }

    /** How a job ended, as far as the runner saw it. */
    public enum Ending {
        /** Still queued or running. */
        RUNNING,
        /** It finished its work. */
        SUCCEEDED,
        /** It failed, timed out or was cancelled before doing its work. */
        FAILED,
        /** It did part of its measured work before it stopped. */
        PARTIAL,
        /** It never started: its authorization or factory refused it. */
        REFUSED
    }

    /** What the runner knows about the direct job it started last. */
    public record Last(long jobId, String tool, Ending end) {
        public Last {
            tool = tool == null ? "" : tool;
            if (end == null) end = Ending.RUNNING;
        }
    }

    /**
     * A job the queue still lists under the id the owner named.
     *
     * @param structuredPlan one action of a conditional or repeated plan; its failed step is repaired with the queue
     *     tools, not replayed by this path
     * @param mayRepeat false when the attempt may have changed the world before it stopped without recording where,
     *     so repeating it could apply that effect twice
     */
    public record Listed(long jobId, String tool, JobState state, boolean structuredPlan, boolean mayRepeat) {
        public Listed {
            tool = tool == null ? "" : tool;
            if (state == null) state = JobState.PENDING;
        }

        public Listed(long jobId, String tool, JobState state) {
            this(jobId, tool, state, false, true);
        }
    }

    public enum Outcome {
        /** The job was queued again. */
        QUEUED,
        /** No direct job was started in this session. */
        NOTHING,
        /** The named row is gone or superseded; the owner has to pick it again from a fresh list. */
        STALE,
        /** The companion is busy with other work. */
        BUSY,
        /** The job is still queued or running. */
        LIVE,
        /** The job already succeeded; repeating it would do the work twice. */
        SUCCEEDED,
        /** The job measured part of its work; replaying it would repeat that part. */
        PARTIAL,
        /** The job never started, or was left out; the same request would change nothing. */
        REFUSED,
        /** The job may have changed the world before it stopped and saved nothing to continue from. */
        UNRECORDED,
        /** One action of a structured plan: the plan is patched or its step replaced, not replayed here. */
        PLAN_NEEDS_DECISION
    }

    private RetryPolicy() {}

    /**
     * @param last the last direct activation, or empty
     * @param listed the job the queue still lists under the requested id, or empty
     * @param jobStillQueued whether the remembered job is still pending or running
     * @param companionBusy whether a task other than the idle fallback is running
     */
    public static Outcome decide(
            Optional<Last> last,
            Optional<Listed> listed,
            Request request,
            boolean jobStillQueued,
            boolean companionBusy) {
        if (request.targeted()) return decideNamed(last, listed, request, jobStillQueued, companionBusy);
        if (last.isEmpty()) return Outcome.NOTHING;
        Last job = last.get();
        if (jobStillQueued || job.end() == Ending.RUNNING) return Outcome.LIVE;
        if (companionBusy) return Outcome.BUSY;
        return replayOutcome(job.end());
    }

    /** An untargeted request over the remembered job, for callers that still send one. */
    public static Outcome decide(Optional<Last> last, Request request, boolean jobStillQueued, boolean companionBusy) {
        return decide(last, Optional.empty(), request, jobStillQueued, companionBusy);
    }

    private static Outcome decideNamed(
            Optional<Last> last,
            Optional<Listed> listed,
            Request request,
            boolean jobStillQueued,
            boolean companionBusy) {
        // A row the queue still lists answers from its own state: that state is fresher than the label the owner saw,
        // so a row that succeeded meanwhile is refused with SUCCEEDED rather than a generic staleness.
        if (listed.isPresent()) return listedOutcome(listed.get());
        if (!last.isPresent()) return Outcome.NOTHING;
        Last job = last.get();
        // The row is not listed any more, so this session's record of it is the only evidence left: it is replayed
        // only when it is the newest activation, and its own ending decides whether a replay is safe.
        if (job.jobId() != request.jobId()) return Outcome.STALE;
        if (jobStillQueued || job.end() == Ending.RUNNING) return Outcome.LIVE;
        if (companionBusy) return Outcome.BUSY;
        return replayOutcome(job.end());
    }

    /**
     * A row the queue still lists answers from its own state. A failed one is retried in place, which keeps its plan
     * link, its position and the checkpoint of its failed attempt; the queue decides when the body is free, so a
     * companion busy with other work does not refuse it.
     */
    private static Outcome listedOutcome(Listed listed) {
        return switch (listed.state()) {
            case PENDING, RUNNING -> Outcome.LIVE;
            case DONE -> Outcome.SUCCEEDED;
            case SKIPPED -> Outcome.REFUSED;
            case CANCELLED -> listed.mayRepeat() ? Outcome.REFUSED : Outcome.UNRECORDED;
            case FAILED -> {
                if (!listed.mayRepeat()) yield Outcome.UNRECORDED;
                yield listed.structuredPlan() ? Outcome.PLAN_NEEDS_DECISION : Outcome.QUEUED;
            }
        };
    }

    private static Outcome replayOutcome(Ending ending) {
        return switch (ending) {
            case SUCCEEDED -> Outcome.SUCCEEDED;
            case PARTIAL -> Outcome.PARTIAL;
            case REFUSED -> Outcome.REFUSED;
            case FAILED -> Outcome.QUEUED;
            case RUNNING -> Outcome.LIVE;
        };
    }

    /** True when the history label means the job is retryable as far as the client can tell. */
    public static boolean retryableOutcome(String historyStatus) {
        if (historyStatus == null) return false;
        return switch (historyStatus.strip().toUpperCase(Locale.ROOT)) {
            case "FAILED", "TIMED_OUT", "CANCELLED" -> true;
            default -> false;
        };
    }
}
