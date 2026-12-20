package dev.friendai.features.conversation.minecraft.music;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.targeting.Threats;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Sits the companion by a lit campfire and keeps the campfire music request alive. Any order or stop cancels the
 * task; danger, the owner leaving and the fire going out end it cleanly and stop the positional audio.
 */
public final class CampfireMusicTask implements Task {
    private static final int CAMPFIRE_RADIUS = 8;
    private static final int CHECK_TICKS = 10;
    private static final int DANGER_SCAN_TICKS = 20;
    private static final double OWNER_LEAVE_DISTANCE = 32.0;

    private final String request;
    private BlockPos campfire;
    private int ticks;
    private boolean started;
    private boolean released;
    private String summary = "";

    public CampfireMusicTask(String request) {
        this.request = request == null || request.isBlank()
                ? "another"
                : request.strip().toLowerCase(java.util.Locale.ROOT);
    }

    public String request() {
        return request;
    }

    @Override
    public String type() {
        return "campfire_music";
    }

    @Override
    public boolean matches(String name) {
        return type().equals(name) || "sit".equals(name);
    }

    @Override
    public void start(TaskContext c) {
        c.companion().getNavigation().stop();
        c.companion().body().setSitting(true);
        ticks = 0;
        released = false;
        campfire = nearestLitCampfire(c.level(), c.companion().blockPosition());
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        ticks++;
        if (!companion.body().sitting()) {
            return finish(c, TaskStatus.SUCCESS, "stood up");
        }
        if (!started) {
            started = true;
            if (campfire == null) {
                return finish(c, TaskStatus.FAILED, "there is no lit campfire nearby");
            }
            ServerRuntime runtime = runtime(level);
            if (runtime == null) {
                return finish(c, TaskStatus.FAILED, "campfire music is unavailable");
            }
            Optional<CampfireMusicService.Result> result =
                    runtime.campfireMusic().play(companion, request);
            if (result.isEmpty()) {
                return finish(c, TaskStatus.FAILED, "no campfire music track is available for that request");
            }
            summary = result.get().vanilla()
                    ? "listening to vanilla music"
                    : "playing " + result.get().track().title();
        }
        if (ticks % CHECK_TICKS == 0) {
            if (!isLit(level, campfire)) {
                return finish(c, TaskStatus.FAILED, "the campfire went out");
            }
            Optional<ServerPlayer> owner = companion.owner();
            if (owner.isEmpty()
                    || owner.get().level() != level
                    || owner.get().distanceToSqr(companion) > OWNER_LEAVE_DISTANCE * OWNER_LEAVE_DISTANCE) {
                return finish(c, TaskStatus.FAILED, "the owner left the campfire");
            }
            if (companion.isOnFire()
                    || companion.hurtTime > 0
                    || companion.getHealth() <= companion.getMaxHealth() * 0.5f
                    || companion.getTarget() != null) {
                return finish(c, TaskStatus.FAILED, "danger near the campfire");
            }
        }
        if (ticks % DANGER_SCAN_TICKS == 0
                && !Threats.dangersNear(level, companion.position(), 12, companion)
                        .isEmpty()) {
            return finish(c, TaskStatus.FAILED, "danger near the campfire");
        }
        return TaskStatus.RUNNING;
    }

    private TaskStatus finish(TaskContext c, TaskStatus status, String reason) {
        summary = reason;
        release(c);
        return status;
    }

    private void release(TaskContext c) {
        if (released) return;
        released = true;
        CompanionEntity companion = c.companion();
        companion.body().setSitting(false);
        ServerRuntime runtime = runtime(c.level());
        if (runtime != null) runtime.campfireMusic().stop(companion);
    }

    @Override
    public void onTerminal(TaskContext c) {
        release(c);
    }

    @Override
    public void stop(TaskContext c) {
        release(c);
    }

    @Override
    public String describe() {
        return "sitting by a campfire with music";
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public boolean hasTimeout() {
        return false;
    }

    private static ServerRuntime runtime(ServerLevel level) {
        return level == null || level.getServer() == null
                ? null
                : ServerRuntimeRegistry.find(level.getServer()).orElse(null);
    }

    private static BlockPos nearestLitCampfire(ServerLevel level, BlockPos origin) {
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.betweenClosed(
                origin.offset(-CAMPFIRE_RADIUS, -2, -CAMPFIRE_RADIUS),
                origin.offset(CAMPFIRE_RADIUS, 2, CAMPFIRE_RADIUS))) {
            if (!isLit(level, pos)) continue;
            double distance = pos.distSqr(origin);
            if (distance < bestDistance) {
                best = pos.immutable();
                bestDistance = distance;
            }
        }
        return best;
    }

    private static boolean isLit(ServerLevel level, BlockPos pos) {
        if (pos == null || !level.isLoaded(pos)) return false;
        BlockState state = level.getBlockState(pos);
        return state.is(BlockTags.CAMPFIRES)
                && state.hasProperty(CampfireBlock.LIT)
                && state.getValue(CampfireBlock.LIT);
    }
}
