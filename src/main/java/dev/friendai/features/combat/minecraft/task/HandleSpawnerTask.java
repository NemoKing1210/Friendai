package dev.friendai.features.combat.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.construction.minecraft.task.LightAreaTask;
import dev.friendai.features.construction.minecraft.task.PlaceBlockTask;
import dev.friendai.features.mining.minecraft.task.MineBlockAtTask;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.task.autonomy.ProtectionText;
import dev.friendai.world.movement.Approach;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.Blocks;
import org.jetbrains.annotations.Nullable;

/**
 * Handles one ordinary monster spawner the way a player would: {@code disable} breaks it through the normal mining
 * path with protection, reach and drop checks; {@code light} places carried torches on dark floor cells around its
 * spawn volume and says truthfully that vanilla light alone does not disable a spawner.
 */
public final class HandleSpawnerTask implements Task {
    public enum Mode {
        LIGHT,
        DISABLE
    }

    private static final int SEARCH_RADIUS = 16;
    private static final int MAX_TORCHES = 8;

    private final Mode mode;
    private final @Nullable BlockPos requested;
    private BlockPos spawner;
    private Approach approach;
    private Task child;
    private final Set<BlockPos> skipped = new HashSet<>();
    private int torches;
    private boolean done;
    private TaskStatus status = TaskStatus.RUNNING;
    private String summary = "";

    public HandleSpawnerTask(Mode mode, @Nullable BlockPos spawner) {
        this.mode = mode;
        this.requested = spawner == null ? null : spawner.immutable();
    }

    @Override
    public String type() {
        return "handle_spawner";
    }

    @Override
    public void start(TaskContext c) {
        spawner = requested;
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) return status;
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (spawner == null) {
            spawner = findSpawner(companion, level);
            if (spawner == null) {
                return finish(TaskStatus.FAILED, "there is no monster spawner within " + SEARCH_RADIUS + " blocks");
            }
        }
        if (!level.hasChunkAt(spawner) || !level.getBlockState(spawner).is(Blocks.SPAWNER)) {
            return finish(
                    mode == Mode.DISABLE ? TaskStatus.SUCCESS : TaskStatus.FAILED,
                    mode == Mode.DISABLE
                            ? "the monster spawner is no longer there; it is disabled"
                            : "there is no monster spawner at " + coords(spawner));
        }
        if (!companion.hands().canInteract(spawner) || PlaceGuard.protects(c, spawner)) {
            return finish(TaskStatus.FAILED, coords(spawner) + " is " + ProtectionText.describe(c, spawner));
        }
        if (mode == Mode.DISABLE) return tickDisable(c, level);
        return tickLight(c, level, companion);
    }

    private TaskStatus tickDisable(TaskContext c, ServerLevel level) {
        if (child == null) {
            child = new MineBlockAtTask(spawner, false, 1, true);
            child.start(c);
        }
        TaskStatus state = child.tick(c);
        if (state == TaskStatus.RUNNING) return TaskStatus.RUNNING;
        child = null;
        if (state == TaskStatus.SUCCESS) {
            return finish(TaskStatus.SUCCESS, "disabled the monster spawner at " + coords(spawner));
        }
        return finish(
                TaskStatus.FAILED,
                "could not disable the monster spawner at " + coords(spawner) + ": " + lastSummary());
    }

    private TaskStatus tickLight(TaskContext c, ServerLevel level, CompanionEntity companion) {
        if (child != null) {
            TaskStatus state = child.tick(c);
            if (state == TaskStatus.RUNNING) return TaskStatus.RUNNING;
            if (state == TaskStatus.SUCCESS) torches++;
            child = null;
            if (torches >= MAX_TORCHES) return finishLight();
        }
        BlockPos next = nextDarkCell(c, level, companion);
        if (next == null) return finishLight();
        skipped.add(next);
        child = new PlaceBlockTask((BlockItem) Blocks.TORCH.asItem(), next);
        child.start(c);
        return TaskStatus.RUNNING;
    }

    private TaskStatus finishLight() {
        return finish(
                TaskStatus.SUCCESS,
                "placed " + torches + " torch" + (torches == 1 ? "" : "es") + " around the monster spawner at "
                        + coords(spawner)
                        + "; vanilla light alone does not disable a spawner, use disable to break it");
    }

    private @Nullable BlockPos nextDarkCell(TaskContext c, ServerLevel level, CompanionEntity companion) {
        for (int radius = 1; radius <= 3; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                    for (int dy = -1; dy <= 1; dy++) {
                        BlockPos pos = spawner.offset(dx, dy, dz);
                        if (skipped.contains(pos) || pos.equals(spawner)) continue;
                        if (!LevelCellCheck.isDarkTorchSite(level, pos)) continue;
                        if (!companion.hands().canInteract(pos) || PlaceGuard.protects(c, pos)) continue;
                        return pos;
                    }
                }
            }
        }
        return null;
    }

    /** Small indirection so the dark-cell rule stays exported by LightAreaTask. */
    private static final class LevelCellCheck {
        static boolean isDarkTorchSite(ServerLevel level, BlockPos pos) {
            return LightAreaTask.isDarkTorchSite(level, pos);
        }
    }

    private String lastSummary() {
        return child != null ? child.resultSummary() : "";
    }

    private static @Nullable BlockPos findSpawner(CompanionEntity companion, ServerLevel level) {
        BlockPos origin = companion.blockPosition();
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int dx = -SEARCH_RADIUS; dx <= SEARCH_RADIUS; dx++) {
            for (int dy = -4; dy <= 4; dy++) {
                for (int dz = -SEARCH_RADIUS; dz <= SEARCH_RADIUS; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (!level.hasChunkAt(pos) || !level.getBlockState(pos).is(Blocks.SPAWNER)) continue;
                    if (!companion.hands().canInteract(pos)) continue;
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
        if (child != null) child.stop(c);
        if (approach != null) approach.stop(c);
    }

    @Override
    public String describe() {
        return mode == Mode.DISABLE ? "disabling a monster spawner" : "lighting around a monster spawner";
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
