package dev.friendai.features.acquisition.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.knowledge.search.EscortPolicy;
import dev.friendai.features.knowledge.travel.CaveTrail;
import dev.friendai.features.knowledge.travel.CaveTrail.RefusalReason;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.world.block.BreakAction;
import dev.friendai.world.block.MiningRefusal;
import dev.friendai.world.block.MiningToolView;
import dev.friendai.world.movement.MoveHelper;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/**
 * Leads the owner back out of a cave along the recorded shared descent, checks a bounded set of nearby openings, and
 * only as a last resort cuts a dry staircase through natural soil or stone. Every cut goes through {@link BreakAction}
 * so vanilla protection, tool speed, drops and fluid rules apply; player-built blocks, fluids, unsafe drops and a
 * missing tool refuse the whole staircase before a block moves. Per-tick work is bounded to one step or one block.
 */
public final class CaveExitTask implements Task {
    /** How many nearby columns are checked for an existing opening before cutting stairs. */
    private static final int OPENING_RADIUS = 3;

    private static final int MAX_OPENING_CHECKS = 49;

    private enum Phase {
        ROUTE,
        OPENING,
        STAIRS
    }

    private final MoveHelper mover = new MoveHelper(1.0, 2.0);
    private final EscortPolicy escort = new EscortPolicy(EscortPolicy.Config.DEFAULTS);
    private Phase phase = Phase.ROUTE;
    private List<CaveTrail.Cell> route = List.of();
    private int routeIndex;
    private BlockPos opening;
    private List<CaveTrail.Cell> steps = List.of();
    private int targetY;
    private int stepIndex;
    private int cutSlot;
    private BlockPos breakingPos;
    private BreakAction breaking;
    private String summary = "";
    private boolean failed;
    private boolean holdingOwner;
    private boolean finished;

    @Override
    public String type() {
        return "find_cave_exit";
    }

    @Override
    public void start(TaskContext c) {
        ServerLevel level = c.level();
        CompanionEntity companion = c.companion();
        BlockPos pos = companion.blockPosition();
        if (!level.hasChunkAt(pos)) {
            fail(RefusalReason.NO_TRAIL, "the ground under me is not loaded");
            return;
        }
        int surface = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, pos.getX(), pos.getZ());
        if (pos.getY() >= surface) {
            fail(RefusalReason.NOT_UNDERGROUND, "you are already above the surface here");
            return;
        }
        var trail = c.caveTrails().trail(companion);
        if (trail.isEmpty() || trail.get().nodes().isEmpty()) {
            fail(RefusalReason.NO_TRAIL, "I have no recorded shared descent to follow out");
            return;
        }
        List<CaveTrail.Cell> out = trail.get().routeOut(new CaveTrail.Cell(pos.getX(), pos.getY(), pos.getZ()));
        route = out.size() > 1 ? List.copyOf(out.subList(1, out.size())) : List.of();
        routeIndex = 0;
        phase = Phase.ROUTE;
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (failed) return TaskStatus.FAILED;
        if (finished) return TaskStatus.SUCCESS;
        if (ownerWaiting(c)) return TaskStatus.RUNNING;
        return switch (phase) {
            case ROUTE -> tickRoute(c);
            case OPENING -> tickOpening(c);
            case STAIRS -> tickStairs(c);
        };
    }

    private TaskStatus tickRoute(TaskContext c) {
        if (routeIndex >= route.size()) return afterRoute(c);
        CaveTrail.Cell waypoint = route.get(routeIndex);
        Vec3 target = new Vec3(waypoint.x() + 0.5, waypoint.y(), waypoint.z() + 0.5);
        switch (mover.tick(c, target)) {
            case ARRIVED -> {
                routeIndex++;
                return routeIndex >= route.size() ? afterRoute(c) : TaskStatus.RUNNING;
            }
            case STUCK -> {
                mover.stop(c);
                return afterRoute(c);
            }
            default -> {
                return TaskStatus.RUNNING;
            }
        }
    }

    /** After the recorded trail ends: use an existing opening if one is near, otherwise plan the staircase. */
    private TaskStatus afterRoute(TaskContext c) {
        CompanionEntity companion = c.companion();
        BlockPos pos = companion.blockPosition();
        if (c.level().canSeeSky(pos)) return succeed(c, "followed the cave trail back to the open air");
        BlockPos found = findOpening(c, pos);
        if (found != null) {
            opening = found;
            phase = Phase.OPENING;
            mover.reset(c);
            return TaskStatus.RUNNING;
        }
        if (!planStairs(c)) return TaskStatus.FAILED;
        phase = Phase.STAIRS;
        return TaskStatus.RUNNING;
    }

    private TaskStatus tickOpening(TaskContext c) {
        if (opening == null) return planOrFail(c);
        Vec3 target = new Vec3(opening.getX() + 0.5, opening.getY(), opening.getZ() + 0.5);
        switch (mover.tick(c, target)) {
            case ARRIVED -> {
                if (c.level().canSeeSky(c.companion().blockPosition())) {
                    return succeed(c, "walked out through a nearby cave opening");
                }
                mover.stop(c);
                return planOrFail(c);
            }
            case STUCK -> {
                mover.stop(c);
                return planOrFail(c);
            }
            default -> {
                return TaskStatus.RUNNING;
            }
        }
    }

    private TaskStatus planOrFail(TaskContext c) {
        if (!planStairs(c)) return TaskStatus.FAILED;
        phase = Phase.STAIRS;
        return TaskStatus.RUNNING;
    }

    private BlockPos findOpening(TaskContext c, BlockPos center) {
        ServerLevel level = c.level();
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        int checked = 0;
        for (int dx = -OPENING_RADIUS; dx <= OPENING_RADIUS; dx++) {
            for (int dz = -OPENING_RADIUS; dz <= OPENING_RADIUS; dz++) {
                if (checked++ >= MAX_OPENING_CHECKS) return best;
                BlockPos candidate = new BlockPos(center.getX() + dx, center.getY(), center.getZ() + dz);
                double distance = dx * dx + dz * dz;
                if (distance >= bestDistance || !level.hasChunkAt(candidate)) continue;
                if (!level.canSeeSky(candidate)) continue;
                if (!passable(level, candidate) || !passable(level, candidate.above())) continue;
                BlockPos below = candidate.below();
                if (!level.hasChunkAt(below)
                        || level.getBlockState(below)
                                .getCollisionShape(level, below)
                                .isEmpty()) continue;
                best = candidate;
                bestDistance = distance;
            }
        }
        return best;
    }

    /** Plans the whole staircase and verifies tool and protection rules before any block moves. */
    private boolean planStairs(TaskContext c) {
        ServerLevel level = c.level();
        BlockPos start = c.companion().blockPosition();
        int surface = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, start.getX(), start.getZ());
        if (surface <= start.getY()) {
            fail(RefusalReason.NOT_UNDERGROUND, "the surface is not above me here");
            return false;
        }
        targetY = surface;
        CaveTrail.BlockProbe probe = new CaveTrail.BlockProbe() {
            @Override
            public boolean naturalSolid(int x, int y, int z) {
                BlockPos pos = new BlockPos(x, y, z);
                return CaveExitTask.naturalSolid(c, pos);
            }

            @Override
            public boolean fluid(int x, int y, int z) {
                return !level.getFluidState(new BlockPos(x, y, z)).isEmpty();
            }

            @Override
            public boolean airOrPassable(int x, int y, int z) {
                BlockPos pos = new BlockPos(x, y, z);
                if (!level.hasChunkAt(pos)) return false;
                return passable(level, pos) || CaveExitTask.naturalSolid(c, pos);
            }

            @Override
            public boolean playerPlaced(int x, int y, int z) {
                return CaveExitTask.playerPlaced(c, new BlockPos(x, y, z));
            }
        };
        CaveTrail.StairResult result = CaveTrail.planStairs(
                probe, new CaveTrail.Cell(start.getX(), start.getY(), start.getZ()), surface, CaveTrail.MAX_STAIRS);
        if (result instanceof CaveTrail.StairRefused refused) {
            fail(refused.reason(), "a safe exit staircase was refused");
            return false;
        }
        List<CaveTrail.Cell> plan = ((CaveTrail.StairPlan) result).steps();
        for (CaveTrail.Cell cell : plan) {
            for (int dy = 0; dy <= 1; dy++) {
                BlockPos pos = new BlockPos(cell.x(), cell.y() + dy, cell.z());
                BlockState state = level.getBlockState(pos);
                if (state.isAir()
                        || state.canBeReplaced()
                        || state.getCollisionShape(level, pos).isEmpty()) continue;
                MiningRefusal refusal = MiningRefusal.check(c, pos, false);
                if (refusal != null) {
                    fail(RefusalReason.PLAYER_BUILT, "cutting the exit stairs was refused: " + refusal.describe());
                    return false;
                }
                if (state.requiresCorrectToolForDrops()
                        && MiningToolView.currentToolFor(c.companion(), state).isEmpty()) {
                    summary = "I don't carry a tool that harvests " + deviceName(state) + " for a safe exit staircase";
                    failed = true;
                    return false;
                }
            }
        }
        steps = plan;
        stepIndex = 0;
        cutSlot = 0;
        breaking = null;
        breakingPos = null;
        return true;
    }

    private TaskStatus tickStairs(TaskContext c) {
        if (stepIndex >= steps.size()) return finishStairs(c);
        CaveTrail.Cell step = steps.get(stepIndex);
        BlockPos pos = new BlockPos(step.x(), step.y() + cutSlot, step.z());
        if (breaking != null) {
            BreakAction.State state = breaking.tick(c, current -> !current.isAir());
            if (state == BreakAction.State.WORKING) return TaskStatus.RUNNING;
            breaking = null;
            if (state == BreakAction.State.BLOCKED) {
                MiningRefusal refusal = breakingRefusal(c);
                fail(
                        RefusalReason.PLAYER_BUILT,
                        refusal == null
                                ? "cutting the exit staircase was refused"
                                : "cutting the exit staircase was refused: " + refusal.describe());
                return TaskStatus.FAILED;
            }
            if (state == BreakAction.State.BROKEN) c.addBlockExhaustion();
        }
        if (!passable(c.level(), pos)) {
            if (breakingPos == null || !breakingPos.equals(pos)) {
                if (playerPlaced(c, pos)) {
                    fail(RefusalReason.PLAYER_BUILT, "a player-built block blocks the exit staircase");
                    return TaskStatus.FAILED;
                }
                if (!naturalSolid(c, pos)) {
                    fail(RefusalReason.NO_NATURAL_GROUND, "the staircase would cut a non-natural block");
                    return TaskStatus.FAILED;
                }
                if (!c.level().getFluidState(pos).isEmpty()) {
                    fail(RefusalReason.FLUID, "the staircase would cut into fluid");
                    return TaskStatus.FAILED;
                }
                breakingPos = pos.immutable();
                breaking = new BreakAction(pos);
            }
            return TaskStatus.RUNNING;
        }
        cutSlot++;
        breaking = null;
        breakingPos = null;
        if (cutSlot <= 1) return TaskStatus.RUNNING;
        // Both cut cells are open: step up onto this stair cell through the normal navigator.
        Vec3 target = new Vec3(step.x() + 0.5, step.y(), step.z() + 0.5);
        double horizontal =
                Math.hypot(c.companion().getX() - target.x, c.companion().getZ() - target.z);
        if (horizontal <= 1.2 && Math.abs(c.companion().getY() - step.y()) <= 1.2) {
            stepIndex++;
            cutSlot = 0;
            return TaskStatus.RUNNING;
        }
        switch (mover.tick(c, target)) {
            case ARRIVED -> {
                stepIndex++;
                cutSlot = 0;
                return TaskStatus.RUNNING;
            }
            case STUCK -> {
                mover.stop(c);
                fail(RefusalReason.TOO_FAR, "I can't climb the exit staircase");
                return TaskStatus.FAILED;
            }
            default -> {
                return TaskStatus.RUNNING;
            }
        }
    }

    private TaskStatus finishStairs(TaskContext c) {
        mover.stop(c);
        if (!c.level().canSeeSky(c.companion().blockPosition())) {
            fail(RefusalReason.NO_HEADROOM, "the staircase did not reach open sky");
            return TaskStatus.FAILED;
        }
        return succeed(c, "cut a safe staircase up to the surface at y=" + targetY);
    }

    private MiningRefusal breakingRefusal(TaskContext c) {
        return breakingPos == null ? null : MiningRefusal.check(c, breakingPos, false);
    }

    private static boolean passable(ServerLevel level, BlockPos pos) {
        if (!level.hasChunkAt(pos)) return false;
        BlockState state = level.getBlockState(pos);
        return state.isAir()
                || state.canBeReplaced()
                || state.getCollisionShape(level, pos).isEmpty();
    }

    private static boolean naturalSolid(TaskContext c, BlockPos pos) {
        ServerLevel level = c.level();
        if (!level.hasChunkAt(pos)) return false;
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || state.canBeReplaced() || !state.getFluidState().isEmpty()) return false;
        if (playerPlaced(c, pos)) return false;
        if (!state.isSolidRender()) return false;
        return isNaturalGround(state);
    }

    private static boolean playerPlaced(TaskContext c, BlockPos pos) {
        ServerLevel level = c.level();
        if (!level.hasChunkAt(pos)) return false;
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || state.canBeReplaced() || !state.getFluidState().isEmpty()) return false;
        if (c.companionPlaced(pos)) return true;
        if (PlaceGuard.insideAnyPlace(c, pos)) return true;
        return !isNaturalGround(state);
    }

    private static boolean isNaturalGround(BlockState state) {
        return state.is(BlockTags.BASE_STONE_OVERWORLD)
                || state.is(BlockTags.DIRT)
                || state.is(BlockTags.SAND)
                || state.is(Blocks.GRAVEL)
                || state.is(Blocks.CLAY)
                || state.is(Blocks.TUFF)
                || state.is(Blocks.NETHERRACK)
                || state.is(Blocks.BASALT)
                || state.is(Blocks.BLACKSTONE)
                || state.is(Blocks.END_STONE);
    }

    private static String deviceName(BlockState state) {
        var id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return id.getNamespace().equals("minecraft") ? id.getPath() : id.toString();
    }

    private boolean ownerWaiting(TaskContext c) {
        ServerPlayer owner = c.owner().orElse(null);
        if (owner == null) {
            holdingOwner = false;
            return false;
        }
        if (owner.level() != c.level()) {
            mover.stop(c);
            holdingOwner = true;
            summary = "waiting for you to come back to this dimension";
            return true;
        }
        double distance = c.companion().position().distanceTo(owner.position());
        EscortPolicy.Decision decision =
                escort.decide(new EscortPolicy.Input(true, false, true, distance, true, holdingOwner, 64, false));
        boolean wait = decision.action() == EscortPolicy.Action.WAIT;
        holdingOwner = wait;
        if (wait) {
            mover.stop(c);
            summary = decision.message();
        }
        return wait;
    }

    private TaskStatus succeed(TaskContext c, String reason) {
        movedStop(c);
        // The shared trail is consumed once the companion leads the owner back to open air.
        c.caveTrails().clear(c.companion());
        summary = reason;
        finished = true;
        return TaskStatus.SUCCESS;
    }

    private void movedStop(TaskContext c) {
        if (breaking != null) {
            breaking.stop(c);
            breaking = null;
        }
        mover.stop(c);
    }

    private void fail(RefusalReason reason, String detail) {
        failed = true;
        summary = detail + " (" + reason.name() + ")";
    }

    @Override
    public void stop(TaskContext c) {
        movedStop(c);
    }

    @Override
    public void onTerminal(TaskContext c) {
        movedStop(c);
    }

    @Override
    public String describe() {
        return "finding the way out of the cave";
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public int waitingTicks() {
        return holdingOwner ? 1 : -1;
    }
}
