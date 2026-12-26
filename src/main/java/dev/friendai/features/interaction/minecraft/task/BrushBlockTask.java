package dev.friendai.features.interaction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.task.autonomy.ProtectionText;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.Approach;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.BrushableBlock;
import net.minecraft.world.level.block.entity.BrushableBlockEntity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Brushes one suspicious sand or gravel block through the real {@link BrushableBlockEntity#brush} routine: every ten
 * ticks the real vanilla brush tick advances the block once, with protection and reach checked first, then the drops
 * are collected and reported.
 */
public final class BrushBlockTask implements Task {
    private static final int SEARCH_RADIUS = 6;
    private static final int BRUSH_INTERVAL = 10;
    private static final int MAX_BRUSH_TICKS = 240;
    private static final ItemMatcher BRUSH =
            ItemMatcher.parse("minecraft:brush").orElseThrow();

    private final @Nullable BlockPos requested;
    private BlockPos target;
    private Approach approach;
    private DropCollector collector;
    private int cooldown;
    private int elapsed;
    private boolean done;
    private TaskStatus status = TaskStatus.RUNNING;
    private String summary = "";

    public BrushBlockTask(@Nullable BlockPos target) {
        this.requested = target == null ? null : target.immutable();
    }

    @Override
    public boolean ownsDropCollection() {
        return true;
    }

    @Override
    public String type() {
        return "brush_block";
    }

    @Override
    public void start(TaskContext c) {
        target = requested;
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) return status;
        if (collector != null) {
            if (collector.tick(c) == DropCollector.State.COLLECTING) return TaskStatus.RUNNING;
            return finish(TaskStatus.SUCCESS, "brushed the block at " + coords(target));
        }
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (target == null) {
            target = findBrushable(c, level);
            if (target == null) {
                return finish(
                        TaskStatus.FAILED, "there is no suspicious sand or gravel within " + SEARCH_RADIUS + " blocks");
            }
        }
        if (!level.hasChunkAt(target)) {
            return finish(TaskStatus.FAILED, "the suspicious block at " + coords(target) + " is not loaded");
        }
        if (!(level.getBlockState(target).getBlock() instanceof BrushableBlock)) {
            return finish(TaskStatus.FAILED, "there is no suspicious block at " + coords(target));
        }
        if (!companion.hands().canInteract(target) || PlaceGuard.protects(c, target)) {
            return finish(TaskStatus.FAILED, coords(target) + " is " + ProtectionText.describe(c, target));
        }
        if (InventoryOps.count(companion.inventory(), BRUSH) == 0) {
            return finish(TaskStatus.FAILED, "I don't have minecraft:brush");
        }
        if (approach == null) approach = new Approach(target);
        switch (approach.tick(c)) {
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case UNREACHABLE -> {
                return finish(TaskStatus.FAILED, "can't reach the suspicious block at " + coords(target));
            }
            case IN_REACH -> approach = null;
        }
        if (!level.getBlockState(target)
                        .getBlock()
                        .equals(level.getBlockState(target).getBlock())
                || !(level.getBlockState(target).getBlock() instanceof BrushableBlock)) {
            return finish(TaskStatus.SUCCESS, "brushed the block at " + coords(target));
        }
        if (cooldown > 0) {
            cooldown--;
            return TaskStatus.RUNNING;
        }
        if (++elapsed > MAX_BRUSH_TICKS) {
            return finish(TaskStatus.FAILED, "brushing at " + coords(target) + " did not finish in time");
        }
        if (!(level.getBlockEntity(target) instanceof BrushableBlockEntity brushable)) {
            return finish(TaskStatus.FAILED, "the suspicious block at " + coords(target) + " has no brushable state");
        }
        Direction face = faceToward(target, companion.getEyePosition());
        ItemStack brush = brushStack(companion);
        boolean completed =
                brushable.brush(level.getGameTime(), level, companion.hands().player(), face, brush);
        cooldown = BRUSH_INTERVAL;
        if (!completed) return TaskStatus.RUNNING;
        wearBrush(companion);
        collector = new DropCollector(Vec3.atCenterOf(target), 2);
        if (collector.tick(c) == DropCollector.State.COLLECTING) return TaskStatus.RUNNING;
        return finish(TaskStatus.SUCCESS, "brushed the block at " + coords(target));
    }

    /** One brush use wears the carried brush by one point, removing it when the durability is spent. */
    private static void wearBrush(CompanionEntity companion) {
        int slot = brushStackSlot(companion);
        if (slot < 0) return;
        ItemStack brush = companion.inventory().getItem(slot);
        if (!brush.isDamageableItem()) return;
        if (brush.getDamageValue() + 1 >= brush.getMaxDamage()) {
            companion.inventory().removeItem(slot, 1);
        } else {
            brush.setDamageValue(brush.getDamageValue() + 1);
            companion.inventory().setChanged();
        }
    }

    private static int brushStackSlot(CompanionEntity companion) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && BRUSH.test(stack)) return slot;
        }
        return -1;
    }

    private static ItemStack brushStack(CompanionEntity companion) {
        int slot = brushStackSlot(companion);
        return slot < 0 ? ItemStack.EMPTY : companion.inventory().getItem(slot).copyWithCount(1);
    }

    private static @Nullable BlockPos findBrushable(TaskContext c, ServerLevel level) {
        CompanionEntity companion = c.companion();
        BlockPos origin = companion.blockPosition();
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int dx = -SEARCH_RADIUS; dx <= SEARCH_RADIUS; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -SEARCH_RADIUS; dz <= SEARCH_RADIUS; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (!level.hasChunkAt(pos)) continue;
                    if (!(level.getBlockState(pos).getBlock() instanceof BrushableBlock)) continue;
                    if (!companion.hands().canInteract(pos) || PlaceGuard.protects(c, pos)) continue;
                    double distance = companion.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = pos.immutable();
                    }
                }
            }
        }
        return best;
    }

    private static Direction faceToward(BlockPos pos, Vec3 eye) {
        Vec3 direction = eye.subtract(Vec3.atCenterOf(pos));
        double x = Math.abs(direction.x);
        double y = Math.abs(direction.y);
        double z = Math.abs(direction.z);
        if (y > x && y > z) return direction.y > 0 ? Direction.UP : Direction.DOWN;
        if (x > z) return direction.x > 0 ? Direction.EAST : Direction.WEST;
        return direction.z > 0 ? Direction.SOUTH : Direction.NORTH;
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    private TaskStatus finish(TaskStatus status, String summary) {
        this.status = status;
        this.summary = summary;
        this.done = true;
        return status;
    }

    @Override
    public void stop(TaskContext c) {
        if (approach != null) approach.stop(c);
    }

    @Override
    public String describe() {
        return target == null ? "brushing a suspicious block nearby" : "brushing the block at " + coords(target);
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
