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

    private Vec3 stanceTarget;
    private int stanceAttempt;
    private static final int MAX_STANCE_ATTEMPTS = 8;
    private static final double[] STANCE_ANGLES = {0, 45, -45, 90, -90, 135, -135, 180};

    public EntityApproach(double reach) {
        this.reach = reach;
        this.mover = new MoveHelper(1.0, Math.max(1.0, reach * 0.8), 1.5, 8);
    }

    public void reset(TaskContext context) {
        aligning = false;
        stanceTarget = null;
        stanceAttempt = 0;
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
            if (Math.abs(target.getY() - context.companion().getY()) > 1.5) {
                // The target changed floors during alignment: find the stairs or a new reachable stance instead of
                // steering only its X/Z coordinates.
                aligning = false;
                mover.reset(context);
                return State.MOVING;
            }
            return align(context, target);
        }
        if (stanceTarget != null) {
            MoveHelper.State stanceState = mover.tick(context, stanceTarget);
            if (stanceState == MoveHelper.State.ARRIVED) {
                stanceTarget = null;
                aligning = true;
                return align(context, target);
            }
            if (stanceState == MoveHelper.State.MOVING) return State.MOVING;
            mover.stop(context);
            stanceTarget = null;
            return nextStance(context, target);
        }
        return switch (mover.tick(context, target.position())) {
            case STUCK -> {
                mover.stop(context);
                yield nextStance(context, target);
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

    private State nextStance(TaskContext context, Entity target) {
        CompanionEntity companion = context.companion();
        while (stanceAttempt < MAX_STANCE_ATTEMPTS) {
            double towardX = companion.getX() - target.getX();
            double towardZ = companion.getZ() - target.getZ();
            if (Math.abs(towardX) + Math.abs(towardZ) < 1.0e-4) {
                towardX = 1.0;
                towardZ = 0.0;
            }
            double base = Math.atan2(towardZ, towardX);
            double angle = base + Math.toRadians(STANCE_ANGLES[stanceAttempt++]);
            double distance = Math.min(reach * 0.75, 1.8);
            Vec3 candidate = new Vec3(
                    target.getX() + Math.cos(angle) * distance,
                    target.getY(),
                    target.getZ() + Math.sin(angle) * distance);
            if (!standableAt(context, candidate) || !stanceContact(context, candidate, target)) continue;
            stanceTarget = candidate;
            mover.reset(context);
            return State.MOVING;
        }
        stanceAttempt = 0;
        return State.UNREACHABLE;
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
        if (lastStep == MoveHelper.State.ARRIVED
                && companion.distanceTo(target) <= reach
                && hasContact(context, target)) {
            stanceAttempt = 0;
            return State.REACHED;
        }
        return nextStance(context, target);
    }

    private static boolean standableAt(TaskContext context, Vec3 feet) {
        var pos = net.minecraft.core.BlockPos.containing(feet.x(), feet.y(), feet.z());
        var level = context.level();
        if (!level.hasChunkAt(pos)) return false;
        var below = level.getBlockState(pos.below());
        var at = level.getBlockState(pos);
        var head = level.getBlockState(pos.above());
        return below.isFaceSturdy(level, pos.below(), net.minecraft.core.Direction.UP)
                && at.getCollisionShape(level, pos).isEmpty()
                && head.getCollisionShape(level, pos.above()).isEmpty();
    }

    private boolean stanceContact(TaskContext context, Vec3 feet, Entity target) {
        if (feet.distanceTo(target.position()) > reach) return false;
        Vec3 from = feet.add(0, 1.6, 0);
        Vec3 to = target.getBoundingBox().getCenter();
        var hit = context.level()
                .clip(new ClipContext(
                        from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, context.companion()));
        return hit.getType() == HitResult.Type.MISS;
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
        stanceTarget = null;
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
