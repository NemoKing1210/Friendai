package dev.friendai.execution.queue;

public record QueueLimits(
        int maxJobs,
        int maxPlans,
        int maxStepsPerAdd,
        int maxArgsChars,
        int maxArchives,
        int maxAddChars,
        int maxQueueArgsChars) {
    public static final QueueLimits DEFAULTS = new QueueLimits(64, 8, 32, 8192, 5);

    public QueueLimits(int maxJobs, int maxPlans, int maxStepsPerAdd, int maxArgsChars, int maxArchives) {
        this(maxJobs, maxPlans, maxStepsPerAdd, maxArgsChars, maxArchives, 49152, 65536);
    }

    /**
     * The limits a queue document is restored under: a save written under a larger configuration stays loadable after
     * the owner lowers a bound. Only the history bound is read as written, because it caps what the queue itself trims
     * to and a live reference may keep the list a little above it; every other bound is compared on load against what
     * the save may carry at all, never against what the current settings would admit now.
     */
    public QueueLimits restoreLimits() {
        return new QueueLimits(
                Math.max(maxJobs, MAX_CONFIGURABLE_JOBS),
                Math.max(maxPlans, MAX_CONFIGURABLE_PLANS),
                maxStepsPerAdd,
                Math.max(maxArgsChars, MAX_CONFIGURABLE_ARGS_CHARS),
                maxArchives,
                maxAddChars,
                Math.max(maxQueueArgsChars, MAX_CONFIGURABLE_QUEUE_ARGS_CHARS));
    }

    /** The largest job bound a configuration may set (`tasks.queueMaxJobs`); a save written at it must load later. */
    public static final int MAX_CONFIGURABLE_JOBS = 128;
    /** The largest plan bound a configuration may set (`tasks.queueMaxPlans`). */
    public static final int MAX_CONFIGURABLE_PLANS = 16;
    /** The largest per-row argument payload a queue carries; it is fixed by the server settings, not configurable. */
    public static final int MAX_CONFIGURABLE_ARGS_CHARS = 8_192;
    /** The largest whole-queue argument payload a queue carries; fixed by the server settings. */
    public static final int MAX_CONFIGURABLE_QUEUE_ARGS_CHARS = 65_536;

    /**
     * The refusal an optional extra row of {@code size} argument characters would meet with {@code jobs} rows and
     * {@code usedArgsChars} already held, or null when it fits. The queue's own optional-row insert reports this as a
     * typed result instead of throwing, because such a row may simply wait for room.
     */
    public String extraRowRefusal(int jobs, int usedArgsChars, int size) {
        if (jobs + 1 > maxJobs) return "queue is full";
        if (size > maxArgsChars) return "arguments are too large";
        if (usedArgsChars + size > maxQueueArgsChars) return "queue arguments are too large";
        return null;
    }
}
