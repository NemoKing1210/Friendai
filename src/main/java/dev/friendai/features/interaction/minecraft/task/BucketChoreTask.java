package dev.friendai.features.interaction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.interaction.ChoreRules;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.Approach;
import dev.friendai.world.targeting.Threats;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Bucketable;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SimpleWaterloggedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * The non-water bucket chores: fill a bucket with a lava source, scoop powder snow from its block, or scoop a fish or
 * other bucketable creature with the vanilla bucket interaction. Each action refuses out-of-reach, protected,
 * wrong-surface, no-item and would-enter-fluid cases through {@link ChoreRules#bucketRefusal}, walks to a safe reach
 * first and never steps into the fluid.
 */
public final class BucketChoreTask implements Task {
    public enum Action {
        FILL_LAVA,
        SCOOP_FISH,
        SCOOP_POWDER_SNOW
    }

    private static final ItemMatcher EMPTY_BUCKET =
            ItemMatcher.parse("minecraft:bucket").orElseThrow();
    private static final ItemMatcher WATER_BUCKET =
            ItemMatcher.parse("minecraft:water_bucket").orElseThrow();
    private static final double ENTITY_SEARCH_RADIUS = 3.0;

    private final BlockPos cell;
    private final Action action;

    private Approach approach;
    private @Nullable LivingEntity fish;
    private String summary = "";
    private boolean done;
    private TaskStatus status = TaskStatus.RUNNING;

    public BucketChoreTask(BlockPos cell, Action action) {
        this.cell = cell;
        this.action = action;
    }

    @Override
    public String type() {
        return "use_bucket";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) {
            return status;
        }
        return switch (action) {
            case FILL_LAVA -> tickFillLava(c);
            case SCOOP_POWDER_SNOW -> tickPowderSnow(c);
            case SCOOP_FISH -> tickFish(c);
        };
    }

    private TaskStatus tickFillLava(TaskContext c) {
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (!lavaSource(level, cell)) {
            return finish(TaskStatus.FAILED, "there is no lava source at " + coords(cell));
        }
        TaskStatus refusal = refusal(c, ChoreRules.BucketAction.FILL_LAVA, cell, false, true, true);
        if (refusal != null) {
            return refusal;
        }
        TaskStatus reached = reach(c, cell);
        if (reached != null) {
            return reached;
        }
        if (!lavaSource(level, cell)) {
            return finish(TaskStatus.FAILED, "the lava source at " + coords(cell) + " is gone");
        }
        TaskStatus afterWalk = refusal(c, ChoreRules.BucketAction.FILL_LAVA, cell, false, true, true);
        if (afterWalk != null) {
            return afterWalk;
        }
        int before = companion.inventory().countItem(Items.LAVA_BUCKET);
        List<ItemStack> taken = InventoryOps.remove(companion.inventory(), EMPTY_BUCKET, 1);
        if (taken.isEmpty()) {
            return finish(TaskStatus.FAILED, "I don't have an empty bucket");
        }
        companion.hands().useItem(taken.getFirst(), Vec3.atCenterOf(cell));
        boolean gained = companion.inventory().countItem(Items.LAVA_BUCKET) == before + 1;
        if (gained && !lavaSource(level, cell)) {
            return finish(TaskStatus.SUCCESS, "filled 1 minecraft:lava_bucket from the source at " + coords(cell));
        }
        return finish(
                TaskStatus.FAILED,
                gained
                        ? "the lava source at " + coords(cell) + " is still there"
                        : "the lava source at " + coords(cell) + " could not be collected");
    }

    private TaskStatus tickPowderSnow(TaskContext c) {
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (!level.getBlockState(cell).is(Blocks.POWDER_SNOW)) {
            return finish(TaskStatus.FAILED, "there is no powder snow at " + coords(cell));
        }
        TaskStatus refusal = refusal(c, ChoreRules.BucketAction.SCOOP_POWDER_SNOW, cell, false, true, true);
        if (refusal != null) {
            return refusal;
        }
        TaskStatus reached = reach(c, cell);
        if (reached != null) {
            return reached;
        }
        if (!level.getBlockState(cell).is(Blocks.POWDER_SNOW)) {
            return finish(TaskStatus.FAILED, "the powder snow at " + coords(cell) + " is gone");
        }
        TaskStatus afterWalk = refusal(c, ChoreRules.BucketAction.SCOOP_POWDER_SNOW, cell, false, true, true);
        if (afterWalk != null) {
            return afterWalk;
        }
        int before = companion.inventory().countItem(Items.POWDER_SNOW_BUCKET);
        List<ItemStack> taken = InventoryOps.remove(companion.inventory(), EMPTY_BUCKET, 1);
        if (taken.isEmpty()) {
            return finish(TaskStatus.FAILED, "I don't have an empty bucket");
        }
        companion.hands().useItem(taken.getFirst(), Vec3.atCenterOf(cell));
        boolean gained = companion.inventory().countItem(Items.POWDER_SNOW_BUCKET) == before + 1;
        if (gained && !level.getBlockState(cell).is(Blocks.POWDER_SNOW)) {
            return finish(TaskStatus.SUCCESS, "filled 1 minecraft:powder_snow_bucket from the snow at " + coords(cell));
        }
        return finish(
                TaskStatus.FAILED,
                gained
                        ? "the powder snow at " + coords(cell) + " is still there"
                        : "the powder snow at " + coords(cell) + " could not be collected");
    }

    private TaskStatus tickFish(TaskContext c) {
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (fish != null
                && (!fish.isAlive()
                        || fish.isRemoved()
                        || fish.level() != level
                        || !(fish instanceof Bucketable)
                        || Threats.isProtected(fish, companion))) {
            fish = null;
            approach = null;
        }
        if (fish == null) {
            fish = nearestBucketable(level, cell, companion);
            approach = null;
            if (fish == null) {
                return finish(TaskStatus.FAILED, "there is no bucketable fish near " + coords(cell));
            }
        }
        BlockPos entityPos = fish.blockPosition();
        TaskStatus refusal = refusal(c, ChoreRules.BucketAction.SCOOP_FISH, entityPos, true, false, true);
        if (refusal != null) {
            return refusal;
        }
        TaskStatus reached = reach(c, entityPos);
        if (reached != null) {
            return reached;
        }
        if (!fish.isAlive() || fish.isRemoved() || !(fish instanceof Bucketable bucketable)) {
            fish = null;
            return TaskStatus.RUNNING;
        }
        TaskStatus afterWalk = refusal(c, ChoreRules.BucketAction.SCOOP_FISH, fish.blockPosition(), true, false, true);
        if (afterWalk != null) {
            return afterWalk;
        }
        ItemStack result = bucketable.getBucketItemStack();
        Item resultItem = result.getItem();
        int before = companion.inventory().countItem(resultItem);
        List<ItemStack> taken = InventoryOps.remove(companion.inventory(), WATER_BUCKET, 1);
        if (taken.isEmpty()) {
            return finish(TaskStatus.FAILED, "I don't have a minecraft:water_bucket");
        }
        int entityId = fish.getId();
        companion.hands().interact(fish, taken.getFirst());
        boolean removed = fish.isRemoved() || !fish.isAlive();
        boolean gained = companion.inventory().countItem(resultItem) > before;
        if (removed && gained) {
            return finish(
                    TaskStatus.SUCCESS,
                    "scooped 1 " + BuiltInRegistries.ITEM.getKey(resultItem) + " at " + coords(entityPos));
        }
        fish = null;
        return finish(TaskStatus.FAILED, "the fish at " + coords(entityPos) + " (" + entityId + ") refused the bucket");
    }

    private TaskStatus refusal(
            TaskContext c,
            ChoreRules.BucketAction policyAction,
            BlockPos target,
            boolean targetIsEntity,
            boolean sourceCell,
            boolean needsEmptyBucket) {
        CompanionEntity companion = c.companion();
        Vec3 center = Vec3.atCenterOf(target);
        double reach = Math.sqrt(companion.getEyePosition().distanceToSqr(center));
        boolean protectedTarget = !companion.hands().canInteract(target)
                || targetIsEntity && fish != null && Threats.isProtected(fish, companion);
        boolean bankSolid = companion.onGround() && !companion.isInWater() && !companion.isInLava();
        boolean hasEmpty = InventoryOps.count(companion.inventory(), EMPTY_BUCKET) > 0;
        boolean hasWater = InventoryOps.count(companion.inventory(), WATER_BUCKET) > 0;
        boolean bucket = targetIsEntity ? hasWater : needsEmptyBucket && hasEmpty;
        ChoreRules.BucketFacts facts = new ChoreRules.BucketFacts(
                policyAction, reach, protectedTarget, sourceCell, bankSolid, bucket, false, targetIsEntity);
        return ChoreRules.bucketRefusal(facts)
                .map(refusal -> finish(
                        TaskStatus.FAILED,
                        "bucket action refused at " + coords(target) + ": "
                                + refusal.name().toLowerCase(Locale.ROOT)))
                .orElse(null);
    }

    private TaskStatus reach(TaskContext c, BlockPos target) {
        if (approach == null) {
            approach = new Approach(target);
        }
        switch (approach.tick(c)) {
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case UNREACHABLE -> {
                return finish(TaskStatus.FAILED, "can't reach " + coords(target));
            }
            case IN_REACH -> approach = null;
        }
        return null;
    }

    private static boolean lavaSource(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof SimpleWaterloggedBlock) {
            return false;
        }
        FluidState fluid = level.getFluidState(pos);
        return fluid.is(FluidTags.LAVA) && fluid.isSource();
    }

    private static @Nullable LivingEntity nearestBucketable(
            ServerLevel level, BlockPos around, CompanionEntity companion) {
        AABB box = new AABB(around).inflate(ENTITY_SEARCH_RADIUS);
        return level
                .getEntitiesOfClass(
                        LivingEntity.class,
                        box,
                        entity -> entity instanceof Bucketable
                                && entity.isAlive()
                                && !entity.isRemoved()
                                && !Threats.isProtected(entity, companion))
                .stream()
                .min(Comparator.comparingDouble(entity -> entity.position().distanceToSqr(companion.position())))
                .orElse(null);
    }

    private TaskStatus finish(TaskStatus result, String text) {
        summary = text;
        status = result;
        done = true;
        return result;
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
        return switch (action) {
            case FILL_LAVA -> "filling a bucket with lava at " + coords(cell);
            case SCOOP_FISH -> "scooping a fish near " + coords(cell);
            case SCOOP_POWDER_SNOW -> "scooping powder snow at " + coords(cell);
        };
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }
}
