package dev.friendai.server.agent.coordination;

import dev.friendai.agent.coordination.TeamAdmission;
import dev.friendai.agent.coordination.TeamAssignment;
import dev.friendai.execution.queue.Job;

/**
 * One server's shared team admission: a single allowance per tick, fair across owners, that team orders ask before a
 * worker's queue is given another assignment. The tracker is server-thread state with no clock of its own, so a
 * replayed tick cannot hand out a second allowance and two owners cannot each spend a full one in the same tick.
 */
public final class TeamDispatch {

    private final TeamAdmission admission = new TeamAdmission();

    /** How many assignments of one owner may start on this tick, at most {@link TeamAdmission#MAX_PER_TICK} in all. */
    public int admit(java.util.UUID owner, int count, long tickId) {
        return admission.admit(owner, count, tickId);
    }

    /** What a restart may do with a reserved job found again, from its own row and the receipts already counted. */
    public TeamAssignment.Resume resumeOf(Job job, java.util.List<TeamAssignment.Outcome> receipts) {
        return TeamAssignment.resumeOf(job, receipts);
    }

    /** Forgets one owner's waiting request after its pending batch timed out or its team run was stopped. */
    public void cancel(java.util.UUID owner) {
        admission.cancel(owner);
    }

    /** Forgets waiting requests; used when the server stops and by tests. */
    public void reset() {
        admission.reset();
    }

    /** How many admissions each waiting owner still has queued, in the order they will be served. */
    public java.util.List<Integer> waitingCounts() {
        return admission.waitingCounts();
    }
}
