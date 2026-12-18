package dev.friendai.features.interaction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.queue.CommittedEvent;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.Approach;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EndPortalFrameBlock;
import net.minecraft.world.level.block.state.BlockState;

/** Places the missing eyes of a real End portal ring through vanilla item-on-block interactions. */
public final class ActivateEndPortalTask implements Task {
    private static final int MAX_FRAMES = 12;
    private final BlockPos center;
    private final List<BlockPos> frames = new ArrayList<>(MAX_FRAMES);
    private final ItemMatcher eyes = ItemMatcher.parse("minecraft:ender_eye").orElseThrow();
    private Approach approach;
    private BlockPos working;
    private String summary = "";
    private boolean failed;
    private CommittedEvent committed;

    public ActivateEndPortalTask(BlockPos center) {
        this.center = center.immutable();
    }

    @Override
    public String type() {
        return "activate_end_portal";
    }

    @Override
    public void start(TaskContext c) {
        frames.clear();
        for (int d = -1; d <= 1; d++) {
            frames.add(center.offset(d, 0, -2));
            frames.add(center.offset(d, 0, 2));
            frames.add(center.offset(-2, 0, d));
            frames.add(center.offset(2, 0, d));
        }
        for (BlockPos frame : frames) {
            if (!c.level().getBlockState(frame).is(Blocks.END_PORTAL_FRAME)) {
                fail("the End portal ring is incomplete at " + coords(frame));
                return;
            }
        }
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (failed) return TaskStatus.FAILED;
        if (portalOpen(c)) {
            summary = "the End portal at " + coords(center) + " is already active";
            committed = event(c);
            return TaskStatus.SUCCESS;
        }
        BlockPos next = null;
        for (BlockPos frame : frames) {
            BlockState state = c.level().getBlockState(frame);
            if (!state.is(Blocks.END_PORTAL_FRAME)) {
                fail("the End portal frame at " + coords(frame) + " changed");
                return TaskStatus.FAILED;
            }
            if (!state.getValue(EndPortalFrameBlock.HAS_EYE)) {
                next = frame;
                break;
            }
        }
        if (next == null) {
            if (portalOpen(c)) {
                summary = "activated the End portal at " + coords(center);
                return TaskStatus.SUCCESS;
            }
            fail("the End portal did not open; check the ring facings and shape");
            return TaskStatus.FAILED;
        }
        if (!next.equals(working)) {
            working = next;
            if (approach != null) approach.stop(c);
            approach = new Approach(next);
        }
        switch (approach.tick(c)) {
            case UNREACHABLE -> {
                fail("I can't reach the End portal frame at " + coords(next));
                return TaskStatus.FAILED;
            }
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case IN_REACH -> approach = null;
        }
        CompanionEntity companion = c.companion();
        if (!companion.hands().canInteract(next)) {
            fail("the End portal frame at " + coords(next) + " is protected");
            return TaskStatus.FAILED;
        }
        BlockState live = c.level().getBlockState(next);
        if (!live.is(Blocks.END_PORTAL_FRAME) || live.getValue(EndPortalFrameBlock.HAS_EYE)) {
            fail("the End portal frame at " + coords(next) + " changed while approaching");
            return TaskStatus.FAILED;
        }
        if (InventoryOps.count(companion.inventory(), eyes) < 1) {
            fail("I need an eye of ender for the frame at " + coords(next));
            return TaskStatus.FAILED;
        }
        List<ItemStack> taken = InventoryOps.remove(companion.inventory(), eyes, 1);
        if (taken.isEmpty() || taken.get(0).isEmpty()) {
            fail("I could not take an eye of ender for the frame at " + coords(next));
            return TaskStatus.FAILED;
        }
        companion.hands().useOnBlock(next, taken.get(0));
        BlockState after = c.level().getBlockState(next);
        if (!after.is(Blocks.END_PORTAL_FRAME) || !after.getValue(EndPortalFrameBlock.HAS_EYE)) {
            fail("the eye of ender was not accepted by the frame at " + coords(next));
            return TaskStatus.FAILED;
        }
        working = null;
        if (portalOpen(c)) {
            summary = "activated the End portal at " + coords(center);
            committed = event(c);
            return TaskStatus.SUCCESS;
        }
        return TaskStatus.RUNNING;
    }

    private CommittedEvent event(TaskContext c) {
        return new CommittedEvent(
                CommittedEvent.Kind.PORTAL_ACTIVATED,
                c.level().dimension().identifier().toString(),
                center.getX(),
                center.getY(),
                center.getZ(),
                c.level().getGameTime());
    }

    @Override
    public java.util.Optional<TaskWorkResult> workResult() {
        if (committed == null) return java.util.Optional.empty();
        return java.util.Optional.of(new TaskWorkResult(List.of(), "completed", "", "continue", List.of(committed)));
    }

    private boolean portalOpen(TaskContext c) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (!c.level().getBlockState(center.offset(dx, 0, dz)).is(Blocks.END_PORTAL)) {
                    return false;
                }
            }
        }
        return true;
    }

    private void fail(String reason) {
        summary = reason;
        failed = true;
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    @Override
    public void stop(TaskContext c) {
        if (approach != null) approach.stop(c);
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public String describe() {
        return "filling the End portal at " + coords(center);
    }
}
