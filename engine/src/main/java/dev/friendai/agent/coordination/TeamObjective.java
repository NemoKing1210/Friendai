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
            String blocker,
            java.util.List<UUID> prerequisites) {
        public Branch {
            if (id == null || role == null) throw new IllegalArgumentException("branch id and role are required");
            description = description == null ? "" : description;
            worker = worker;
            state = state == null ? State.PENDING : state;
            requested = Math.max(0, requested);
            verified = Math.max(0, Math.min(verified, requested == 0 ? verified : requested));
            blocker = blocker == null ? "" : blocker;
            // One optional predecessor stays the older, single-link shape; several are the join a parallel objective
            // needs. The first named prerequisite is mirrored into the legacy field so an older reader still sees one.
            java.util.List<UUID> joins = new java.util.ArrayList<>();
            if (prerequisites != null) joins.addAll(prerequisites);
            if (joins.isEmpty() && prerequisite != null) joins.add(prerequisite);
            prerequisites = joins.isEmpty() ? java.util.List.of() : java.util.List.copyOf(joins);
            prerequisite = prerequisites.isEmpty() ? null : prerequisites.getFirst();
        }

        /** Every predecessor branch that must verify before this one may start. */
        public java.util.List<UUID> joinPrerequisites() {
            return prerequisites;
        }

        /** The older single-predecessor shape, kept for callers and fixtures written before joins. */
        public Branch(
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
            this(id, role, description, prerequisite, worker, jobId, state, requested, verified, blocker, null);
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
        return add(role, description, prerequisite, requested, java.util.List.of());
    }

    /**
     * Adds a branch that waits for several predecessors: a parallel objective joins independent gather, scout and
     * craft branches before assembly. Every named prerequisite must already exist and be earlier.
     */
    public synchronized Branch add(
            Role role, String description, UUID prerequisite, int requested, java.util.List<UUID> prerequisites) {
        if (stopped) throw new IllegalStateException("the objective was stopped");
        if (branches.size() >= 32) throw new IllegalStateException("too many objective branches");
        if (prerequisite != null && !branches.containsKey(prerequisite)) {
            throw new IllegalArgumentException("unknown prerequisite branch");
        }
        if (prerequisites != null) {
            // A null entry, a duplicate or an unknown id is a malformed objective: accepting it would leave the branch
            // BLOCKED forever (a null source) or silently point at nothing. A self-reference cannot exist yet (the id
            // is created below), and a join to a later branch is impossible because only earlier ids exist.
            java.util.Set<UUID> seen = new java.util.HashSet<>();
            for (UUID join : prerequisites) {
                if (join == null) throw new IllegalArgumentException("a prerequisite branch must not be null");
                if (!seen.add(join)) throw new IllegalArgumentException("duplicate prerequisite branch");
                if (!branches.containsKey(join)) {
                    throw new IllegalArgumentException("unknown prerequisite branch");
                }
            }
        }
        UUID id = UUID.randomUUID();
        Branch branch = new Branch(
                id, role, description, prerequisite, null, 0L, State.PENDING, requested, 0, "", prerequisites);
        branches.put(id, branch);
        return branch;
    }

    /** Admits a pending branch to one worker and local job; its prerequisite must already be verified. */
    public synchronized Branch admit(UUID branchId, CompanionId worker, long jobId) {
        Branch branch = require(branchId);
        if (stopped || branch.terminal()) return branch;
        if (!prerequisitesVerified(branch)) {
            return replace(branch, State.BLOCKED, branch.verified(), "waiting for prerequisite");
        }
        if (worker == null || jobId < 1L) return branch;
        return replace(withWorker(branch, worker, jobId), State.ADMITTED, branch.verified(), "");
    }

    /**
     * Rebuilds a board persisted across a restart: ids, prerequisite joins, verified counts, worker attribution and
     * blockers are kept, and every recorded prerequisite must refer to an earlier branch with the same owner.
     */
    public static TeamObjective restore(UUID owner, String objective, List<Branch> stored) {
        TeamObjective restored = new TeamObjective(owner, objective);
        if (stored == null || stored.isEmpty() || stored.size() > 32) {
            throw new IllegalArgumentException("an objective needs 1 to 32 branches");
        }
        for (Branch branch : stored) {
            if (branch == null) throw new IllegalArgumentException("a restored branch must not be null");
            if (restored.branches.containsKey(branch.id())) {
                throw new IllegalArgumentException("duplicate restored branch id");
            }
            for (UUID prerequisite : branch.prerequisites) {
                if (!restored.branches.containsKey(prerequisite)) {
                    throw new IllegalArgumentException("a restored prerequisite must name an earlier branch");
                }
            }
            restored.branches.put(branch.id(), branch);
        }
        return restored;
    }

    /**
     * Admits a pending branch to one worker for work that runs outside the local job queue, such as an existing direct
     * physical handover. The prerequisite rule, state and worker binding are the same as an ordinary admission.
     */
    public synchronized Branch admitExternal(UUID branchId, CompanionId worker) {
        Branch branch = require(branchId);
        if (stopped || branch.terminal()) return branch;
        if (!prerequisitesVerified(branch)) {
            return replace(branch, State.BLOCKED, branch.verified(), "waiting for prerequisite");
        }
        if (worker == null) return branch;
        return replace(withWorker(branch, worker, 0L), State.ADMITTED, branch.verified(), "");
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

    /**
     * Returns a partially verified branch to dispatch for its remaining demand without losing the measured progress.
     * The caller bounds how many times a branch may be reissued.
     */
    public synchronized Branch retryRemaining(UUID branchId) {
        Branch branch = require(branchId);
        if (stopped || branch.terminal()) return branch;
        if (branch.requested() <= 0 || branch.verified() <= 0 || branch.verified() >= branch.requested()) {
            return branch;
        }
        return replace(branch, State.PENDING, branch.verified(), "");
    }

    /** Returns an interrupted branch to dispatch for its remaining demand under the existing retry bound. */
    public synchronized Branch requeue(UUID branchId) {
        Branch branch = require(branchId);
        if (stopped || branch.terminal()) return branch;
        if (branch.state() == State.PENDING || branch.state() == State.BLOCKED) return branch;
        return replace(branch, State.PENDING, branch.verified(), "");
    }

    /** Settles a branch as cancelled with its visible blocker, so the board and its dependents can close. */
    public synchronized Branch cancel(UUID branchId, String reason) {
        Branch branch = require(branchId);
        if (stopped || branch.terminal()) return branch;
        return replace(branch, State.CANCELLED, branch.verified(), reason == null ? "" : reason);
    }

    /**
     * Cancels every branch that depends, directly or transitively, on a failed branch, recording the inherited
     * blocker. Independent branches stay eligible and untouched.
     */
    public synchronized List<Branch> settleDependents(UUID prerequisiteId, String reason) {
        if (prerequisiteId == null) return List.of();
        java.util.Set<UUID> dead = new java.util.HashSet<>();
        dead.add(prerequisiteId);
        List<Branch> changed = new ArrayList<>();
        boolean progress = true;
        while (progress) {
            progress = false;
            for (Branch branch : List.copyOf(branches.values())) {
                if (branch.terminal() || dead.contains(branch.id())) continue;
                boolean depends = false;
                for (UUID prerequisite : branch.prerequisites) {
                    if (dead.contains(prerequisite)) {
                        depends = true;
                        break;
                    }
                }
                if (!depends) continue;
                Branch cancelled = replace(
                        branch,
                        State.CANCELLED,
                        branch.verified(),
                        "prerequisite unavailable: " + (reason == null ? "" : reason));
                changed.add(cancelled);
                dead.add(branch.id());
                progress = true;
            }
        }
        return List.copyOf(changed);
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
            if (!prerequisitesVerified(branch)) {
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
                branch.blocker(),
                branch.prerequisites);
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
                blocker,
                branch.prerequisites);
        branches.put(branch.id(), next);
        return next;
    }

    /** Whether every predecessor of this branch has verified; a branch with none is ready. */
    private boolean prerequisitesVerified(Branch branch) {
        for (UUID prerequisite : branch.prerequisites) {
            Branch source = branches.get(prerequisite);
            if (source == null || source.state() != State.VERIFIED) return false;
        }
        return true;
    }
}
