package dev.friendai.features.survival.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionLifeData;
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
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * Charges a respawn anchor with one carried glowstone through the real block interaction, and records it as the
 * owner's companion respawn checkpoint when the anchor is in a dimension where anchors can set spawn.
 */
public final class ChargeRespawnAnchorTask implements Task {
    private static final int SEARCH_RADIUS = 6;
    private static final ItemMatcher GLOWSTONE =
            ItemMatcher.parse("minecraft:glowstone").orElseThrow();

    private final @Nullable BlockPos requested;
    private BlockPos anchor;
    private Approach approach;
    private boolean done;
    private TaskStatus status = TaskStatus.RUNNING;
    private String summary = "";

    public ChargeRespawnAnchorTask(@Nullable BlockPos anchor) {
        this.requested = anchor == null ? null : anchor.immutable();
    }

    @Override
    public String type() {
        return "charge_respawn_anchor";
    }

    @Override
    public void start(TaskContext c) {
        anchor = requested;
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) return status;
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (anchor == null) {
            anchor = findAnchor(c, level);
            if (anchor == null) {
                return finish(TaskStatus.FAILED, "there is no respawn anchor within " + SEARCH_RADIUS + " blocks");
            }
        }
        if (!level.hasChunkAt(anchor) || !(level.getBlockState(anchor).getBlock() instanceof RespawnAnchorBlock)) {
            return finish(TaskStatus.FAILED, "the respawn anchor at " + coords(anchor) + " is gone");
        }
        if (!companion.hands().canInteract(anchor) || PlaceGuard.protects(c, anchor)) {
            return finish(TaskStatus.FAILED, coords(anchor) + " is " + ProtectionText.describe(c, anchor));
        }
        if (approach == null) approach = new Approach(anchor);
        switch (approach.tick(c)) {
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case UNREACHABLE -> {
                return finish(TaskStatus.FAILED, "can't reach the respawn anchor at " + coords(anchor));
            }
            case IN_REACH -> approach = null;
        }
        BlockState before = level.getBlockState(anchor);
        if (!(before.getBlock() instanceof RespawnAnchorBlock)) {
            return finish(TaskStatus.FAILED, "the respawn anchor at " + coords(anchor) + " changed");
        }
        int charge = before.getValue(RespawnAnchorBlock.CHARGE);
        if (charge >= RespawnAnchorBlock.MAX_CHARGES) {
            return finish(TaskStatus.FAILED, "the respawn anchor at " + coords(anchor) + " is already fully charged");
        }
        List<ItemStack> taken = InventoryOps.remove(companion.inventory(), GLOWSTONE, 1);
        if (taken.isEmpty() || taken.getFirst().isEmpty()) {
            return finish(TaskStatus.FAILED, "I don't have " + GLOWSTONE.label());
        }
        InteractionResult result = companion.hands().useOnBlock(anchor, taken.getFirst());
        BlockState after = level.getBlockState(anchor);
        int now = after.getBlock() instanceof RespawnAnchorBlock ? after.getValue(RespawnAnchorBlock.CHARGE) : -1;
        if (!result.consumesAction() || now <= charge) {
            return finish(TaskStatus.FAILED, "the respawn anchor at " + coords(anchor) + " refused glowstone");
        }
        String checkpoint = "";
        if (companion.ownerUuid() != null && RespawnAnchorBlock.canSetSpawn(level, anchor)) {
            c.setRespawnPoint(companion.ownerUuid(), new CompanionLifeData.RespawnPoint(level.dimension(), anchor));
            checkpoint = "; set as my respawn checkpoint";
        }
        return finish(
                TaskStatus.SUCCESS,
                "charged the respawn anchor at " + coords(anchor) + " to " + now + "/" + RespawnAnchorBlock.MAX_CHARGES
                        + checkpoint);
    }

    private static @Nullable BlockPos findAnchor(TaskContext c, ServerLevel level) {
        CompanionEntity companion = c.companion();
        BlockPos origin = companion.blockPosition();
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int dx = -SEARCH_RADIUS; dx <= SEARCH_RADIUS; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -SEARCH_RADIUS; dz <= SEARCH_RADIUS; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (!level.hasChunkAt(pos)) continue;
                    if (!(level.getBlockState(pos).getBlock() instanceof RespawnAnchorBlock)) continue;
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
        return anchor == null ? "charging a respawn anchor nearby" : "charging the respawn anchor at " + coords(anchor);
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
