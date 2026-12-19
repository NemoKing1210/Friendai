package dev.friendai.world.movement;

import dev.friendai.entity.CompanionEntity;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Clears living bodies touching a cell a block is about to fill. Vanilla refuses a placement whose block shape is
 * overlapped by any building-block entity, so a companion next to its pillar cell would otherwise jump and fail
 * forever: another companion is asked to step aside through {@link PassageYield}, a pushable mob or animal is nudged
 * away, and a player or immovable body is waited on. Every wait is bounded; when the cell still cannot be cleared the
 * caller gets {@link State#BLOCKED} and can fail the step so the route is planned around the cell.
 */
public final class PlacementClearance {
    public enum State {
        CLEAR,
        WAITING,
        BLOCKED
    }

    /** Ticks one blocked cell may take to clear before the caller gives up on this placement. */
    private static final int WAIT_LIMIT = 100;
    /** Ticks between two clear requests to a companion. */
    private static final int ASK_INTERVAL = 10;
    /** Ticks between two pushes to an animal or mob. */
    private static final int PUSH_INTERVAL = 5;
    /** How hard one nudge pushes a body away from the cell, in blocks per tick of added velocity. */
    private static final double PUSH_IMPULSE = 0.45;
    /** Step of a direct move for a no-AI mob, whose own travel skips velocity entirely. */
    private static final double PUSH_STEP = 0.2;

    private final CompanionEntity companion;
    private @Nullable BlockPos cell;
    private int waited;
    private int askTicks;
    private int pushTicks;
    private @Nullable CompanionEntity asked;

    public PlacementClearance(CompanionEntity companion) {
        this.companion = companion;
    }

    /** Advances one tick toward a clear cell; must be called every tick the placement is attempted. */
    public State tick(ServerLevel level, BlockPos target) {
        if (!target.equals(cell)) {
            reset();
            cell = target.immutable();
        }
        Entity blocker = obstruction(level, companion, target);
        if (blocker == null) {
            reset();
            return State.CLEAR;
        }
        if (++waited > WAIT_LIMIT) {
            reset();
            return State.BLOCKED;
        }
        if (blocker instanceof CompanionEntity other) {
            if (asked != other) {
                releaseAsked();
                asked = other;
                askTicks = 0;
            }
            if (askTicks <= 0) {
                other.passageYield().requestClear(target, companion);
                askTicks = ASK_INTERVAL;
            } else {
                askTicks--;
            }
            return State.WAITING;
        }
        releaseAsked();
        if (pushTicks > 0) {
            pushTicks--;
        }
        if (pushTicks == 0 && canPush(blocker)) {
            pushAway(level, companion, target, blocker);
            pushTicks = PUSH_INTERVAL;
        }
        return State.WAITING;
    }

    /** Releases any companion still asked to clear the last cell. */
    public void reset() {
        releaseAsked();
        cell = null;
        waited = 0;
        askTicks = 0;
        pushTicks = 0;
    }

    private void releaseAsked() {
        if (asked != null) {
            asked.passageYield().releaseClear(companion);
            asked = null;
        }
    }

    /**
     * The first building-block entity overlapping the unit cell {@code pos}, excluding {@code self}. Mirrors the
     * vanilla placement obstruction test, which checks the placed block's full collision shape against living bodies.
     */
    private static @Nullable Entity obstruction(ServerLevel level, CompanionEntity self, BlockPos pos) {
        AABB cube = new AABB(pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1.0, pos.getY() + 1.0, pos.getZ() + 1.0);
        List<Entity> blockers = level.getEntities(
                (Entity) null,
                cube,
                entity -> entity != self
                        && !entity.isRemoved()
                        && entity.blocksBuilding
                        && entity.getBoundingBox().intersects(cube));
        return blockers.isEmpty() ? null : blockers.get(0);
    }

    private static boolean canPush(Entity entity) {
        return entity instanceof LivingEntity living
                && !(living instanceof Player)
                && living.isAlive()
                && !living.isSpectator()
                && !living.isPassenger()
                && !living.isSleeping()
                && !living.onClimbable();
    }

    private static void pushAway(ServerLevel level, CompanionEntity self, BlockPos pos, Entity entity) {
        double cellX = pos.getX() + 0.5;
        double cellZ = pos.getZ() + 0.5;
        double dx = entity.getX() - cellX;
        double dz = entity.getZ() - cellZ;
        double length = Math.hypot(dx, dz);
        if (length < 0.05) {
            dx = entity.getX() - self.getX();
            dz = entity.getZ() - self.getZ();
            length = Math.hypot(dx, dz);
        }
        if (length < 0.05) {
            // The body is centred in the cell: give it a free neighbour to move toward.
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                BlockPos next = pos.relative(direction);
                if (freeColumn(level, next)) {
                    dx = direction.getStepX();
                    dz = direction.getStepZ();
                    length = 1.0;
                    break;
                }
            }
        }
        if (length < 0.05) {
            dx = 1.0;
            dz = 0.0;
            length = 1.0;
        }
        if (entity instanceof Mob mob && mob.isNoAi()) {
            // A no-AI mob never ticks its travel, so velocity would be ignored; step it aside directly.
            double step = PUSH_STEP / length;
            mob.move(MoverType.SELF, new Vec3(dx * step, 0.0, dz * step));
            return;
        }
        double impulse = PUSH_IMPULSE / length;
        entity.push(dx * impulse, 0.0, dz * impulse);
    }

    private static boolean freeColumn(ServerLevel level, BlockPos pos) {
        return level.hasChunkAt(pos)
                && level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()
                && level.getBlockState(pos.above())
                        .getCollisionShape(level, pos.above())
                        .isEmpty();
    }
}
