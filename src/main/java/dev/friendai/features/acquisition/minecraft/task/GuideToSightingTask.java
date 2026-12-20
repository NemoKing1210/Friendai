package dev.friendai.features.acquisition.minecraft.task;

import dev.friendai.features.knowledge.TerrainReading;
import dev.friendai.features.knowledge.minecraft.SightingBook;
import dev.friendai.features.knowledge.search.EscortPolicy;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.movement.MoveHelper;
import java.util.Optional;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * Walks the owner to the remembered vantage point of a cave or ore sighting, waits while they lag, then re-observes
 * the target and reports {@code FOUND}, {@code DISPROVED} or {@code UNREACHABLE}. A sighting whose target vanished is
 * invalidated in the book and never silently treated as found.
 */
public final class GuideToSightingTask implements Task {
    private static final int MAX_TICKS = 1_200;
    private static final double VANTAGE_RADIUS = 3.0;

    private final String sightingId;
    private final String kind;
    private final TerrainReading.Sighting snapshot;
    private final MoveHelper mover = new MoveHelper(1.0, 2.0);
    private final EscortPolicy escort = new EscortPolicy(EscortPolicy.Config.DEFAULTS);
    private TerrainReading.Sighting sighting;
    private TerrainReading.EscortOutcome outcome = TerrainReading.EscortOutcome.NO_SIGHTING;
    private String summary = "";
    private boolean failed;
    private boolean holdingOwner;
    private boolean arrived;
    private int ticks;

    /** Resolves the sighting by id when given, otherwise by the nearest present sighting of {@code kind}. */
    public GuideToSightingTask(String sightingId, String kind, TerrainReading.Sighting snapshot) {
        this.sightingId = sightingId == null ? "" : sightingId;
        this.kind = kind == null ? "" : kind;
        this.snapshot = snapshot;
    }

    /** The outcome the task reached, exposed for diagnostics and tests. */
    public TerrainReading.EscortOutcome outcome() {
        return outcome;
    }

    @Override
    public String type() {
        return "guide_to_sighting";
    }

    @Override
    public void start(TaskContext c) {
        SightingBook book = c.sightings();
        book.refresh(c.companion());
        Optional<TerrainReading.Sighting> found = book.byId(c.companion(), sightingId);
        if (found.isEmpty() && !kind.isBlank()) {
            found = book.nearest(c.companion(), kind, 2_048);
        }
        if (found.isEmpty() && snapshot != null) found = Optional.of(snapshot);
        sighting = found.orElse(null);
        if (sighting == null) {
            outcome = TerrainReading.EscortOutcome.NO_SIGHTING;
            fail("no remembered sighting to guide you to; use read_terrain or remember_sighting first");
            return;
        }
        String dimension = c.level().dimension().identifier().toString();
        if (!sighting.dimension().equals(dimension)) {
            outcome = TerrainReading.EscortOutcome.UNREACHABLE;
            fail("the sighting is in " + sighting.dimension() + " from " + dimension);
            return;
        }
        if (!sighting.targetStillPresent()) {
            outcome = TerrainReading.EscortOutcome.DISPROVED;
            fail("the " + label() + " is no longer there (disproved)");
            return;
        }
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (failed) return TaskStatus.FAILED;
        if (++ticks > MAX_TICKS) {
            outcome = TerrainReading.EscortOutcome.UNREACHABLE;
            fail("I ran out of time guiding you to the " + label() + " (unreachable)");
            return TaskStatus.FAILED;
        }
        if (ownerWaiting(c)) return TaskStatus.RUNNING;
        Vec3 target = new Vec3(sighting.vantageX() + 0.5, sighting.vantageY(), sighting.vantageZ() + 0.5);
        double horizontal =
                Math.hypot(c.companion().getX() - target.x, c.companion().getZ() - target.z);
        if (!arrived && horizontal <= VANTAGE_RADIUS && Math.abs(c.companion().getY() - target.y) <= 3.0) {
            arrived = true;
            mover.stopAtDestination(c);
        }
        if (!arrived) {
            switch (mover.tick(c, target)) {
                case ARRIVED -> {
                    arrived = true;
                    mover.stopAtDestination(c);
                }
                case STUCK -> {
                    mover.stop(c);
                    outcome = TerrainReading.EscortOutcome.UNREACHABLE;
                    fail("I can't reach the viewpoint of the " + label() + " (unreachable)");
                    return TaskStatus.FAILED;
                }
                default -> {
                    return TaskStatus.RUNNING;
                }
            }
        }
        return arrive(c);
    }

    /** Re-observes the target from the vantage point and settles the sighting's outcome. */
    private TaskStatus arrive(TaskContext c) {
        SightingBook book = c.sightings();
        SightingBook.TargetState state = book.check(c.companion(), sighting);
        book.recordCheck(c.companion(), sighting, state);
        boolean targetObserved = state == SightingBook.TargetState.PRESENT;
        boolean vantageReachable = state != SightingBook.TargetState.UNLOADED;
        outcome = TerrainReading.arrivalOutcome(sighting, targetObserved, vantageReachable);
        return switch (outcome) {
            case FOUND -> {
                summary = "found the " + label() + " at " + sighting.targetX() + " " + sighting.targetY() + " "
                        + sighting.targetZ() + " (found)";
                yield TaskStatus.SUCCESS;
            }
            case DISPROVED -> {
                fail("the " + label() + " is no longer there (disproved)");
                yield TaskStatus.FAILED;
            }
            case UNREACHABLE -> {
                fail("I can't observe the " + label() + " from its viewpoint (unreachable)");
                yield TaskStatus.FAILED;
            }
            case NO_SIGHTING -> {
                fail("no remembered sighting to guide you to");
                yield TaskStatus.FAILED;
            }
        };
    }

    private boolean ownerWaiting(TaskContext c) {
        ServerPlayer owner = c.owner().orElse(null);
        if (owner == null) {
            holdingOwner = false;
            return false;
        }
        if (owner.level() != c.level()) {
            mover.stop(c);
            holdingOwner = true;
            summary = "waiting for you to reach " + sighting.dimension();
            return true;
        }
        double distance = c.companion().position().distanceTo(owner.position());
        EscortPolicy.Decision decision =
                escort.decide(new EscortPolicy.Input(true, false, true, distance, true, holdingOwner, 64, false));
        boolean wait = decision.action() == EscortPolicy.Action.WAIT;
        holdingOwner = wait;
        if (wait) {
            mover.stop(c);
            summary = decision.message();
        }
        return wait;
    }

    private String label() {
        if (sighting == null) return "sighting";
        return sighting.label().isEmpty() ? sighting.kind() : sighting.label();
    }

    private void fail(String reason) {
        failed = true;
        summary = reason;
    }

    @Override
    public void stop(TaskContext c) {
        mover.stop(c);
    }

    @Override
    public void onTerminal(TaskContext c) {
        mover.stop(c);
    }

    @Override
    public String describe() {
        return sighting == null
                ? "looking for a remembered sighting"
                : "guiding you to the " + label() + " near " + sighting.vantageX() + " " + sighting.vantageY() + " "
                        + sighting.vantageZ();
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public int waitingTicks() {
        return holdingOwner ? 1 : -1;
    }
}
