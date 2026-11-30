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
