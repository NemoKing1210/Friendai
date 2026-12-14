package dev.friendai.agent.coordination;

import dev.friendai.execution.TaskWorkResult;
import dev.friendai.foundation.companion.CompanionId;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * How one explicit team order is divided across the owner's eligible companions.
 *
 * <p>Pure on purpose: the world adapter measures each worker's eligibility and each target's footprint, and this
 * policy decides who works on what. Every target belongs to exactly one worker, targets whose footprints touch are
 * serialized on one worker rather than cut in parallel, and a target another worker still claims is never handed out
 * again. The decision is a stable function of its inputs, so a recheck after a restart reaches the same split.
 */
public final class TeamAssignment {
    /** The most workers one owner order may run at once until the team milestone widens it. */
    public static final int MAX_WORKERS = 4;
    /** How far a worker may be from its target to be considered for the order, in blocks. */
    public static final double MAX_DISTANCE = 64.0;
    /** How many disjoint target groups one worker may take in a single order. */
    public static final int MAX_TARGETS_PER_WORKER = 8;

    private TeamAssignment() {}

    /** A workload this policy can divide; anything else stays whole on one worker. */
    public enum Workload {
        TREE_FELLING("fell_tree"),
        UNSUPPORTED("");

        private final String tool;

        Workload(String tool) {
            this.tool = tool;
        }

        public String tool() {
            return tool;
        }
    }

    /** A block position in the pure layer. */
    public record Cell(int x, int y, int z) implements Comparable<Cell> {
        @Override
        public int compareTo(Cell other) {
            int byX = Integer.compare(x, other.x);
            if (byX != 0) return byX;
            int byY = Integer.compare(y, other.y);
            return byY != 0 ? byY : Integer.compare(z, other.z);
        }
    }

    /**
     * One whole world target: a dimension, its resolved base and every block the work may touch. A footprint is
     * normalized to a sorted, duplicate-free list, so two recordings of the same tree compare equal.
     */
    public record WorkTarget(String dimension, Cell base, List<Cell> footprint) {
        public WorkTarget {
            dimension = dimension == null ? "" : dimension.strip();
            if (base == null) throw new IllegalArgumentException("base");
            if (footprint == null || footprint.isEmpty()) throw new IllegalArgumentException("footprint");
            footprint = footprint.stream().distinct().sorted().toList();
        }

        /** A stable text token for logs and refusal messages. */
        public String key() {
            return dimension + "/" + base.x() + "," + base.y() + "," + base.z();
        }

        /** Two targets in the same dimension share a block, so they may never be cut in parallel. */
        public boolean overlaps(WorkTarget other) {
            if (other == null || !dimension.equals(other.dimension)) return false;
            for (Cell cell : footprint) {
                if (other.footprint.contains(cell)) return true;
            }
            return false;
        }
    }

    /** What the adapter measured about one candidate worker; nothing here is inferred by this policy. */
    public record WorkerFacts(
            CompanionId id,
            boolean present,
            boolean paused,
            boolean busy,
            double distance,
            long creationOrder,
            List<WorkTarget> claims) {
        public WorkerFacts {
            if (id == null) throw new IllegalArgumentException("id");
            claims = claims == null ? List.of() : List.copyOf(claims);
        }

        /**
         * Ready to take team work now: loaded, not paused by the owner, not already on a job, holding no live claim
         * of its own, and near enough. A body with a live claim is at work even when the adapter did not mark it
         * busy, and the claim it holds protects its target from a second order.
         */
        public boolean eligible() {
            return present && !paused && !busy && claims.isEmpty() && distance <= MAX_DISTANCE;
        }

        /** Whether this worker still holds a live claim on a target, directly or through a shared footprint. */
        public boolean holds(WorkTarget target) {
            for (WorkTarget claim : claims) {
                if (claim.overlaps(target)) return true;
            }
            return false;
        }
    }

    /** The order as the owner gave it: a workload, its tool and, when the owner named one, a quantity. */
    public record TeamOrder(Workload workload, int quantity) {
        public TeamOrder {
            if (workload == null) throw new IllegalArgumentException("workload");
            quantity = Math.max(0, quantity);
        }

        public boolean supported() {
            return workload != Workload.UNSUPPORTED;
        }
    }

    /** One target handed to one worker; the id is stable for the same worker and target. */
    public record Assignment(UUID assignmentId, CompanionId worker, WorkTarget target) {
        public Assignment {
            if (assignmentId == null) throw new IllegalArgumentException("assignmentId");
            if (worker == null) throw new IllegalArgumentException("worker");
            if (target == null) throw new IllegalArgumentException("target");
        }

        /** The assignment once its work has a local job number. */
        public AssignmentRef withJob(long localJobId) {
            return new AssignmentRef(assignmentId, worker, localJobId);
        }
    }

    /** The durable link between one assignment token and the enqueued local job that carries it out. */
    public record AssignmentRef(UUID assignmentId, CompanionId worker, long localJobId) {
        public AssignmentRef {
            if (assignmentId == null) throw new IllegalArgumentException("assignmentId");
            if (worker == null) throw new IllegalArgumentException("worker");
            if (localJobId < 1) throw new IllegalArgumentException("localJobId");
        }
    }

    /** What the policy decided: split work, one whole worker, or nothing and why. */
    public record Decision(Kind kind, List<Assignment> assignments, List<WorkTarget> unassigned, String reason) {
        public enum Kind {
            ASSIGNED,
            SINGLE_WORKER,
            BLOCKED
        }

        public Decision {
            if (kind == null) throw new IllegalArgumentException("kind");
            assignments = assignments == null ? List.of() : List.copyOf(assignments);
            unassigned = unassigned == null ? List.of() : List.copyOf(unassigned);
            reason = reason == null ? "" : reason;
        }

        /** The targets this decision handed out, in the order they were assigned. */
        public List<WorkTarget> assignedTargets() {
            return assignments.stream().map(Assignment::target).toList();
        }
    }

    /** One worker's measured share of the order, as a receipt reports it. */
    public record Outcome(AssignmentRef ref, String itemId, int requested, int verified, boolean blocked) {
        public Outcome {
            if (ref == null) throw new IllegalArgumentException("ref");
            itemId = itemId == null ? "" : itemId;
            requested = Math.max(0, requested);
            verified = Math.max(0, Math.min(verified, requested));
        }

        public int remaining() {
            return requested - verified;
        }
    }

    /**
     * What a stop aimed at team work covers, as data: the whole order or one assignment of it. The owner's plain stop
     * keeps its existing meaning per body; this record lets a team stop name its scope without a second stop verb.
     */
    public record StopRequest(Scope scope, UUID assignmentId) {
        public enum Scope {
            /** Every assignment of the order stops; independent orders on the same body continue. */
            ORDER,
            /** One assignment stops; its untouched remainder may be reassigned. */
            ASSIGNMENT
        }

        public StopRequest {
            if (scope == null) throw new IllegalArgumentException("scope");
            if (scope == Scope.ASSIGNMENT && assignmentId == null) {
                throw new IllegalArgumentException("an assignment stop names its assignment");
            }
        }

        public static StopRequest order() {
            return new StopRequest(Scope.ORDER, null);
        }

        public static StopRequest assignment(UUID id) {
            return new StopRequest(Scope.ASSIGNMENT, id);
        }
    }

    /** The order's verified and remaining quantities, summed across its workers. */
    public record Report(int requested, int verified, int remaining, int workers, int blocked) {
        public boolean complete() {
            return remaining == 0 && blocked == 0;
        }
    }

    /**
     * Divides {@code targets} across the eligible workers.
     *
     * <p>Claimed targets are left out first, then touching footprints are grouped so they are cut one after another
     * on one worker, then the groups are dealt in a stable order: eligible workers by creation order, groups by
     * base. A workload this policy cannot divide safely runs whole on the first eligible worker.
     */
    public static Decision allocate(TeamOrder order, List<WorkerFacts> workers, List<WorkTarget> targets) {
        List<WorkerFacts> eligible = workers == null
                ? List.of()
                : workers.stream()
                        .filter(WorkerFacts::eligible)
                        .sorted(java.util.Comparator.comparingLong(WorkerFacts::creationOrder)
                                .thenComparing(WorkerFacts::id))
                        .toList();
        List<WorkTarget> wanted = targets == null ? List.of() : targets;
        if (eligible.isEmpty()) {
            return new Decision(Decision.Kind.BLOCKED, List.of(), wanted, "no-eligible-worker");
        }
        if (wanted.isEmpty()) {
            return new Decision(Decision.Kind.BLOCKED, List.of(), List.of(), "no-target");
        }
        WorkerFacts keeper = eligible.getFirst();
        if (!order.supported()) {
            Assignment whole =
                    new Assignment(assignmentId(keeper.id(), wanted.getLast()), keeper.id(), wanted.getLast());
            List<WorkTarget> rest = wanted.subList(0, wanted.size() - 1);
            return new Decision(Decision.Kind.SINGLE_WORKER, List.of(whole), List.copyOf(rest), "one-worker");
        }
        // A target another worker still claims is not offered again: its order keeps the claim protected.
        List<WorkTarget> free = wanted.stream()
                .filter(target -> workers.stream().noneMatch(worker -> worker.holds(target)))
                .toList();
        if (free.isEmpty()) {
            return new Decision(Decision.Kind.BLOCKED, List.of(), List.of(), "all-targets-claimed");
        }
        List<Assignment> assignments = new ArrayList<>();
        List<WorkTarget> unassigned = new ArrayList<>();
        java.util.Set<CompanionId> owning = new java.util.HashSet<>();
        for (List<WorkTarget> group : groups(free)) {
            // One group of touching footprints per worker in this slice: the whole group is cut one target after
            // another on one worker, and the next group goes to the next eligible worker. The rest waits.
            WorkerFacts owner = null;
            for (WorkerFacts candidate : eligible) {
                if (!owning.contains(candidate.id())) {
                    owner = candidate;
                    break;
                }
            }
            if (owner == null) {
                unassigned.addAll(group);
                continue;
            }
            owning.add(owner.id());
            int share = 0;
            for (WorkTarget target : group) {
                if (share == MAX_TARGETS_PER_WORKER) {
                    unassigned.add(target);
                    continue;
                }
                assignments.add(new Assignment(assignmentId(owner.id(), target), owner.id(), target));
                share++;
            }
        }
        Decision.Kind kind;
        if (!order.supported() || (allShareOneWorker(assignments) && assignments.size() > 1)) {
            kind = Decision.Kind.SINGLE_WORKER;
        } else {
            kind = Decision.Kind.ASSIGNED;
        }
        return new Decision(kind, assignments, unassigned, assignments.isEmpty() ? "no-assignment" : "");
    }

    /** Targets with touching footprints in one group, groups in the order their first target was given. */
    private static List<List<WorkTarget>> groups(List<WorkTarget> targets) {
        List<List<WorkTarget>> groups = new ArrayList<>();
        for (WorkTarget target : targets) {
            List<WorkTarget> joined = null;
            for (List<WorkTarget> group : groups) {
                if (group.stream().anyMatch(member -> member.overlaps(target))) {
                    if (joined == null) {
                        joined = group;
                    } else {
                        joined.addAll(group);
                        group.clear();
                    }
                }
            }
            if (joined == null) {
                joined = new ArrayList<>();
                groups.add(joined);
            }
            joined.add(target);
        }
        groups.removeIf(group -> group.isEmpty());
        return groups;
    }

    private static boolean allShareOneWorker(List<Assignment> assignments) {
        CompanionId first = assignments.getFirst().worker();
        return assignments.stream().allMatch(assignment -> assignment.worker().equals(first));
    }

    /**
     * Reads one job's existing receipt into the order's shape: each measured line becomes one outcome of the
     * assignment that ran the job, so the aggregate is derived from {@link TaskWorkResult}, not a second accounting.
     */
    public static List<Outcome> receipts(AssignmentRef ref, TaskWorkResult result, boolean blocked) {
        if (ref == null || result == null) return List.of();
        List<Outcome> outcomes = new ArrayList<>(result.lines().size());
        for (TaskWorkResult.Line line : result.lines()) {
            outcomes.add(new Outcome(ref, line.itemId(), line.requested(), line.verified(), blocked));
        }
        return outcomes;
    }

    /** Sums per-assignment receipts into the order's aggregate result; workers are counted once each. */
    public static Report summarize(List<Outcome> outcomes) {
        if (outcomes == null || outcomes.isEmpty()) return new Report(0, 0, 0, 0, 0);
        int requested = 0;
        int verified = 0;
        int blocked = 0;
        java.util.Set<CompanionId> workers = new java.util.LinkedHashSet<>();
        for (Outcome outcome : outcomes) {
            requested += outcome.requested();
            verified += outcome.verified();
            workers.add(outcome.ref().worker());
            if (outcome.blocked()) blocked++;
        }
        return new Report(requested, verified, Math.max(0, requested - verified), workers.size(), blocked);
    }

    static UUID assignmentId(CompanionId worker, WorkTarget target) {
        return UUID.nameUUIDFromBytes(
                ("friendai:team-assignment:" + worker + "/" + target.key()).getBytes(StandardCharsets.UTF_8));
    }
}
