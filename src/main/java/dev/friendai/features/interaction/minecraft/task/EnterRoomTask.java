package dev.friendai.features.interaction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.interaction.RoomPolicy;
import dev.friendai.features.interaction.minecraft.RoomGuard;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.movement.MoveHelper;
import dev.friendai.world.movement.Reach;
import dev.friendai.world.targeting.Threats;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;

/**
 * Enters the owner's enclosed room through a real wooden door, closes only the door the companion opened once the
 * doorway is clear, stays inside while the owner remains there and leaves the hold when the owner goes, a new order
 * arrives, the door disappears or no route can be proven. Threats inside the room are fought; outside ones are
 * ignored by the room guard that combat consults.
 */
public final class EnterRoomTask implements Task {
    private static final int THREAT_SCAN_INTERVAL = 10;
    private static final double ENTER_DISTANCE = 1.1;
    private static final double DOOR_REACH = Reach.DISTANCE + 0.5;

    private MoveHelper mover;
    private int threatTicks;
    private List<RoomPolicy.Threat> threats = List.of();
    private boolean heldInside;
    private String summary = "";
    private boolean done;
    private TaskStatus status = TaskStatus.RUNNING;

    @Override
    public String type() {
        return RoomGuard.TOOL;
    }

    @Override
    public void start(TaskContext c) {
        c.companion().roomGuard().beginHold();
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) {
            return status;
        }
        CompanionEntity companion = c.companion();
        RoomGuard guard = companion.roomGuard();
        ServerLevel level = c.level();
        RoomPolicy.Room room = guard.room();
        RoomPolicy.Door door = door(guard, companion);
        boolean doorRemoved = guard.heldDoor() != null && !stillDoor(level, guard.heldDoor());
        if (room == null || !guard.ownerInside() || doorRemoved) {
            if (heldInside && !guard.ownerInside()) {
                return finish(c, TaskStatus.SUCCESS, "the owner left the room");
            }
            String reason = room == null
                    ? "there is no enclosed room around the owner"
                    : doorRemoved ? "the room door was removed" : "the owner is no longer inside the room";
            return finish(c, TaskStatus.FAILED, reason);
        }
        if (threatTicks-- <= 0) {
            threatTicks = THREAT_SCAN_INTERVAL;
            refreshThreats(c, level);
        }
        boolean companionInside = guard.companionInside();
        if (companionInside) {
            heldInside = true;
        }
        boolean doorwayClear = door == null || guard.doorwayClear(level, new BlockPos(door.x(), door.y(), door.z()));
        RoomPolicy.Facts facts = new RoomPolicy.Facts(
                true,
                companionInside,
                doorwayClear,
                false,
                false,
                false,
                doorRemoved,
                false,
                door != null && door.redstonePowered(),
                door != null && door.openedByUs());
        RoomPolicy.Action action = RoomPolicy.decide(facts, room, threats, door);
        switch (action) {
            case EXIT -> {
                boolean ownerLeft = !guard.ownerInside();
                if (heldInside && ownerLeft) {
                    return finish(c, TaskStatus.SUCCESS, "the owner left the room");
                }
                return finish(c, TaskStatus.FAILED, "the room hold ended without a usable room");
            }
            case ENTER -> {
                return enter(c, companion, guard);
            }
            case FIGHT_INSIDE -> {
                stopMover(c);
                if (door != null && door.openedByUs()) {
                    guard.holdDoor(new BlockPos(door.x(), door.y(), door.z()));
                }
                return TaskStatus.RUNNING;
            }
            case CLOSE_BEHIND -> {
                return closeBehind(c, guard, door);
            }
            case HOLD -> {
                stopMover(c);
                if (door != null && door.openedByUs()) {
                    guard.holdDoor(new BlockPos(door.x(), door.y(), door.z()));
                }
                return TaskStatus.RUNNING;
            }
            case REFUSE -> {
                return finish(c, TaskStatus.FAILED, "the room cannot be held");
            }
        }
        return TaskStatus.RUNNING;
    }

    private TaskStatus enter(TaskContext c, CompanionEntity companion, RoomGuard guard) {
        ServerPlayer owner = companion.owner().orElse(null);
        if (owner == null || owner.level() != c.level()) {
            return finish(c, TaskStatus.FAILED, "the owner is not in this world");
        }
        if (mover == null) {
            mover = new MoveHelper(1.0, ENTER_DISTANCE, false);
        }
        MoveHelper.State state = mover.tick(c, owner.position());
        if (state == MoveHelper.State.STUCK) {
            return finish(c, TaskStatus.FAILED, "no route into the room");
        }
        if (guard.companionInside()) {
            heldInside = true;
            stopMover(c);
        } else if (state == MoveHelper.State.ARRIVED) {
            stopMover(c);
        }
        return TaskStatus.RUNNING;
    }

    private TaskStatus closeBehind(TaskContext c, RoomGuard guard, RoomPolicy.Door door) {
        if (door == null) {
            return TaskStatus.RUNNING;
        }
        CompanionEntity companion = c.companion();
        BlockPos pos = new BlockPos(door.x(), door.y(), door.z());
        guard.holdDoor(pos);
        stopMover(c);
        if (companion.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos)) > DOOR_REACH * DOOR_REACH) {
            if (mover == null) {
                mover = new MoveHelper(1.0, 1.0, false);
            }
            MoveHelper.State state = mover.tick(c, Vec3.atCenterOf(pos));
            if (state == MoveHelper.State.STUCK) {
                return finish(c, TaskStatus.FAILED, "can't reach the room door");
            }
            return TaskStatus.RUNNING;
        }
        ServerLevel level = c.level();
        BlockState before = level.getBlockState(pos);
        if (!stillDoor(level, pos) || !isOpen(before) || !guard.doorwayClear(level, pos)) {
            return TaskStatus.RUNNING;
        }
        if (!companion.hands().canInteract(pos)) {
            return finish(c, TaskStatus.FAILED, "the room door is protected");
        }
        companion.hands().use(pos);
        BlockState after = level.getBlockState(pos);
        if (stillDoor(level, pos) && !isOpen(after)) {
            companion.doorCloser().forget(pos);
            summary = "closed the room door behind me";
        }
        return TaskStatus.RUNNING;
    }

    private void refreshThreats(TaskContext c, ServerLevel level) {
        List<RoomPolicy.Threat> next = new ArrayList<>();
        Vec3 center = c.companion()
                .owner()
                .map(ServerPlayer::position)
                .orElse(c.companion().position());
        for (LivingEntity entity : Threats.threatsNear(level, center, 16.0, c.companion())) {
            BlockPos pos = entity.blockPosition();
            next.add(new RoomPolicy.Threat(
                    BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString(),
                    pos.getX(),
                    pos.getY(),
                    pos.getZ(),
                    true));
        }
        threats = List.copyOf(next);
    }

    private RoomPolicy.Door door(RoomGuard guard, CompanionEntity companion) {
        List<RoomPolicy.Door> doors = guard.doors();
        if (doors.isEmpty()) {
            return null;
        }
        BlockPos held = guard.heldDoor();
        if (held != null) {
            for (RoomPolicy.Door door : doors) {
                if (door.x() == held.getX() && door.z() == held.getZ() && Math.abs(door.y() - held.getY()) <= 1) {
                    return door;
                }
            }
        }
        BlockPos from = companion.blockPosition();
        return RoomPolicy.chooseDoor(doors, from.getX(), from.getY(), from.getZ())
                .orElseGet(() -> doors.getFirst());
    }

    private static boolean stillDoor(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.is(BlockTags.WOODEN_DOORS) || state.is(BlockTags.FENCE_GATES);
    }

    private static boolean isOpen(BlockState state) {
        return state.hasProperty(BlockStateProperties.OPEN) && state.getValue(BlockStateProperties.OPEN);
    }

    private TaskStatus finish(TaskContext c, TaskStatus result, String text) {
        stopMover(c);
        RoomGuard guard = c.companion().roomGuard();
        BlockPos held = guard.heldDoor();
        if (held != null) {
            ServerLevel level = c.level();
            BlockState state = level.getBlockState(held);
            if (stillDoor(level, held)
                    && isOpen(state)
                    && guard.doorwayClear(level, held)
                    && c.companion().getEyePosition().distanceToSqr(Vec3.atCenterOf(held)) <= DOOR_REACH * DOOR_REACH
                    && c.companion().hands().canInteract(held)) {
                c.companion().hands().use(held);
                c.companion().doorCloser().forget(held);
            }
        }
        guard.endHold();
        summary = text;
        status = result;
        done = true;
        return result;
    }

    private void stopMover(TaskContext c) {
        if (mover != null) {
            mover.stop(c);
            mover = null;
        }
    }

    @Override
    public void stop(TaskContext c) {
        if (!done) {
            finish(c, TaskStatus.FAILED, "the room hold stopped");
        } else {
            stopMover(c);
        }
    }

    @Override
    public String describe() {
        return "entering the owner's room and staying inside";
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
