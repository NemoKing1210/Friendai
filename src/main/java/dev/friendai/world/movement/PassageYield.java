package dev.friendai.world.movement;

import dev.friendai.agent.coordination.SiblingYield;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.foundation.spatial.Node;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

/**
 * Lets one companion clear the passage for another: a waiting or staying body steps aside (or backs out) when a
 * working or travelling sibling obstructs it, a traveller clears the way for a worker or the losing side of a
 * head-on pair, and the override is held only for a bounded time before the body's own task takes over again.
 *
 * <p>The override runs after the task tick and writes {@code MoveControl} last, so the body walks to the side cell
 * while the task that owns it is paused (see {@code Navigator}, {@code MoveHelper} and {@code FollowTask}). Waiting
 * bodies that are not following anyone walk back to where they stood once the passage is clear.
 */
public final class PassageYield {
    /** How often a free companion scans for a sibling that needs the way; spread across companions by entity id. */
    private static final int SCAN_INTERVAL = 4;

    private static final double ARRIVE = 0.35;
    private static final double RETURN_ARRIVE = 0.3;
    private static final int MAX_YIELD_TICKS = 80;
    private static final int MAX_HOLD_TICKS = 60;
    private static final int COOLDOWN_TICKS = 30;
    private static final int MAX_RETURN_TICKS = 120;
    /** How far the blocker must be from the vacated spot before the yielding body considers the passage clear. */
    private static final double CLEAR_DISTANCE = 1.35;

    private final CompanionEntity companion;

    private boolean active;
    private boolean arrived;
    private boolean returning;
    private boolean returnToOrigin;
    private double targetX;
    private double targetY;
    private double targetZ;
    private double originX;
    private double originY;
    private double originZ;
    private int originCellX;
    private int originCellY;
    private int originCellZ;
    private @Nullable CompanionEntity blocker;
    private @Nullable Task yieldTask;
    private int activeTicks;
    private int holdTicks;
    private int cooldown;
    private int returnTicks;

    public PassageYield(CompanionEntity companion) {
        this.companion = companion;
    }

    /** True while this companion is being steered aside; its own locomotion task must not drive the body. */
    public boolean active() {
        return active;
    }

    /** Called once per server tick after the companion's task has ticked. */
    public void tick() {
        if (active) {
            tickActive();
            return;
        }
        if (returning) {
            tickReturn();
            return;
        }
        if (cooldown > 0) {
            cooldown--;
            return;
        }
        int scanPhase = companion.getId() & (SCAN_INTERVAL - 1);
        if ((companion.tickCount & (SCAN_INTERVAL - 1)) != scanPhase) {
            return;
        }
        if (companion.isPassenger() || companion.isSleeping() || companion.isNoGravity()) {
            return;
        }
        SiblingYield.Role selfRole = roleOf(companion);
        if (selfRole == SiblingYield.Role.WORKING) {
            return;
        }
        if (!(companion.level() instanceof ServerLevel level) || companion.ownerUuid() == null) {
            return;
        }
        List<CompanionEntity> siblings = CompanionManager.get(level.getServer()).loadedForOwner(companion.ownerUuid());
        if (siblings.size() <= 1) {
            return;
        }
        Pos selfCell = cellOf(companion);
        CompanionEntity chosen = null;
        double closest = Double.MAX_VALUE;
        for (CompanionEntity other : siblings) {
            if (other == companion || !other.isAlive() || other.isRemoved() || other.level() != level) {
                continue;
            }
            if (other.isPassenger()) {
                continue;
            }
            Pos otherCell = cellOf(other);
            if (!SiblingYield.obstructs(selfCell, otherCell)) {
                continue;
            }
            SiblingYield.Role otherRole = roleOf(other);
            if (!SiblingYield.yields(companion.getUUID(), selfRole, other.getUUID(), otherRole)) {
                continue;
            }
            double dx = other.getX() - companion.getX();
            double dz = other.getZ() - companion.getZ();
            double distance = dx * dx + dz * dz;
            if (distance < closest) {
                closest = distance;
                chosen = other;
            }
        }
        if (chosen == null) {
            return;
        }
        Pos blockerCell = cellOf(chosen);
        Optional<Pos> step =
                SiblingYield.freeSideStep(selfCell, blockerCell, cell -> free(level, cell, siblings, companion));
        if (step.isEmpty()) {
            // A one-wide passage with no free cell beside or behind: try again shortly, the other body may move.
            cooldown = SCAN_INTERVAL;
            return;
        }
        Pos target = step.get();
        originX = companion.getX();
        originY = companion.getY();
        originZ = companion.getZ();
        originCellX = selfCell.x();
        originCellY = selfCell.y();
        originCellZ = selfCell.z();
        targetX = target.x() + 0.5;
        targetY = target.y();
        targetZ = target.z() + 0.5;
        blocker = chosen;
        yieldTask = companion.currentTask();
        returnToOrigin =
                selfRole == SiblingYield.Role.WAITING && (yieldTask == null || "stay".equals(yieldTask.type()));
        active = true;
        arrived = false;
        activeTicks = 0;
        holdTicks = 0;
        companion.setDeltaMovement(0.0, companion.getDeltaMovement().y, 0.0);
        companion.getMoveControl().setWantedPosition(targetX, companion.getY(), targetZ, 1.0);
    }

    private void tickActive() {
        if (!sameTask()) {
            cancel();
            return;
        }
        CompanionEntity clearOf = blocker;
        if (clearOf == null || clearOf.isRemoved() || !clearOf.isAlive() || clearOf.level() != companion.level()) {
            finish();
            return;
        }
        if (++activeTicks > MAX_YIELD_TICKS) {
            finish();
            return;
        }
        if (!arrived) {
            double dx = targetX - companion.getX();
            double dz = targetZ - companion.getZ();
            if (dx * dx + dz * dz <= ARRIVE * ARRIVE && Math.abs(companion.getY() - targetY) <= 1.0) {
                arrived = true;
                holdTicks = 0;
                holdStill();
                return;
            }
            companion.getMoveControl().setWantedPosition(targetX, companion.getY(), targetZ, 1.0);
            return;
        }
        if (movedAway(clearOf) || ++holdTicks > MAX_HOLD_TICKS) {
            finish();
            return;
        }
        holdStill();
    }

    private void tickReturn() {
        Task task = companion.currentTask();
        if (task != null && !"stay".equals(task.type())) {
            returning = false;
            return;
        }
        if (companion.isPassenger() || companion.isSleeping() || companion.isNoGravity()) {
            returning = false;
            return;
        }
        if (++returnTicks > MAX_RETURN_TICKS) {
            returning = false;
            return;
        }
        double dx = originX - companion.getX();
        double dz = originZ - companion.getZ();
        if (dx * dx + dz * dz <= RETURN_ARRIVE * RETURN_ARRIVE && Math.abs(companion.getY() - originY) <= 1.0) {
            returning = false;
            companion.getMoveControl().setWait();
            return;
        }
        if (returnTicks % SCAN_INTERVAL == 1 && !originFree()) {
            returning = false;
            return;
        }
        companion.getMoveControl().setWantedPosition(originX, companion.getY(), originZ, 1.0);
    }

    private boolean originFree() {
        if (!(companion.level() instanceof ServerLevel level) || companion.ownerUuid() == null) {
            return false;
        }
        Pos origin = new Pos(originCellX, originCellY, originCellZ);
        List<CompanionEntity> siblings = CompanionManager.get(level.getServer()).loadedForOwner(companion.ownerUuid());
        return free(level, origin, siblings, companion);
    }

    /** The blocker walked far enough from the vacated cell that the yielding body can resume. */
    private boolean movedAway(CompanionEntity other) {
        double dx = other.getX() - (originCellX + 0.5);
        double dz = other.getZ() - (originCellZ + 0.5);
        return dx * dx + dz * dz > CLEAR_DISTANCE * CLEAR_DISTANCE;
    }

    private boolean sameTask() {
        // Reading the current task allocates an Optional; the active override is short and rare, so check every scan.
        return (activeTicks & (SCAN_INTERVAL - 1)) != 0 || companion.currentTask() == yieldTask;
    }

    private void holdStill() {
        companion.getMoveControl().setWait();
        companion.setZza(0.0f);
        companion.setXxa(0.0f);
        companion.setDeltaMovement(0.0, companion.getDeltaMovement().y, 0.0);
    }

    private void finish() {
        CompanionEntity clearOf = blocker;
        boolean passageClear = clearOf == null
                || clearOf.isRemoved()
                || !clearOf.isAlive()
                || clearOf.level() != companion.level()
                || movedAway(clearOf);
        active = false;
        arrived = false;
        blocker = null;
        yieldTask = null;
        cooldown = COOLDOWN_TICKS;
        holdStill();
        if (returnToOrigin && passageClear) {
            returning = true;
            returnTicks = 0;
        }
        returnToOrigin = false;
    }

    private void cancel() {
        active = false;
        arrived = false;
        returning = false;
        returnToOrigin = false;
        blocker = null;
        yieldTask = null;
        cooldown = 0;
        holdStill();
    }

    /** Stops any override immediately; used when the body is stopped or removed. */
    public void reset() {
        active = false;
        arrived = false;
        returning = false;
        returnToOrigin = false;
        blocker = null;
        yieldTask = null;
        cooldown = 0;
        activeTicks = 0;
        holdTicks = 0;
        returnTicks = 0;
    }

    private static Pos cellOf(CompanionEntity entity) {
        BlockPos pos = entity.blockPosition();
        return new Pos(pos.getX(), pos.getY(), pos.getZ());
    }

    private static SiblingYield.Role roleOf(CompanionEntity entity) {
        if (entity.passageYield().active()) {
            return SiblingYield.Role.WAITING;
        }
        Task task = entity.currentTask();
        if (task == null) {
            return SiblingYield.Role.WAITING;
        }
        String type = task.type();
        if ("stay".equals(type)) {
            return SiblingYield.Role.WAITING;
        }
        if (entity.pathing()) {
            return SiblingYield.Role.TRAVELLING;
        }
        // A walker still planning or paused between legs is a traveller waiting for its next step, not a worker.
        if (travels(type)) {
            return SiblingYield.Role.WAITING;
        }
        return SiblingYield.Role.WORKING;
    }

    private static boolean travels(String type) {
        return switch (type) {
            case "follow", "go_to", "go_to_place", "approach", "travel_through_portal", "ride_to", "circle", "jump" ->
                true;
            default -> false;
        };
    }

    /** Whether the cell is standable, not hazardous and not occupied by another alive sibling. */
    private static boolean free(ServerLevel level, Pos cell, List<CompanionEntity> siblings, CompanionEntity self) {
        BlockPos pos = new BlockPos(cell.x(), cell.y(), cell.z());
        if (!level.hasChunkAt(pos)) {
            return false;
        }
        BlockState feet = level.getBlockState(pos);
        if (!feet.getCollisionShape(level, pos).isEmpty()
                || LevelCellView.hazardous(feet)
                || !feet.getFluidState().isEmpty()) {
            return false;
        }
        BlockPos headPos = pos.above();
        BlockState head = level.getBlockState(headPos);
        if (!head.getCollisionShape(level, headPos).isEmpty()
                || LevelCellView.hazardous(head)
                || !head.getFluidState().isEmpty()) {
            return false;
        }
        BlockPos below = pos.below();
        if (level.getBlockState(below).getCollisionShape(level, below).isEmpty()) {
            return false;
        }
        List<CompanionEntity> list = siblings == null ? Collections.emptyList() : siblings;
        for (CompanionEntity other : list) {
            if (other == self || !other.isAlive() || other.isRemoved() || other.level() != level) {
                continue;
            }
            BlockPos at = other.blockPosition();
            if (at.getX() == cell.x()
                    && at.getZ() == cell.z()
                    && (at.getY() == cell.y() || at.getY() + 1 == cell.y() || at.getY() - 1 == cell.y())) {
                return false;
            }
        }
        return true;
    }

    /**
     * The first alive companion overlapping the feet cell {@code cell}, or null. Used by the path executor when a
     * step stalls so it can tell a blocking body from a blocking wall.
     */
    public static @Nullable CompanionEntity blockerInCell(TaskContext c, CompanionEntity self, Node cell) {
        double cx = cell.x() + 0.5;
        double cz = cell.z() + 0.5;
        AABB box = new AABB(cx - 0.85, cell.y() - 1.0, cz - 0.85, cx + 0.85, cell.y() + 2.0, cz + 0.85);
        List<CompanionEntity> found = c.level().getEntitiesOfClass(CompanionEntity.class, box);
        for (CompanionEntity other : found) {
            if (other == self || !other.isAlive() || other.isRemoved() || other.level() != c.level()) {
                continue;
            }
            if (blocksCell(other, cell)) {
                return other;
            }
        }
        return null;
    }

    /** Whether {@code entity} still stands across the feet cell {@code cell}. */
    public static boolean blocksCell(CompanionEntity entity, Node cell) {
        if (entity == null || entity.isRemoved() || !entity.isAlive()) {
            return false;
        }
        double dx = entity.getX() - (cell.x() + 0.5);
        double dz = entity.getZ() - (cell.z() + 0.5);
        return dx * dx + dz * dz <= 0.8 * 0.8 && Math.abs(entity.getY() - cell.y()) <= 1.1;
    }
}
