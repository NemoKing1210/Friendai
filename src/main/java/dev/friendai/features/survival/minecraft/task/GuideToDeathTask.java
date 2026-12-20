package dev.friendai.features.survival.minecraft.task;

import dev.friendai.features.knowledge.search.EscortPolicy;
import dev.friendai.features.survival.OwnerDeathLog;
import dev.friendai.foundation.places.PortalRoutePolicy;
import dev.friendai.task.PortalTrips;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.movement.MoveHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * Walks the owner back to a remembered death place. It uses the normal navigator, waits while the owner lags behind,
 * and crosses dimensions only through the existing portal trip when a supported route exists; an unsupported pair is
 * refused with a typed summary before any movement starts.
 */
public final class GuideToDeathTask implements Task {
    private static final double ARRIVAL_RADIUS = 3.0;
    private static final double ARRIVAL_OWNER_RADIUS = 8.0;
    private static final int ARRIVAL_WAIT_TICKS = 400;

    private final OwnerDeathLog.Entry entry;
    private final Vec3 target;
    private final MoveHelper mover = new MoveHelper(1.0, 2.0);
    private final EscortPolicy escort = new EscortPolicy(EscortPolicy.Config.DEFAULTS);
    private Task travel;
    private String summary = "";
    private boolean failed;
    private boolean holdingOwner;
    private int arrivalWaitTicks;

    public GuideToDeathTask(OwnerDeathLog.Entry entry) {
        this.entry = entry;
        this.target = entry == null ? Vec3.ZERO : new Vec3(entry.x() + 0.5, entry.y(), entry.z() + 0.5);
    }

    @Override
    public String type() {
        return "guide_to_death_place";
    }

    @Override
    public void start(TaskContext c) {
        if (entry == null) {
            fail("there is no remembered death place to guide you to");
            return;
        }
        if (!dimensionAllowed(c)) return;
        String current = c.level().dimension().identifier().toString();
        if (!current.equals(entry.dimension())) {
            travel = PortalTrips.toDimension(entry.dimension(), true);
            travel.start(c);
        }
    }

    /**
     * Applies the pure dimension guidance: same dimension walks, a supported pair starts the portal trip, and any
     * other pair is a typed refusal. Failure is recorded for the caller to report.
     */
    private boolean dimensionAllowed(TaskContext c) {
        String current = c.level().dimension().identifier().toString();
        boolean portalAvailable =
                PortalRoutePolicy.routeKind(current, entry.dimension()).isPresent();
        OwnerDeathLog.Guidance guidance = OwnerDeathLog.guidance(entry, current, portalAvailable);
        if (guidance == OwnerDeathLog.Guidance.REFUSED_OTHER_DIMENSION) {
            fail("I can't guide you to " + entry.dimension() + " from " + current
                    + ": there is no supported portal route");
            return false;
        }
        return true;
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (failed) return TaskStatus.FAILED;
        if (travel != null) {
            TaskStatus status = travel.tick(c);
            if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
            String reason = travel.resultSummary();
            travel = null;
            if (status == TaskStatus.FAILED) {
                fail(
                        reason == null || reason.isBlank()
                                ? "I can't reach " + entry.dimension() + " to guide you there"
                                : reason);
                return TaskStatus.FAILED;
            }
            mover.reset(c);
        }
        String current = c.level().dimension().identifier().toString();
        if (!current.equals(entry.dimension())) {
            fail("I am in " + current + ", not in " + entry.dimension() + ", so I can't guide you to the death place");
            return TaskStatus.FAILED;
        }
        if (ownerWaiting(c)) return TaskStatus.RUNNING;
        double horizontal =
                Math.hypot(c.companion().getX() - target.x, c.companion().getZ() - target.z);
        if (horizontal <= ARRIVAL_RADIUS && Math.abs(c.companion().getY() - target.y) <= 2.0) {
            if (ownerStillBehind(c)) {
                mover.stop(c);
                return TaskStatus.RUNNING;
            }
            mover.stopAtDestination(c);
            summary = "guided you back to your death place at " + entry.x() + " " + entry.y() + " " + entry.z() + " in "
                    + entry.dimension();
            return TaskStatus.SUCCESS;
        }
        switch (mover.tick(c, target)) {
            case ARRIVED -> {
                if (horizontal > ARRIVAL_RADIUS) {
                    mover.stop(c);
                    fail("can't get closer to your death place");
                    return TaskStatus.FAILED;
                }
                summary = "guided you back to your death place at " + entry.x() + " " + entry.y() + " " + entry.z()
                        + " in " + entry.dimension();
                return TaskStatus.SUCCESS;
            }
            case STUCK -> {
                mover.stop(c);
                fail("I can't find a way back to your death place");
                return TaskStatus.FAILED;
            }
            default -> {
                return TaskStatus.RUNNING;
            }
        }
    }

    /** True while the owner is too far behind or in another dimension; the companion waits for them. */
    private boolean ownerWaiting(TaskContext c) {
        ServerPlayer owner = c.owner().orElse(null);
        if (owner == null) {
            holdingOwner = false;
            return false;
        }
        if (owner.level() != c.level()) {
            mover.stop(c);
            holdingOwner = true;
            summary = "waiting for you to reach " + entry.dimension();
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

    /** Bounded wait at the spot until the owner arrives or the wait window closes. */
    private boolean ownerStillBehind(TaskContext c) {
        ServerPlayer owner = c.owner().orElse(null);
        if (owner == null) return false;
        if (owner.level() != c.level()) {
            if (++arrivalWaitTicks > ARRIVAL_WAIT_TICKS) return false;
            summary = "waiting for you to reach " + entry.dimension();
            return true;
        }
        double distance = c.companion().position().distanceTo(owner.position());
        if (distance <= ARRIVAL_OWNER_RADIUS) return false;
        if (++arrivalWaitTicks > ARRIVAL_WAIT_TICKS) return false;
        summary = "waiting for you, " + Math.round(distance) + " blocks away";
        return true;
    }

    private void fail(String reason) {
        failed = true;
        summary = reason;
    }

    @Override
    public void stop(TaskContext c) {
        if (travel != null) {
            travel.stop(c);
            travel = null;
        }
        mover.stop(c);
    }

    @Override
    public void onTerminal(TaskContext c) {
        if (travel != null) {
            travel.stop(c);
            travel = null;
        }
        mover.stop(c);
    }

    @Override
    public String describe() {
        return entry == null
                ? "looking for your death place"
                : "guiding you back to your death place at " + entry.x() + " " + entry.y() + " " + entry.z();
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
