package dev.friendai.features.interaction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.task.autonomy.ProtectionText;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.Approach;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/** Fills one carried glass bottle from a verified water source through the vanilla bottle item use. */
public final class FillBottleTask implements Task {
    private static final ItemMatcher GLASS_BOTTLE =
            ItemMatcher.parse("minecraft:glass_bottle").orElseThrow();

    private final BlockPos cell;
    private Approach approach;
    private boolean done;
    private TaskStatus status = TaskStatus.RUNNING;
    private String summary = "";

    public FillBottleTask(BlockPos cell) {
        this.cell = cell.immutable();
    }

    @Override
    public String type() {
        return "fill_bottle";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) return status;
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (!isWaterSource(level, cell)) {
            return finish(TaskStatus.FAILED, "there is no water source at " + coords());
        }
        if (!companion.hands().canInteract(cell) || PlaceGuard.protects(c, cell)) {
            return finish(TaskStatus.FAILED, coords() + " is " + ProtectionText.describe(c, cell));
        }
        if (InventoryOps.count(companion.inventory(), GLASS_BOTTLE) == 0) {
            return finish(TaskStatus.FAILED, "I don't have minecraft:glass_bottle");
        }
        if (approach == null) approach = new Approach(cell);
        switch (approach.tick(c)) {
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case UNREACHABLE -> {
                return finish(TaskStatus.FAILED, "can't reach the water source at " + coords());
            }
            case IN_REACH -> approach = null;
        }
        if (!isWaterSource(level, cell)) {
            return finish(TaskStatus.FAILED, "the water source at " + coords() + " is gone");
        }
        int bottlesBefore = InventoryOps.count(companion.inventory(), GLASS_BOTTLE);
        int potionsBefore = companion.inventory().countItem(Items.POTION);
        List<ItemStack> taken = InventoryOps.remove(companion.inventory(), GLASS_BOTTLE, 1);
        if (taken.isEmpty()) return finish(TaskStatus.FAILED, "I don't have minecraft:glass_bottle");
        companion.hands().useItem(taken.getFirst(), Vec3.atCenterOf(cell));
        int bottles = InventoryOps.count(companion.inventory(), GLASS_BOTTLE);
        int potions = companion.inventory().countItem(Items.POTION);
        if (potions > potionsBefore && bottles < bottlesBefore) {
            return finish(TaskStatus.SUCCESS, "filled 1 water bottle from the source at " + coords());
        }
        return finish(TaskStatus.FAILED, "the water source at " + coords() + " could not fill the bottle");
    }

    private static boolean isWaterSource(ServerLevel level, BlockPos cell) {
        return level.hasChunkAt(cell)
                && level.getFluidState(cell).isSource()
                && level.getFluidState(cell).is(net.minecraft.tags.FluidTags.WATER);
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    private String coords() {
        return coords(cell);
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
        return "filling a bottle at " + coords();
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
