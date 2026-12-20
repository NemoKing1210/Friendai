package dev.friendai.features.interaction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.interaction.ChoreRules;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.Approach;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Plants a carried sapling matching a felled tree on a safe dirt or grass block. Protection, build sites, a foreign
 * surface and the sapling-to-wood rule come from {@link ChoreRules}; the placement itself is the ordinary vanilla
 * block-item use through the companion's hands.
 */
public final class ReplantSaplingTask implements Task {
    private final BlockPos soil;
    private final String wood;

    private Approach approach;
    private String summary = "";
    private boolean done;
    private TaskStatus status = TaskStatus.RUNNING;

    /** @param wood optional wood id such as {@code oak_log}; empty derives it from the carried sapling */
    public ReplantSaplingTask(BlockPos soil, String wood) {
        this.soil = soil;
        this.wood = wood == null ? "" : wood.strip();
    }

    @Override
    public String type() {
        return "replant_sapling";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) {
            return status;
        }
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (!level.hasChunkAt(soil)) {
            return finish(TaskStatus.FAILED, "the planting spot is not loaded");
        }
        if (!dirt(level.getBlockState(soil))) {
            return finish(
                    TaskStatus.FAILED,
                    ChoreRules.Refusal.WRONG_SURFACE.name().toLowerCase(java.util.Locale.ROOT)
                            + ": the block below the sapling must be dirt or grass");
        }
        BlockPos target = soil.above();
        if (!level.getBlockState(target).isAir()) {
            return finish(TaskStatus.FAILED, "the planting cell at " + coords(target) + " is not empty");
        }
        String woodId = resolveWood(c);
        if (woodId.isEmpty()) {
            return finish(
                    TaskStatus.FAILED,
                    ChoreRules.Refusal.NO_ITEM.name().toLowerCase(java.util.Locale.ROOT)
                            + ": no matching sapling is carried");
        }
        String saplingId = ChoreRules.matchingSapling(woodId).orElse("");
        if (saplingId.isEmpty()) {
            return finish(TaskStatus.FAILED, "there is no sapling form for " + woodId);
        }
        String fullSapling = saplingId.contains(":") ? saplingId : "minecraft:" + saplingId;
        ItemMatcher saplingMatcher = ItemMatcher.parse(fullSapling).orElse(null);
        if (saplingMatcher == null) {
            return finish(TaskStatus.FAILED, "unknown sapling item " + fullSapling);
        }
        int carried = InventoryOps.count(companion.inventory(), saplingMatcher);
        boolean protectedOrForeign = !companion.hands().canInteract(soil)
                || !companion.hands().canInteract(target)
                || PlaceGuard.protects(c, soil)
                || PlaceGuard.protects(c, target);
        boolean inBuildSite = PlaceGuard.insideAnyPlace(c, soil) || PlaceGuard.insideAnyPlace(c, target);
        ChoreRules.ReplantFacts facts = new ChoreRules.ReplantFacts(
                woodId,
                true,
                level.getBlockState(target).isAir(),
                protectedOrForeign,
                inBuildSite,
                carried,
                woodId.contains("dark_oak") || woodId.contains("giant"));
        ChoreRules.ReplantPlan plan = ChoreRules.replan(woodId, facts).orElse(null);
        if (plan == null) {
            ChoreRules.Refusal refusal = protectedOrForeign
                    ? ChoreRules.Refusal.PROTECTED
                    : inBuildSite ? ChoreRules.Refusal.PROTECTED : ChoreRules.Refusal.NO_ITEM;
            return finish(
                    TaskStatus.FAILED,
                    "cannot replant at " + coords(soil) + ": " + refusal.name().toLowerCase(java.util.Locale.ROOT));
        }
        if (plan.usesFour()) {
            List<BlockPos> spots = fourSpots(soil);
            for (BlockPos spot : spots) {
                if (!dirt(level.getBlockState(spot))
                        || !level.getBlockState(spot.above()).isAir()) {
                    return finish(TaskStatus.FAILED, "a giant sapling needs a clear 2x2 dirt patch");
                }
                if (!companion.hands().canInteract(spot) || PlaceGuard.protects(c, spot)) {
                    return finish(
                            TaskStatus.FAILED,
                            ChoreRules.Refusal.PROTECTED.name().toLowerCase(java.util.Locale.ROOT));
                }
            }
            if (carried < 4) {
                return finish(TaskStatus.FAILED, "a giant sapling needs 4 " + fullSapling);
            }
        }
        if (approach == null) {
            approach = new Approach(target);
        }
        switch (approach.tick(c)) {
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case UNREACHABLE -> {
                return finish(TaskStatus.FAILED, "can't reach the planting spot at " + coords(soil));
            }
            case IN_REACH -> approach = null;
        }
        // Re-read the world after the walk and re-check protection before spending a sapling.
        if (!dirt(level.getBlockState(soil))
                || !level.getBlockState(target).isAir()
                || !companion.hands().canInteract(soil)
                || PlaceGuard.protects(c, soil)) {
            return finish(TaskStatus.FAILED, "the planting spot changed while approaching");
        }
        int planted = 0;
        if (plan.usesFour()) {
            for (BlockPos spot : fourSpots(soil)) {
                if (!placeOne(c, spot, fullSapling, saplingMatcher)) {
                    summary = "planted " + planted + " of 4 saplings";
                    return finish(TaskStatus.FAILED, summary);
                }
                planted++;
            }
        } else if (placeOne(c, soil, fullSapling, saplingMatcher)) {
            planted = 1;
        } else {
            return finish(TaskStatus.FAILED, "the vanilla placement of " + fullSapling + " was refused");
        }
        summary = "planted " + planted + " " + fullSapling + " at " + coords(target);
        return finish(TaskStatus.SUCCESS, summary);
    }

    private boolean placeOne(TaskContext c, BlockPos soilPos, String saplingId, ItemMatcher matcher) {
        CompanionEntity companion = c.companion();
        List<ItemStack> taken = InventoryOps.remove(companion.inventory(), matcher, 1);
        if (taken.isEmpty()) {
            return false;
        }
        companion.hands().place(taken.getFirst(), soilPos, Direction.UP);
        BlockState placed = c.level().getBlockState(soilPos.above());
        return placed.getBlock() == blockOf(saplingId);
    }

    private String resolveWood(TaskContext c) {
        if (!wood.isEmpty()) {
            return wood.contains(":") ? wood : "minecraft:" + wood;
        }
        CompanionEntity companion = c.companion();
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem item)) {
                continue;
            }
            String id = BuiltInRegistries.BLOCK.getKey(item.getBlock()).toString();
            if (!id.endsWith("_sapling") && !id.endsWith("mangrove_propagule")) {
                continue;
            }
            String candidate =
                    id.endsWith("mangrove_propagule") ? "minecraft:mangrove_log" : id.replace("_sapling", "_log");
            if (ChoreRules.matchingSapling(candidate).orElse("").equals(id)) {
                return candidate;
            }
        }
        return "";
    }

    private static List<BlockPos> fourSpots(BlockPos soil) {
        List<BlockPos> spots = new ArrayList<>(4);
        spots.add(soil);
        spots.add(soil.east());
        spots.add(soil.south());
        spots.add(soil.south().east());
        return spots;
    }

    private static boolean dirt(BlockState state) {
        return state.is(BlockTags.DIRT) || state.is(Blocks.GRASS_BLOCK);
    }

    private static net.minecraft.world.level.block.Block blockOf(String itemId) {
        var id = net.minecraft.resources.Identifier.tryParse(itemId);
        if (id == null || !BuiltInRegistries.BLOCK.containsKey(id)) {
            return Blocks.AIR;
        }
        return BuiltInRegistries.BLOCK.getValue(id);
    }

    private TaskStatus finish(TaskStatus result, String text) {
        stopApproach();
        summary = text;
        status = result;
        done = true;
        return result;
    }

    private void stopApproach() {
        if (approach != null) {
            approach = null;
        }
    }

    @Override
    public void stop(TaskContext c) {
        if (approach != null) {
            approach.stop(c);
            approach = null;
        }
    }

    @Override
    public String describe() {
        return "planting a sapling at " + coords(soil.above());
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }
}
