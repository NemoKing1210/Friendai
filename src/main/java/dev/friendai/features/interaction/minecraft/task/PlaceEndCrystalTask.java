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
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * Places one carried End crystal on an obsidian or bedrock support through the real item interaction, which is what
 * lets vanilla's dragon fight respawn the dragon once the four portal-frame crystals stand. Protection, reach and
 * empty-space rules stay vanilla; a refused placement returns the crystal.
 */
public final class PlaceEndCrystalTask implements Task {
    private static final ItemMatcher CRYSTAL =
            ItemMatcher.parse("minecraft:end_crystal").orElseThrow();

    private final BlockPos support;
    private Approach approach;
    private boolean done;
    private TaskStatus status = TaskStatus.RUNNING;
    private String summary = "";

    public PlaceEndCrystalTask(BlockPos support) {
        this.support = support.immutable();
    }

    @Override
    public String type() {
        return "place_end_crystal";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) return status;
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (!level.hasChunkAt(support)) {
            return finish(TaskStatus.FAILED, "the crystal support at " + coords(support) + " is not loaded");
        }
        BlockState state = level.getBlockState(support);
        if (!state.is(Blocks.OBSIDIAN) && !state.is(Blocks.BEDROCK)) {
            return finish(TaskStatus.FAILED, coords(support) + " is not obsidian or bedrock");
        }
        BlockPos placeAt = support.above();
        if (!level.hasChunkAt(placeAt) || !level.getBlockState(placeAt).isAir()) {
            return finish(TaskStatus.FAILED, coords(placeAt) + " is not empty");
        }
        if (!companion.hands().canInteract(support) || PlaceGuard.protects(c, support)) {
            return finish(TaskStatus.FAILED, coords(support) + " is " + ProtectionText.describe(c, support));
        }
        if (approach == null) approach = new Approach(support);
        switch (approach.tick(c)) {
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case UNREACHABLE -> {
                return finish(TaskStatus.FAILED, "can't reach the crystal support at " + coords(support));
            }
            case IN_REACH -> approach = null;
        }
        if (!level.getBlockState(placeAt).isAir()) {
            return finish(TaskStatus.FAILED, coords(placeAt) + " became occupied");
        }
        List<ItemStack> taken = InventoryOps.remove(companion.inventory(), CRYSTAL, 1);
        if (taken.isEmpty() || taken.getFirst().isEmpty()) {
            return finish(TaskStatus.FAILED, "I don't have minecraft:end_crystal");
        }
        InteractionResult result = companion.hands().useOnBlock(support, taken.getFirst());
        AABB box = new AABB(
                placeAt.getX(),
                placeAt.getY(),
                placeAt.getZ(),
                placeAt.getX() + 1,
                placeAt.getY() + 2,
                placeAt.getZ() + 1);
        boolean placed = !level.getEntitiesOfClass(EndCrystal.class, box, crystal -> crystal.isAlive())
                .isEmpty();
        if (!result.consumesAction() || !placed) {
            return finish(TaskStatus.FAILED, "the support at " + coords(support) + " refused the End crystal");
        }
        return finish(TaskStatus.SUCCESS, "placed an End crystal on the support at " + coords(support));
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
        return "placing an End crystal on " + coords(support);
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
