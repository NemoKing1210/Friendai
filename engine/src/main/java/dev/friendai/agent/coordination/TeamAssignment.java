package dev.friendai.agent.coordination;

import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.JobState;
import dev.friendai.foundation.companion.CompanionId;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
    /** Longest reminder fact {@link #blockerLine} renders for one unfinished outcome. */
    public static final int MAX_BLOCKER_LINE = 180;

    private TeamAssignment() {}

    /** A workload this policy can divide; anything else stays whole on one worker. */
    public enum Workload {
        TREE_FELLING("fell_tree"),
        BLOCK_MINING("mine_block_at"),
        UNSUPPORTED("");

        private final String tool;

        Workload(String tool) {
            this.tool = tool;
        }

        public String tool() {
            return tool;
        }

        /**
         * The workload a flat order's first tool name stands for. An order is only divisible when this policy knows
         * how to partition its targets; every other tool runs whole on one worker.
         */
        public static Workload ofTool(String tool) {
            if (tool == null) return UNSUPPORTED;
            for (Workload workload : values()) {
                if (!workload.tool.isEmpty() && workload.tool.equals(tool.strip())) return workload;
            }
            return UNSUPPORTED;
        }
    }

    /** A block position in the pure layer. */
    public record Cell(int x, int y, int z) implements Comparable<Cell> {
        /** Straight-line distance to another cell, for a cheap completion estimate with no pathfinding. */
        public double distanceTo(Cell other) {
            if (other == null) return Double.MAX_VALUE;
            double dx = x - other.x;
            double dy = y - other.y;
            double dz = z - other.z;
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        }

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

    /**
     * Which workers one owner may put on one order right now, measured by the world adapter: a body that is loaded,
     * not paused by the owner and not already running its own work. Distance and claims are filled in per target,
     * because a group moves together and any one of its targets being claimed excludes the whole worker.
     */
    public record Candidate(CompanionId id, boolean present, boolean paused, boolean busy, long creationOrder) {
        public Candidate {
            if (id == null) throw new IllegalArgumentException("id");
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
            List<WorkTarget> claims,
            int pickaxeTier,
            int axeTier,
            int healthPercent,
            int foodPoints,
            int load,
            Map<String, Integer> experience,
            Cell position) {
        public WorkerFacts {
            if (id == null) throw new IllegalArgumentException("id");
            claims = claims == null ? List.of() : List.copyOf(claims);
            pickaxeTier = Math.max(0, Math.min(5, pickaxeTier));
            axeTier = Math.max(0, Math.min(5, axeTier));
            healthPercent = Math.max(0, Math.min(100, healthPercent));
            foodPoints = Math.max(0, foodPoints);
            load = Math.max(0, load);
            experience = experience == null ? Map.of() : Map.copyOf(experience);
        }

        /** The pre-position shape: the worker's own cell is unknown, so only owner distance ranks. */
        public WorkerFacts(
                CompanionId id,
                boolean present,
                boolean paused,
                boolean busy,
                double distance,
                long creationOrder,
                List<WorkTarget> claims,
                int pickaxeTier,
                int axeTier,
                int healthPercent,
                int foodPoints,
                int load,
                Map<String, Integer> experience) {
            this(
                    id,
                    present,
                    paused,
                    busy,
                    distance,
                    creationOrder,
                    claims,
                    pickaxeTier,
                    axeTier,
                    healthPercent,
                    foodPoints,
                    load,
                    experience,
                    null);
        }

        /** The historical shape: unknown capabilities and a healthy idle body. */
        public WorkerFacts(
                CompanionId id,
                boolean present,
                boolean paused,
                boolean busy,
                double distance,
                long creationOrder,
                List<WorkTarget> claims) {
            this(id, present, paused, busy, distance, creationOrder, claims, 3, 3, 100, 20, 0, Map.of(), null);
        }

        /** The capability-aware shape before durable work experience was added. */
        public WorkerFacts(
                CompanionId id,
                boolean present,
                boolean paused,
                boolean busy,
                double distance,
                long creationOrder,
                List<WorkTarget> claims,
                int pickaxeTier,
                int axeTier,
                int healthPercent,
                int foodPoints,
                int load) {
            this(
                    id,
                    present,
                    paused,
                    busy,
                    distance,
                    creationOrder,
                    claims,
                    pickaxeTier,
                    axeTier,
                    healthPercent,
                    foodPoints,
                    load,
                    Map.of(),
                    null);
        }

        /** Verified experience for one workload as a soft preference; no tool, damage or speed is implied. */
        public int experienceFor(Workload workload) {
            if (experience.isEmpty()) return 0;
            var parsed = WorkExperience.Experience.fromPersisted(experience);
            return WorkExperience.bonus(parsed, workload);
        }

        /** Soft suitability for one workload: the matching durable tool is better, never an artificial boost. */
        public int capability(Workload workload) {
            if (workload == Workload.BLOCK_MINING) return pickaxeTier;
            if (workload == Workload.TREE_FELLING) return axeTier;
            return Math.max(pickaxeTier, axeTier);
        }

        /** The straight-line distance to a target's base, or {@link Double#MAX_VALUE} when the worker cell is unknown. */
        public double targetDistance(WorkTarget target) {
            if (position == null || target == null) return Double.MAX_VALUE;
            return position.distanceTo(target.base());
        }

        /** Busy, injured or overburdened bodies are deprioritized behind equally capable healthy idle siblings. */
        public int suitability() {
            int score = 0;
            if (healthPercent >= 60) score += 4;
            else if (healthPercent >= 30) score += 2;
            if (foodPoints >= 6) score += 2;
            if (busy) score -= 6;
            score -= Math.min(4, load);
            return score;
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

    /** One worker's measured share, with the original category of evidence and any concrete blocker. */
    public record Outcome(
            AssignmentRef ref,
            String itemId,
            int requested,
            int verified,
            boolean blocked,
            TaskWorkResult.Evidence evidence,
            String blocker) {
        public Outcome(AssignmentRef ref, String itemId, int requested, int verified, boolean blocked) {
            this(ref, itemId, requested, verified, blocked, null, "");
        }

        public Outcome {
            if (ref == null) throw new IllegalArgumentException("ref");
            itemId = itemId == null ? "" : itemId;
            blocker = blocker == null ? "" : blocker;
            requested = Math.max(0, requested);
            verified = Math.max(0, Math.min(verified, requested));
        }

        public int remaining() {
            return requested - verified;
        }

        public boolean complete() {
            return remaining() == 0;
        }
    }

    /**
     * One bounded reminder fact for a blocked or unfinished outcome: worker, measured share, item and blocker. An
     * outcome whose whole request is verified and unblocked returns an empty string.
     */
    public static String blockerLine(String workerName, Outcome outcome) {
        if (outcome == null || (outcome.complete() && !outcome.blocked())) {
            return "";
        }
        String who = workerName == null || workerName.isBlank() ? "a teammate" : workerName.strip();
        StringBuilder line = new StringBuilder(who).append(": ");
        if (outcome.requested() > 0) {
            line.append(outcome.verified()).append('/').append(outcome.requested());
            if (!outcome.itemId().isBlank()) {
                line.append(' ').append(outcome.itemId());
            }
            line.append(' ');
        } else if (!outcome.itemId().isBlank()) {
            line.append(outcome.itemId()).append(' ');
        }
        line.append(outcome.blocked() ? "blocked" : "unfinished");
        if (!outcome.blocker().isBlank()) {
            line.append(" — ").append(outcome.blocker());
        }
        return line.length() <= MAX_BLOCKER_LINE ? line.toString() : line.substring(0, MAX_BLOCKER_LINE - 1) + "…";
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

    /**
     * The exact reserved target a job's tool arguments name, in this policy's own terms, or null for any job that is
     * not an exact-target felling. This is the durable identity a team order carries across a restart: the job's own
     * arguments, never a second store.
     */
    public static WorkTarget targetOf(Job job) {
        if (job == null || job.args() == null) {
            return null;
        }
        if (Workload.BLOCK_MINING.tool().equals(job.tool())) {
            return miningTargetOf(job);
        }
        if (!Workload.TREE_FELLING.tool().equals(job.tool())
                || !job.args().has("target")
                || !job.args().get("target").isJsonObject()) {
            return null;
        }
        try {
            var target = job.args().getAsJsonObject("target");
            String dimension = target.has("dimension") ? target.get("dimension").getAsString() : "";
            Cell base = new Cell(
                    target.get("base_x").getAsInt(),
                    target.get("base_y").getAsInt(),
                    target.get("base_z").getAsInt());
            List<Cell> logs = new ArrayList<>();
            for (var element : target.getAsJsonArray("logs")) {
                var log = element.getAsJsonObject();
                logs.add(new Cell(
                        log.get("x").getAsInt(),
                        log.get("y").getAsInt(),
                        log.get("z").getAsInt()));
            }
            return new WorkTarget(dimension, base, logs);
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    /**
     * One exact block a team mining assignment reserved: its coordinates and dimension are the identity a restart
     * re-reads from the job arguments. An ordinary pointed call has no dimension argument and stays outside this.
     */
    private static WorkTarget miningTargetOf(Job job) {
        var args = job.args();
        if (!args.has("dimension") || !args.has("x") || !args.has("y") || !args.has("z")) {
            return null;
        }
        try {
            String dimension = args.get("dimension").getAsString();
            Cell cell = new Cell(
                    args.get("x").getAsInt(),
                    args.get("y").getAsInt(),
                    args.get("z").getAsInt());
            return new WorkTarget(dimension, cell, List.of(cell));
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    /**
     * The first target that no queue already names, live or settled; null when every target has a row. A restart
     * re-reads the same queues and reaches the same answer, so it neither repeats finished work nor loses an
     * unfinished reservation.
     */
    public static WorkTarget nextUnreserved(List<WorkTarget> targets, List<List<Job>> jobsByWorker) {
        if (targets == null) return null;
        for (WorkTarget target : targets) {
            if (jobNaming(jobsByWorker, target) == null) return target;
        }
        return null;
    }

    /**
     * What a restart may do with a reserved job whose work it finds again: still queued or running, settled with its
     * whole receipt verified, settled with no receipt at all (safe to queue again from the start), or settled with
     * only part of its work measured, which is uncertain and stays visibly blocked instead of being repeated.
     */
    public static Resume resumeOf(Job job, List<Outcome> receipts) {
        if (job != null && Job.TEAM_STOPPED.equals(job.result())) return Resume.STOPPED;
        if (job == null || !JobQueue.terminal(job)) return Resume.PENDING;
        if (job.state() == JobState.DONE && receipts != null && !receipts.isEmpty()) {
            boolean complete = true;
            for (Outcome outcome : receipts) complete &= outcome.complete();
            if (complete) return Resume.FINISHED;
        }
        if (receipts == null || receipts.isEmpty()) return Resume.REQUEUE;
        return Resume.BLOCKED;
    }

    private static Job jobNaming(List<List<Job>> jobsByWorker, WorkTarget target) {
        if (jobsByWorker == null) return null;
        for (List<Job> jobs : jobsByWorker) {
            if (jobs == null) continue;
            for (Job job : jobs) {
                if (target.equals(targetOf(job))) return job;
            }
        }
        return null;
    }

    /** What a restart may do with a saved reserved job. */
    public enum Resume {
        /** Still queued or running: the queue itself carries it. */
        PENDING,
        /** Settled with every line verified: nothing is repeated and the receipt already counts. */
        FINISHED,
        /** Settled with no receipt: the reserved target may be queued again from its start. */
        REQUEUE,
        /** Settled with a partial receipt: part of its work may have landed, so it is parked as visibly blocked. */
        BLOCKED,
        /** The owner stopped the team order: admission stays closed across a restart and work is never re-queued. */
        STOPPED
    }

    /**
     * What a restart does with a reserved job once it has looked at the world, not only at the queue: a reservation
     * whose work shows as finished is never repeated, one whose whole tree is gone from a settled row is reclaimed,
     * one still queued is left alone, and one whose reserved logs stand is repeated from what survives.
     */
    public enum Reconcile {
        /** The job is still queued or running and its reserved logs stand; the queue owns it. */
        PENDING,
        /** Its row says done, or its receipts are all verified: nothing is repeated. */
        FINISHED,
        /** A settled row measured nothing and its footprint is gone; the token is reclaimed, nothing is cut. */
        RECLAIM,
        /** Nothing of it was measured and some of its logs still stand; the work may start over on those. */
        REPEAT,
        /** Its own work may have landed, or its token is closed; it stays visibly blocked for the owner. */
        PARK
    }

    /**
     * Reconciles one reserved job with the world before a restart dispatches it. {@code stillStanding} re-reads the
     * reserved footprint in the job's own dimension and returns the cells that still hold the named wood, or
     * {@code null} when the world cannot answer — a chunk that is not loaded, a body in another dimension. "Cannot
     * tell" is never "gone": an unverified reservation is parked for the owner instead of reclaimed, because a tree
     * that nobody looked at may still be standing. A reserved job that names no footprint, or a count that
     * contradicts it, is never turned into an open tree search.
     *
     * @param standing the cells of the reserved footprint that still match, or null when the world cannot tell
     * @param reserved how many cells the reservation named originally
     */
    public static Reconcile reconcile(
            Job job, java.util.function.Function<WorkTarget, List<Cell>> stillStanding, int reserved) {
        return reconcile(job, stillStanding, reserved, List.of());
    }

    /** The same reconciliation with the receipts the order already counted for this job. */
    public static Reconcile reconcile(
            Job job,
            java.util.function.Function<WorkTarget, List<Cell>> stillStanding,
            int reserved,
            List<Outcome> receipts) {
        if (job != null && Job.TEAM_STOPPED.equals(job.result())) return Reconcile.PARK;
        WorkTarget target = job == null ? null : targetOf(job);
        if (target == null || reserved <= 0 || target.footprint().size() > reserved) return Reconcile.PARK;
        if (receipts != null && !receipts.isEmpty()) {
            boolean complete = true;
            for (Outcome outcome : receipts) complete &= outcome.complete();
            return complete ? Reconcile.FINISHED : Reconcile.PARK;
        }
        List<Cell> standing = stillStanding == null ? null : stillStanding.apply(target);
        if (standing == null) return Reconcile.PARK;
        if (standing.isEmpty()) {
            // Nothing of the reservation stands. A settled row that measured nothing is reclaimed; a row that was
            // still running may have cut its tree before it could acknowledge that, so it stays blocked instead of
            // claiming work it cannot prove.
            return job != null && JobQueue.terminal(job) ? Reconcile.RECLAIM : Reconcile.PARK;
        }
        if (job == null || !JobQueue.terminal(job)) return Reconcile.PENDING;
        if (job.state() == JobState.DONE) return Reconcile.FINISHED;
        return Reconcile.REPEAT;
    }

    /**
     * The live body that speaks for the order: the earliest eligible candidate in the coordinator's dimension. A
     * restart re-derives it from the same facts, so a late answer from a previous speaker is recognized as stale.
     */
    public static CompanionId speakingCoordinator(List<Candidate> candidates) {
        return eligible(candidates).stream().map(Candidate::id).findFirst().orElse(null);
    }

    private static List<Candidate> eligible(List<Candidate> candidates) {
        if (candidates == null) return List.of();
        return candidates.stream()
                .filter(candidate -> candidate.present() && !candidate.paused() && !candidate.busy())
                .sorted(java.util.Comparator.comparingLong(Candidate::creationOrder)
                        .thenComparing(Candidate::id))
                .toList();
    }

    /**
     * An explicit stop of team work, kept as facts a restart can re-read: the assignments it closed and their workers.
     * A team-stop stops each of those workers and, more importantly, closes admission for those assignment ids so a
     * reconnection or a reload cannot silently re-queue a closed order; an independent order on a shared body is not
     * named here and keeps running.
     */
    public record TeamStop(List<UUID> assignmentIds, List<CompanionId> workers, long closedAtTick) {
        public TeamStop {
            assignmentIds = assignmentIds == null ? List.of() : List.copyOf(assignmentIds);
            workers = workers == null ? List.of() : List.copyOf(workers);
        }

        /** The same stop after one more assignment was closed. */
        public TeamStop closing(Assignment assignment) {
            if (assignment == null || assignmentIds.contains(assignment.assignmentId())) return this;
            List<UUID> ids = new ArrayList<>(assignmentIds);
            ids.add(assignment.assignmentId());
            List<CompanionId> bodies = new ArrayList<>(workers);
            if (!bodies.contains(assignment.worker())) bodies.add(assignment.worker());
            return new TeamStop(ids, bodies, closedAtTick);
        }

        public boolean closed(Assignment assignment) {
            return assignment != null && assignmentIds.contains(assignment.assignmentId());
        }

        public boolean touches(CompanionId worker) {
            return worker != null && workers.contains(worker);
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
    /** The distance from one worker to the nearest target it could take, or the owner distance when unknown. */
    private static double nearestTargetDistance(WorkerFacts worker, List<WorkTarget> targets) {
        if (worker == null || targets == null || targets.isEmpty()) return Double.MAX_VALUE;
        double best = Double.MAX_VALUE;
        for (WorkTarget target : targets) {
            double distance = worker.targetDistance(target);
            if (distance < best) best = distance;
        }
        return best == Double.MAX_VALUE ? worker.distance() : best;
    }

    public static Decision allocate(TeamOrder order, List<WorkerFacts> workers, List<WorkTarget> targets) {
        List<WorkerFacts> eligible = workers == null
                ? List.of()
                : workers.stream()
                        .filter(WorkerFacts::eligible)
                        .sorted(java.util.Comparator.comparingInt(
                                        (WorkerFacts worker) -> -worker.capability(order.workload()))
                                .thenComparingInt(worker -> -worker.suitability())
                                .thenComparingInt(worker -> -worker.experienceFor(order.workload()))
                                // Predicted completion: an eligible worker nearest any target finishes first, so it
                                // outranks one that merely stands near the owner. Unknown positions fall back to the
                                // owner distance.
                                .thenComparingDouble(worker -> nearestTargetDistance(worker, targets))
                                .thenComparingDouble(WorkerFacts::distance)
                                .thenComparingLong(WorkerFacts::creationOrder)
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
        List<List<WorkTarget>> remaining = new ArrayList<>(groups(free));
        // Each eligible worker, in the predicted-completion order, takes the group nearest its own position, so a
        // worker beside a target finishes it before one that would only walk to it. A worker with an unknown position
        // takes the earliest remaining group, keeping the old stable order.
        for (WorkerFacts owner : eligible) {
            if (remaining.isEmpty()) break;
            if (owning.contains(owner.id())) continue;
            int bestIndex = 0;
            double bestDistance = Double.MAX_VALUE;
            for (int i = 0; i < remaining.size(); i++) {
                for (WorkTarget target : remaining.get(i)) {
                    double distance = owner.targetDistance(target);
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        bestIndex = i;
                    }
                }
            }
            List<WorkTarget> group = remaining.remove(bestIndex);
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
        for (List<WorkTarget> group : remaining) unassigned.addAll(group);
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
            outcomes.add(new Outcome(
                    ref, line.itemId(), line.requested(), line.verified(), blocked, line.evidence(), result.blocker()));
        }
        return outcomes;
    }

    /** A successful ordinary job can settle without a measured quantity; exact crew targets still need a receipt. */
    public static List<Outcome> settled(
            AssignmentRef ref, TaskDisposition disposition, TaskWorkResult work, boolean requiresReceipt) {
        boolean blocked = disposition != TaskDisposition.SUCCESS;
        List<Outcome> measured = receipts(ref, work, blocked);
        if (!measured.isEmpty()) return measured;
        return List.of(
                new Outcome(ref, "", 0, 0, blocked || requiresReceipt, null, work == null ? "" : work.blocker()));
    }

    /** The bounded recovery choice after a worker's terminal failure on an unfinished team order. */
    public enum Recovery {
        /** Nothing remains to recover. */
        NONE,
        /** Re-run the failed work on another eligible worker. */
        REASSIGN,
        /** Re-run the remaining work on the same worker when it is still eligible and no sibling can take it. */
        RETRY,
        /** Keep the measured remainder as an explicit blocker instead of repeating work. */
        BLOCKED
    }

    /** How many recovery waves one team run may start; bounded so an unavailable route never loops forever. */
    public static final int MAX_RECOVERY_ATTEMPTS = 1;

    /**
     * Decides what a run may do with work a terminal failure left unfinished. Verified receipts keep their measured
     * quantities; only an incomplete remainder is eligible. A stopped run never restarts, an exhausted recovery
     * budget or an ineligible workforce ends honestly blocked, a different eligible sibling takes the work first, and
     * the failed worker is only retried when it is the sole eligible body.
     */
    public record RecoveryChoice(Recovery kind, int remaining, String reason, CompanionId worker) {
        public RecoveryChoice {
            kind = kind == null ? Recovery.BLOCKED : kind;
            remaining = Math.max(0, remaining);
            reason = reason == null ? "" : reason;
        }
    }

    public static RecoveryChoice recovery(
            Report report,
            int remainingTargets,
            List<WorkerFacts> workers,
            CompanionId failedWorker,
            boolean stopped,
            int attempts) {
        int remaining = report == null ? 0 : report.remaining();
        if (report != null && report.complete() && remainingTargets == 0) {
            return new RecoveryChoice(Recovery.NONE, 0, "", null);
        }
        if (stopped) {
            return new RecoveryChoice(Recovery.BLOCKED, remaining, "stopped", null);
        }
        if (attempts >= MAX_RECOVERY_ATTEMPTS) {
            return new RecoveryChoice(Recovery.BLOCKED, remaining, "recovery-limit", null);
        }
        List<WorkerFacts> eligible = workers == null
                ? List.of()
                : workers.stream().filter(WorkerFacts::eligible).toList();
        if (eligible.isEmpty()) {
            return new RecoveryChoice(Recovery.BLOCKED, remaining, "no-eligible-worker", null);
        }
        for (WorkerFacts candidate : eligible) {
            if (failedWorker == null || !candidate.id().equals(failedWorker)) {
                return new RecoveryChoice(Recovery.REASSIGN, remaining, "", candidate.id());
            }
        }
        if (failedWorker != null) {
            return new RecoveryChoice(Recovery.RETRY, remaining, "", failedWorker);
        }
        return new RecoveryChoice(Recovery.BLOCKED, remaining, "no-eligible-worker", null);
    }

    /**
     * Combines a failed partial receipt with its recovered attempt for the same order line: the original requested
     * quantity is the denominator, verified work adds up without exceeding it, and only the recovery attempt's final
     * blocker and evidence decide the settled state.
     */
    public static List<Outcome> merged(Outcome earlier, Outcome retry) {
        if (earlier == null) return List.of(retry);
        if (retry == null) return List.of(earlier);
        int requested = Math.max(earlier.requested(), retry.requested());
        int verified = Math.min(requested, Math.max(0, earlier.verified() + retry.verified()));
        return List.of(new Outcome(
                retry.ref(),
                earlier.itemId().isBlank() ? retry.itemId() : earlier.itemId(),
                requested,
                verified,
                retry.blocked(),
                retry.evidence() != null ? retry.evidence() : earlier.evidence(),
                retry.blocker().isBlank() ? earlier.blocker() : retry.blocker()));
    }

    /** Sums the receipts, counting each worker and each blocked assignment only once. */
    public static Report summarize(List<Outcome> outcomes) {
        if (outcomes == null || outcomes.isEmpty()) return new Report(0, 0, 0, 0, 0);
        int requested = 0;
        int verified = 0;
        java.util.Set<AssignmentRef> blocked = new java.util.HashSet<>();
        java.util.Set<CompanionId> workers = new java.util.HashSet<>();
        for (Outcome outcome : outcomes) {
            requested += outcome.requested();
            verified += outcome.verified();
            workers.add(outcome.ref().worker());
            if (outcome.blocked()) blocked.add(outcome.ref());
        }
        return new Report(requested, verified, Math.max(0, requested - verified), workers.size(), blocked.size());
    }

    static UUID assignmentId(CompanionId worker, WorkTarget target) {
        return UUID.nameUUIDFromBytes(
                ("friendai:team-assignment:" + worker + "/" + target.key()).getBytes(StandardCharsets.UTF_8));
    }
}
