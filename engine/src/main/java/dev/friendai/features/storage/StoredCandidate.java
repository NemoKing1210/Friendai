package dev.friendai.features.storage;

/**
 * One matched record in a query, with its age and freshness verdict.
 *
 * <p>{@code verified} is the stronger fact: this query re-read the container itself (when it is still inside the
 * live window, in the current dimension, with a loaded chunk and read access), so the count is what the container
 * holds now. A row that is merely recent but was not re-read is remembered, and the two are reported apart.
 */
public record StoredCandidate(ContainerRecord record, int count, long ageTicks, boolean stale, boolean verified) {
    /** A record a caller cannot re-read: remembered, never verified. */
    public StoredCandidate(ContainerRecord record, int count, long ageTicks, boolean stale) {
        this(record, count, ageTicks, stale, false);
    }

    public StoredCandidate {
        if (record == null) {
            throw new IllegalArgumentException("record is required");
        }
        if (count <= 0) {
            throw new IllegalArgumentException("count must be positive");
        }
        if (ageTicks < 0) {
            throw new IllegalArgumentException("ageTicks must be non-negative");
        }
    }
}
