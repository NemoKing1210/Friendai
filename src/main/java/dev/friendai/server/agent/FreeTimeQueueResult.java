package dev.friendai.server.agent;

import java.util.Optional;

/** What one free-time enqueue produced: the new plan id, or the queue's refusal text when it refused the plan. */
record FreeTimeQueueResult(Optional<Long> planId, String refusal) {
    static FreeTimeQueueResult queued(long planId) {
        return new FreeTimeQueueResult(Optional.of(planId), "");
    }

    static FreeTimeQueueResult refused(String refusal) {
        return new FreeTimeQueueResult(Optional.empty(), refusal == null ? "" : refusal);
    }

    boolean isQueued() {
        return planId.isPresent();
    }
}
