package dev.friendai.world.movement;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.TaskContext;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Shared movement operation for reaching a moving entity. Tasks keep their own arrival action and reporting. */
public final class EntityApproach {
    public enum State {
        MOVING,
        REACHED,
        UNREACHABLE,
        TARGET_GONE
    }

    private final double reach;
    private final MoveHelper mover;
    /** Whether the route has ended and the last step is walked by hand, tick after tick, until it lands. */
    private boolean aligning;

    public EntityApproach(double reach) {
        this.reach = reach;
        this.mover = new MoveHelper(1.0, Math.max(1.0, reach * 0.8), 1.5, 8);
    }

    public void reset(TaskContext context) {
        aligning = false;
        mover.reset(context);
    }

    public State tick(TaskContext context, Entity target) {
        if (!target.isAlive() || target.isRemoved() || target.level() != context.level()) {
            aligning = false;
            mover.stop(context);
            return State.TARGET_GONE;
        }
        if (context.companion().distanceTo(target) <= reach && hasContact(context, target)) {
            aligning = false;
            mover.stop(context);
            return State.REACHED;
        }
        if (aligning) {
            return align(context, target);
        }
        return switch (mover.tick(context, target.position())) {
            case STUCK -> {
                mover.stop(context);
                yield State.UNREACHABLE;
            }
            // The route's goal band is wider than the reach, so it can end with the entity just outside it, and the
            // navigator keeps reporting that arrival. Walk the last step by hand instead of reporting movement that
            // never happens, which would leave the task running until its timeout. The alignment stops the route, so
            // the flag keeps it running rather than waiting for another arrival that will never come.
            case ARRIVED -> {
                aligning = true;
                yield align(context, target);
            }
            case MOVING -> State.MOVING;
        };
    }

    private State align(TaskContext context, Entity target) {
        CompanionEntity companion = context.companion();
        // The arrival test is three-dimensional, so the horizontal walk must stop short by the height the entity is
        // above or below: with the full reach on both axes a target on a slab is unreachable a step away.
        double dy = target.getY() - companion.getY();
        double horizontal = horizontalReach(reach, dy);
        MoveHelper.State lastStep = mover.align(context, target.getX(), target.getZ(), horizontal);
        if (lastStep == MoveHelper.State.MOVING) {
            return State.MOVING;
        }
        aligning = false;
        mover.stop(context);
        return lastStep == MoveHelper.State.ARRIVED
                        && companion.distanceTo(target) <= reach
                        && hasContact(context, target)
                ? State.REACHED
                : State.UNREACHABLE;
    }

    /**
     * Whether an unobstructed line of contact reaches the entity's body from the companion's eyes: a solid wall
     * between them refuses an interaction or mount even when the target is already within numeric reach.
     */
    public static boolean hasContact(TaskContext context, Entity target) {
        if (context == null || target == null) return false;
        return hasContact(context.companion(), target);
    }

    public static boolean hasContact(CompanionEntity companion, Entity target) {
        if (companion == null || target == null || companion.level() != target.level()) return false;
        var level = companion.level();
        Vec3 from = companion.getEyePosition();
        Vec3 to = target.getBoundingBox().getCenter();
        var hit = level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, companion));
        return hit.getType() == HitResult.Type.MISS;
    }

    public void stop(TaskContext context) {
        aligning = false;
        mover.stop(context);
    }

    /**
     * The horizontal gap the last walk must close so the three-dimensional arrival test fits within {@code reach}: a
     * target half a block up leaves less room on the ground. The floor keeps a target farther up than the reach itself
     * reachable from half a block away instead of asking for an impossible negative distance.
     */
    static double horizontalReach(double reach, double dy) {
        return Math.sqrt(Math.max(0.25, reach * reach - dy * dy));
    }
}
