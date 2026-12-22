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
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.AbstractCauldronBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * Uses one carried item on a cauldron through the vanilla block interaction: filling an empty cauldron from a bucket,
 * filling glass bottles from a water cauldron, washing a banner or leather armor, dyeing or draining it. The real
 * {@code useItemOn} call decides what happens; the task only walks into reach, checks protection and verifies that the
 * cauldron accepted the interaction, returning the item when it did not.
 */
public final class CauldronTask implements Task {
    private static final int SEARCH_RADIUS = 6;

    private final @Nullable BlockPos requested;
    private final ItemMatcher matcher;
    private BlockPos cauldron;
    private Approach approach;
    private boolean done;
    private TaskStatus status = TaskStatus.RUNNING;
    private String summary = "";

    public CauldronTask(@Nullable BlockPos cauldron, String itemId) {
        this.requested = cauldron == null ? null : cauldron.immutable();
        this.matcher =
                ItemMatcher.parse(itemId).orElseThrow(() -> new IllegalArgumentException("unknown item: " + itemId));
    }

    @Override
    public String type() {
        return "use_cauldron";
    }

    @Override
    public void start(TaskContext c) {
        cauldron = requested;
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) return status;
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (cauldron == null) {
            cauldron = findCauldron(c, level);
            if (cauldron == null) {
                return finish(TaskStatus.FAILED, "there is no cauldron within " + SEARCH_RADIUS + " blocks");
            }
        }
        if (!level.hasChunkAt(cauldron)
                || !(level.getBlockState(cauldron).getBlock() instanceof AbstractCauldronBlock)) {
            return finish(TaskStatus.FAILED, "the cauldron at " + coords(cauldron) + " is gone");
        }
        if (!companion.hands().canInteract(cauldron) || PlaceGuard.protects(c, cauldron)) {
            return finish(TaskStatus.FAILED, coords(cauldron) + " is " + ProtectionText.describe(c, cauldron));
        }
        if (approach == null) approach = new Approach(cauldron);
        switch (approach.tick(c)) {
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case UNREACHABLE -> {
                return finish(TaskStatus.FAILED, "can't reach the cauldron at " + coords(cauldron));
            }
            case IN_REACH -> approach = null;
        }
        BlockState before = level.getBlockState(cauldron);
        if (!(before.getBlock() instanceof AbstractCauldronBlock)) {
            return finish(TaskStatus.FAILED, "the cauldron at " + coords(cauldron) + " changed");
        }
        List<ItemStack> taken = InventoryOps.remove(companion.inventory(), matcher, 1);
        if (taken.isEmpty() || taken.getFirst().isEmpty()) {
            return finish(TaskStatus.FAILED, "I don't have " + matcher.label());
        }
        InteractionResult result = companion.hands().useOnBlock(cauldron, taken.getFirst());
        BlockState after = level.getBlockState(cauldron);
        if (!result.consumesAction()) {
            return finish(TaskStatus.FAILED, "the cauldron at " + coords(cauldron) + " refused " + matcher.label());
        }
        String change = before.equals(after) ? "item used" : blockId(after);
        return finish(
                TaskStatus.SUCCESS,
                "used " + matcher.label() + " on the cauldron at " + coords(cauldron) + ": " + change);
    }

    private static @Nullable BlockPos findCauldron(TaskContext c, ServerLevel level) {
        CompanionEntity companion = c.companion();
        BlockPos origin = companion.blockPosition();
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int dx = -SEARCH_RADIUS; dx <= SEARCH_RADIUS; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -SEARCH_RADIUS; dz <= SEARCH_RADIUS; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (!level.hasChunkAt(pos)) continue;
                    if (!(level.getBlockState(pos).getBlock() instanceof AbstractCauldronBlock)) continue;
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

    private static String blockId(BlockState state) {
        return net.minecraft.core.registries.BuiltInRegistries.BLOCK
                .getKey(state.getBlock())
                .toString();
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
        if (approach != null) {
            approach.stop(c);
        }
    }

    @Override
    public String describe() {
        return cauldron == null ? "using a cauldron nearby" : "using the cauldron at " + coords(cauldron);
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
