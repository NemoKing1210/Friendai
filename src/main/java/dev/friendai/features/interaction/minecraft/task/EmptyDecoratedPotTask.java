package dev.friendai.features.interaction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.task.autonomy.ProtectionText;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.world.movement.Approach;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Empties a decorated pot the way a player does: walks up, checks protection and reach, breaks the pot through the
 * ordinary break path (the pot and any stored item drop together) and collects the drops.
 */
public final class EmptyDecoratedPotTask implements Task {
    private static final int SEARCH_RADIUS = 6;

    private final @Nullable BlockPos requested;
    private BlockPos pot;
    private Approach approach;
    private DropCollector collector;
    private boolean done;
    private TaskStatus status = TaskStatus.RUNNING;
    private String summary = "";

    public EmptyDecoratedPotTask(@Nullable BlockPos pot) {
        this.requested = pot == null ? null : pot.immutable();
    }

    @Override
    public boolean ownsDropCollection() {
        return true;
    }

    @Override
    public String type() {
        return "empty_decorated_pot";
    }

    @Override
    public void start(TaskContext c) {
        pot = requested;
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) return status;
        if (collector != null) {
            if (collector.tick(c) == DropCollector.State.COLLECTING) return TaskStatus.RUNNING;
            return finish(TaskStatus.SUCCESS, "emptied the decorated pot at " + coords(pot));
        }
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (pot == null) {
            pot = findPot(companion, level);
            if (pot == null) {
                return finish(TaskStatus.FAILED, "there is no decorated pot within " + SEARCH_RADIUS + " blocks");
            }
        }
        if (!level.hasChunkAt(pot)) {
            return finish(TaskStatus.FAILED, "the decorated pot at " + coords(pot) + " is not loaded");
        }
        if (!level.getBlockState(pot).is(Blocks.DECORATED_POT)) {
            return finish(TaskStatus.FAILED, "there is no decorated pot at " + coords(pot));
        }
        if (!companion.hands().canInteract(pot) || PlaceGuard.protects(c, pot)) {
            return finish(TaskStatus.FAILED, coords(pot) + " is " + ProtectionText.describe(c, pot));
        }
        if (approach == null) approach = new Approach(pot);
        switch (approach.tick(c)) {
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case UNREACHABLE -> {
                return finish(TaskStatus.FAILED, "can't reach the decorated pot at " + coords(pot));
            }
            case IN_REACH -> approach = null;
        }
        if (!level.getBlockState(pot).is(Blocks.DECORATED_POT)) {
            return finish(TaskStatus.SUCCESS, "decorated pot at " + coords(pot) + " is already empty");
        }
        if (!companion.hands().breakBlock(pot)) {
            return finish(TaskStatus.FAILED, "I couldn't break the decorated pot at " + coords(pot));
        }
        collector = new DropCollector(Vec3.atCenterOf(pot), 2);
        if (collector.tick(c) == DropCollector.State.COLLECTING) return TaskStatus.RUNNING;
        return finish(TaskStatus.SUCCESS, "emptied the decorated pot at " + coords(pot));
    }

    private static @Nullable BlockPos findPot(CompanionEntity companion, ServerLevel level) {
        BlockPos origin = companion.blockPosition();
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int dx = -SEARCH_RADIUS; dx <= SEARCH_RADIUS; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -SEARCH_RADIUS; dz <= SEARCH_RADIUS; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (!level.hasChunkAt(pos) || !level.getBlockState(pos).is(Blocks.DECORATED_POT)) continue;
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
        if (approach != null) approach.stop(c);
    }

    @Override
    public String describe() {
        return pot == null ? "emptying a decorated pot nearby" : "emptying the decorated pot at " + coords(pot);
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
