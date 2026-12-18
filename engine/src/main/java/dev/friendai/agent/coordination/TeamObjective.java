package dev.friendai.agent.coordination;

import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One shared multi-worker objective made of complementary branches (gather, craft, deliver, build, protect). Each
 * branch has a stable identity, an optional prerequisite, an eligible worker and a typed state; only verified world
 * evidence advances it and one unit is never credited twice. A single owner stop closes the whole board.
 */
public final class TeamObjective {
    public enum Role {
        GATHER,
        CRAFT,
        DELIVER,
        BUILD,
        PROTECT
    }

    public enum State {
        PENDING,
        ADMITTED,
        BLOCKED,
        VERIFIED,
        CANCELLED
    }

    public record Branch(
            UUID id,
            Role role,
            String description,
            UUID prerequisite,
            CompanionId worker,
            long jobId,
            State state,
            int requested,
            int verified,
            String blocker) {
        public Branch {
            if (id == null || role == null) throw new IllegalArgumentException("branch id and role are required");
            description = description == null ? "" : description;
            worker = worker;
            state = state == null ? State.PENDING : state;
            requested = Math.max(0, requested);
            verified = Math.max(0, Math.min(verified, requested == 0 ? verified : requested));
            blocker = blocker == null ? "" : blocker;
        }

        public boolean terminal() {
            return state == State.VERIFIED || state == State.CANCELLED;
        }
    }

    private final UUID owner;
    private final String objective;
    private final Map<UUID, Branch> branches = new LinkedHashMap<>();
    private boolean stopped;

    public TeamObjective(UUID owner, String objective) {
        if (owner == null) throw new IllegalArgumentException("owner");
        this.owner = owner;
        this.objective = objective == null ? "" : objective;
    }

    public UUID owner() {
        return owner;
    }

    public String objective() {
        return objective;
    }

    public synchronized Branch add(Role role, String description, UUID prerequisite, int requested) {
        if (stopped) throw new IllegalStateException("the objective was stopped");
        if (branches.size() >= 32) throw new IllegalStateException("too many objective branches");
        if (prerequisite != null && !branches.containsKey(prerequisite)) {
            throw new IllegalArgumentException("unknown prerequisite branch");
        }
        UUID id = UUID.randomUUID();
        Branch branch = new Branch(id, role, description, prerequisite, null, 0L, State.PENDING, requested, 0, "");
        branches.put(id, branch);
        return branch;
    }

    /** Admits a pending branch to one worker and local job; its prerequisite must already be verified. */
    public synchronized Branch admit(UUID branchId, CompanionId worker, long jobId) {
        Branch branch = require(branchId);
        if (stopped || branch.terminal()) return branch;
        if (branch.prerequisite() != null && branches.get(branch.prerequisite()).state() != State.VERIFIED) {
            return replace(branch, State.BLOCKED, branch.verified(), "waiting for prerequisite");
        }
        if (worker == null || jobId < 1L) return branch;
        return replace(withWorker(branch, worker, jobId), State.ADMITTED, branch.verified(), "");
    }

    /** Records verified progress from a real receipt; progress never exceeds the branch demand or advances twice. */
    public synchronized Branch verify(UUID branchId, int verified) {
        Branch branch = require(branchId);
        if (stopped || branch.state() == State.CANCELLED) return branch;
        int total = branch.requested() > 0
                ? Math.min(branch.requested(), Math.max(branch.verified(), verified))
                : Math.max(0, verified);
        boolean done = branch.requested() > 0 ? total >= branch.requested() : total > 0;
        return replace(branch, done ? State.VERIFIED : State.ADMITTED, total, "");
    }

    public synchronized Branch block(UUID branchId, String reason) {
        Branch branch = require(branchId);
        if (stopped || branch.terminal()) return branch;
        return replace(branch, State.BLOCKED, branch.verified(), reason);
    }

    public synchronized void stop() {
        stopped = true;
        for (Branch branch : List.copyOf(branches.values())) {
            if (!branch.terminal()) replace(branch, State.CANCELLED, branch.verified(), "owner stopped");
        }
    }

    public synchronized boolean stopped() {
        return stopped;
    }

    /** Whether every branch is verified; an empty objective is not complete. */
    public synchronized boolean complete() {
        return !branches.isEmpty() && branches.values().stream().allMatch(b -> b.state() == State.VERIFIED);
    }

    /** Branches whose prerequisite is verified (or absent) and which can be admitted right now. */
    public synchronized List<Branch> ready() {
        if (stopped) return List.of();
        List<Branch> result = new ArrayList<>();
        for (Branch branch : branches.values()) {
            if (branch.state() != State.PENDING && branch.state() != State.BLOCKED) continue;
            if (branch.prerequisite() != null
                    && branches.get(branch.prerequisite()).state() != State.VERIFIED) {
                continue;
            }
            result.add(branch);
        }
        return result;
    }

    public synchronized List<Branch> branches() {
        return List.copyOf(branches.values());
    }

    public synchronized Map<Role, Integer> verifiedByRole() {
        Map<Role, Integer> totals = new LinkedHashMap<>();
        for (Branch branch : branches.values()) {
            if (branch.state() == State.VERIFIED) totals.merge(branch.role(), 1, Integer::sum);
        }
        return totals;
    }

    private Branch require(UUID id) {
        Branch branch = id == null ? null : branches.get(id);
        if (branch == null) throw new IllegalArgumentException("unknown objective branch");
        return branch;
    }

    private Branch withWorker(Branch branch, CompanionId worker, long jobId) {
        return new Branch(
                branch.id(),
                branch.role(),
                branch.description(),
                branch.prerequisite(),
                worker,
                jobId,
                branch.state(),
                branch.requested(),
                branch.verified(),
                branch.blocker());
    }

    private Branch replace(Branch branch, State state, int verified, String blocker) {
        Branch next = new Branch(
                branch.id(),
                branch.role(),
                branch.description(),
                branch.prerequisite(),
                branch.worker(),
                branch.jobId(),
                state,
                branch.requested(),
                verified,
                blocker);
        branches.put(branch.id(), next);
        return next;
    }
}
