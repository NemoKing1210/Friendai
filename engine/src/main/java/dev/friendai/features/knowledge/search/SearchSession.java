package dev.friendai.features.knowledge.search;

import dev.friendai.foundation.spatial.Pos;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Pure goal-level search state machine; it makes decisions but never moves the companion. Its tick budget counts
 * task ticks, so time spent waiting in a queue or for a model turn costs nothing.
 */
public final class SearchSession {
    public enum Phase {
        PREPARE,
        CHOOSE_FRONTIER,
        TRAVEL,
        INSPECT,
        EVALUATE,
        RETURN,
        COMPLETE,
        FAILED,
        INTERRUPTED
    }

    public enum Reason {
        CONTINUE,
        DISCOVERED,
        NO_FRONTIER,
        NOT_READY,
        BLOCKED,
        BUDGET_RESERVE,
        RETURNED,
        WRONG_DIMENSION,
        LIMIT_REACHED,
        INTERRUPTED
    }

    public enum LegOutcome {
        NONE,
        ARRIVED,
        BLOCKED
    }

    public record Limits(int radius, double travelBlocks, long ticks, int excavationBlocks) {
        public Limits {
            if (radius < 0 || !Double.isFinite(travelBlocks) || travelBlocks < 0 || ticks < 1 || excavationBlocks < 0)
                throw new IllegalArgumentException("invalid search limits");
        }
    }

    public record Input(
            long tick,
            String dimension,
            Pos position,
            boolean inventoryReady,
            boolean discovered,
            LegOutcome legOutcome,
            SearchPlanner.Frontier frontier,
            double travelBlocks,
            long workTicks,
            int excavationBlocks,
            long returnEstimateTicks) {
        public Input {
            Objects.requireNonNull(position);
            Objects.requireNonNull(legOutcome);
            if (tick < 0 || travelBlocks < 0 || workTicks < 0 || excavationBlocks < 0 || returnEstimateTicks < 0)
                throw new IllegalArgumentException("negative measured work");
        }
    }

    public record Decision(Phase phase, Optional<SearchPlanner.Frontier> frontier, Reason reason) {}

    public record Snapshot(
            UUID id,
            String dimension,
            String goal,
            Pos origin,
            Limits limits,
            Phase phase,
            long startedTick,
            long lastTick,
            double spentTravelBlocks,
            long spentTicks,
            int excavationBlocks,
            int blockedLegs,
            boolean discovered,
            Phase interruptedFrom) {
        /** A row written before the reload marker existed: nothing was found and nothing can be resumed. */
        public Snapshot(
                UUID id,
                String dimension,
                String goal,
                Pos origin,
                Limits limits,
                Phase phase,
                long startedTick,
                long lastTick,
                double spentTravelBlocks,
                long spentTicks,
                int excavationBlocks,
                int blockedLegs) {
            this(
                    id,
                    dimension,
                    goal,
                    origin,
                    limits,
                    phase,
                    startedTick,
                    lastTick,
                    spentTravelBlocks,
                    spentTicks,
                    excavationBlocks,
                    blockedLegs,
                    false,
                    null);
        }
    }

    private final UUID id;
    private final String dimension, goal;
    private final Pos origin;
    private Limits limits;
    private long startedTick;
    private Phase phase = Phase.PREPARE;
    private long lastTick;
    private double spentTravelBlocks;
    private long spentTicks;
    /** The last game tick that consumed a budget tick, so one server tick counts once even across advance and work. */
    private long lastAccountedTick = Long.MIN_VALUE;

    private int excavationBlocks;
    private int blockedLegs;
    /** The target was found by confirmed evidence; persisted so a walk home survives a reload. */
    private boolean discovered;
    /** The live phase a reload interrupted, or null for a deliberate stop; never resumed when null. */
    private Phase interruptedFrom;

    private Runnable onChange;

    public SearchSession(UUID id, String dimension, String goal, Pos origin, Limits limits, long tick) {
        this.id = Objects.requireNonNull(id);
        this.dimension = requireText(dimension);
        this.goal = requireText(goal);
        this.origin = Objects.requireNonNull(origin);
        this.limits = Objects.requireNonNull(limits);
        if (tick < 0) throw new IllegalArgumentException("tick must not be negative");
        this.startedTick = tick;
        this.lastTick = tick;
    }

    public static SearchSession restore(Snapshot snapshot) {
        SearchSession restored = new SearchSession(
                snapshot.id(),
                snapshot.dimension(),
                snapshot.goal(),
                snapshot.origin(),
                snapshot.limits(),
                snapshot.startedTick());
        restored.phase = snapshot.phase();
        restored.lastTick = snapshot.lastTick();
        restored.lastAccountedTick = snapshot.lastTick();
        restored.spentTravelBlocks = snapshot.spentTravelBlocks();
        restored.spentTicks = snapshot.spentTicks();
        restored.excavationBlocks = snapshot.excavationBlocks();
        restored.blockedLegs = snapshot.blockedLegs();
        restored.discovered = snapshot.discovered();
        restored.interruptedFrom = snapshot.interruptedFrom();
        return restored;
    }

    /** Registers a listener that runs after every state or counter change, so the owner's book is flushed. */
    public synchronized void onChange(Runnable listener) {
        onChange = listener;
    }

    private void changed() {
        if (onChange != null) onChange.run();
    }

    /**
     * Abandons an interrupted travel/inspect leg on an owner hold, so a resume can choose a fresh frontier. Without
     * this the session stays in {@code TRAVEL} with no journey, and the driver can never approve another frontier:
     * the pause would be permanent. A session already choosing, returning or settled is left untouched.
     */
    public synchronized boolean abandonInterruptedLeg() {
        if (phase != Phase.TRAVEL && phase != Phase.INSPECT && phase != Phase.EVALUATE) return false;
        phase = Phase.CHOOSE_FRONTIER;
        changed();
        return true;
    }

    /** Counts one task tick; idle time between two calls costs nothing. */
    private void accountTick(long tick) {
        if (tick == lastAccountedTick) return;
        lastAccountedTick = tick;
        spentTicks++;
    }

    public synchronized Decision advance(Input input) {
        Decision decision = advanceInternal(input);
        changed();
        return decision;
    }

    private Decision advanceInternal(Input input) {
        if (!dimension.equals(input.dimension())) return terminal(Phase.FAILED, Reason.WRONG_DIMENSION);
        lastTick = Math.max(lastTick, input.tick());
        accountTick(input.tick());
        spentTicks += input.workTicks();
        spentTravelBlocks += input.travelBlocks();
        excavationBlocks += input.excavationBlocks();
        if (input.discovered()) {
            discovered = true;
            phase = Phase.RETURN;
            return decision(Reason.DISCOVERED, null);
        }
        if (spentTicks >= limits.ticks()
                || spentTravelBlocks >= limits.travelBlocks()
                || excavationBlocks >= limits.excavationBlocks()) return terminal(Phase.RETURN, Reason.LIMIT_REACHED);
        switch (phase) {
            case PREPARE -> {
                if (!input.inventoryReady()) return terminal(Phase.FAILED, Reason.NOT_READY);
                phase = Phase.CHOOSE_FRONTIER;
            }
            case CHOOSE_FRONTIER -> {
                if (input.frontier() == null)
                    return terminal(atOrigin(input.position()) ? Phase.FAILED : Phase.RETURN, Reason.NO_FRONTIER);
                // The radius bounds a search on the surface; a frontier's own ground height may differ from the origin,
                // and a strictly 3D comparison then rejects a ring at exactly `radius` after the inner ring is covered.
                if (horizontalDistance(input.frontier().position(), origin) > limits.radius()) {
                    phase = Phase.CHOOSE_FRONTIER;
                    return decision(Reason.LIMIT_REACHED, null);
                }
                long outboundAndReturn = input.frontier().estimatedTravelTicks() + input.returnEstimateTicks();
                if (spentTicks + outboundAndReturn >= limits.ticks()
                        || spentTravelBlocks + distance(input.frontier().position(), origin) * 2
                                > limits.travelBlocks()) {
                    phase = Phase.RETURN;
                    return decision(Reason.BUDGET_RESERVE, null);
                }
                phase = Phase.TRAVEL;
                return decision(Reason.CONTINUE, input.frontier());
            }
            case TRAVEL -> {
                if (input.legOutcome() == LegOutcome.ARRIVED) phase = Phase.INSPECT;
                else if (input.legOutcome() == LegOutcome.BLOCKED) {
                    blockedLegs++;
                    phase = Phase.CHOOSE_FRONTIER;
                    return decision(Reason.BLOCKED, null);
                }
            }
            case INSPECT -> phase = Phase.EVALUATE;
            case EVALUATE -> phase = Phase.CHOOSE_FRONTIER;
            case RETURN -> {
                if (atOrigin(input.position())) return terminal(Phase.COMPLETE, Reason.RETURNED);
            }
            case COMPLETE, FAILED, INTERRUPTED -> {
                return decision(Reason.CONTINUE, null);
            }
        }
        return decision(Reason.CONTINUE, null);
    }

    /** A deliberate stop or a local finish: terminal, and never resumable from a checkpoint. */
    public synchronized void interrupt() {
        interrupt(false);
    }

    /**
     * A reload interrupted this live session. The phase it was interrupted from is kept, so the same trip can be
     * resumed from a checkpoint with its spent budget instead of being cancelled.
     */
    public synchronized void interruptForReload() {
        interrupt(true);
    }

    private void interrupt(boolean resumable) {
        if (phase == Phase.COMPLETE || phase == Phase.FAILED || phase == Phase.INTERRUPTED) return;
        if (resumable) interruptedFrom = phase;
        phase = Phase.INTERRUPTED;
        changed();
    }

    /** Whether a checkpoint may resume this session exactly, with its spent budget. */
    public synchronized boolean resumable() {
        return phase == Phase.INTERRUPTED && interruptedFrom != null;
    }

    /** Accounts for one task tick of travel and excavation without forcing a planner phase transition. */
    public synchronized boolean accountWork(long tick, Pos position, double travelBlocks, int blocksExcavated) {
        Objects.requireNonNull(position);
        if (tick < 0 || !Double.isFinite(travelBlocks) || travelBlocks < 0 || blocksExcavated < 0)
            throw new IllegalArgumentException("invalid measured work");
        lastTick = Math.max(lastTick, tick);
        accountTick(tick);
        spentTravelBlocks += travelBlocks;
        excavationBlocks += blocksExcavated;
        if (spentTicks >= limits.ticks()
                || spentTravelBlocks >= limits.travelBlocks()
                || excavationBlocks >= limits.excavationBlocks()) {
            if (phase != Phase.COMPLETE && phase != Phase.FAILED && phase != Phase.INTERRUPTED) phase = Phase.RETURN;
        }
        changed();
        return phase == Phase.RETURN;
    }

    /** Applies a live policy reduction while preserving every unit of already-spent work. */
    public synchronized void clampLimits(Limits currentPolicy) {
        Objects.requireNonNull(currentPolicy);
        limits = new Limits(
                Math.min(limits.radius(), currentPolicy.radius()),
                Math.min(limits.travelBlocks(), currentPolicy.travelBlocks()),
                Math.min(limits.ticks(), currentPolicy.ticks()),
                Math.min(limits.excavationBlocks(), currentPolicy.excavationBlocks()));
        changed();
    }

    public synchronized void resumeForNewRequest(long now) {
        if (phase != Phase.INTERRUPTED) return;
        if (now < 0) throw new IllegalArgumentException("tick must not be negative");
        phase = Phase.CHOOSE_FRONTIER;
        interruptedFrom = null;
        lastTick = now;
        startedTick = Math.max(0, now - spentTicks);
        lastAccountedTick = Long.MIN_VALUE;
        changed();
    }

    /**
     * Resumes after a world reload: spent counters stay untouched, a return trip keeps walking home, and every
     * other live phase re-plans from the current position. A finished or failed session stays finished, and a
     * session stopped on purpose is not reopened.
     */
    public synchronized void resumeAfterReload(long now) {
        if (now < 0) throw new IllegalArgumentException("tick must not be negative");
        if (phase == Phase.INTERRUPTED) {
            if (interruptedFrom == null) return;
            phase = interruptedFrom == Phase.RETURN ? Phase.RETURN : Phase.CHOOSE_FRONTIER;
            interruptedFrom = null;
        } else if (phase == Phase.COMPLETE || phase == Phase.FAILED) {
            return;
        } else if (phase != Phase.RETURN) {
            phase = Phase.CHOOSE_FRONTIER;
        }
        lastTick = Math.max(lastTick, now);
        startedTick = Math.max(0, now - spentTicks);
        lastAccountedTick = Long.MIN_VALUE;
        changed();
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(
                id,
                dimension,
                goal,
                origin,
                limits,
                phase,
                startedTick,
                lastTick,
                spentTravelBlocks,
                spentTicks,
                excavationBlocks,
                blockedLegs,
                discovered,
                interruptedFrom);
    }

    public synchronized boolean discovered() {
        return discovered;
    }

    public synchronized boolean terminal() {
        return phase == Phase.COMPLETE || phase == Phase.FAILED || phase == Phase.INTERRUPTED;
    }

    private boolean atOrigin(Pos p) {
        return distance(p, origin) <= 2.0;
    }

    /** Horizontal reach only: a frontier's ground height is a property of the terrain, not of how far it is. */
    private static double horizontalDistance(Pos a, Pos b) {
        double dx = (double) a.x() - b.x(), dz = (double) a.z() - b.z();
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static double distance(Pos a, Pos b) {
        double dx = (double) a.x() - b.x(), dy = (double) a.y() - b.y(), dz = (double) a.z() - b.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private Decision terminal(Phase next, Reason reason) {
        phase = next;
        return decision(reason, null);
    }

    private Decision decision(Reason reason, SearchPlanner.Frontier frontier) {
        return new Decision(phase, Optional.ofNullable(frontier), reason);
    }

    private static String requireText(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("value must not be blank");
        return value;
    }
}
