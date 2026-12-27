package dev.friendai.features.mining.minecraft.mining;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.mining.MiningBounds;
import dev.friendai.features.mining.MiningSafety;
import dev.friendai.foundation.spatial.Cell;
import dev.friendai.foundation.spatial.CellView;
import dev.friendai.foundation.spatial.CostModel;
import dev.friendai.foundation.spatial.PathStep;
import dev.friendai.foundation.spatial.PathingConfig;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.task.TaskContext;
import dev.friendai.world.block.MiningRefusal;
import dev.friendai.world.movement.Approach;
import dev.friendai.world.movement.LevelCellView;
import dev.friendai.world.movement.PathExecutionGuard;
import dev.friendai.world.movement.Sight;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Fresh, mining-scoped world checks for proposed excavation and movement. */
public final class ExcavationGuard implements PathExecutionGuard {

    private static final int[][] NEIGHBORS = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    private final MiningBounds bounds;
    private final Set<Pos> protectedSupports;
    private final boolean protectBuilds;
    private final boolean allowWaterMoves;

    public ExcavationGuard(MiningBounds bounds, Set<Pos> protectedSupports) {
        this(bounds, protectedSupports, false);
    }

    public ExcavationGuard(MiningBounds bounds, Set<Pos> protectedSupports, boolean protectBuilds) {
        this(bounds, protectedSupports, protectBuilds, false);
    }

    public ExcavationGuard(
            MiningBounds bounds, Set<Pos> protectedSupports, boolean protectBuilds, boolean allowWaterMoves) {
        this.bounds = bounds;
        this.protectedSupports = Set.copyOf(protectedSupports);
        this.protectBuilds = protectBuilds;
        this.allowWaterMoves = allowWaterMoves;
    }

    /** The target route may use wet stances while the companion still has breath to traverse them. */
    static boolean hasBreathForWater(CompanionEntity companion) {
        return companion.canBreatheUnderwater()
                || companion.hasEffect(MobEffects.WATER_BREATHING)
                || companion.getAirSupply() > 80;
    }

    @Override
    public boolean allowBreak(TaskContext context, PathStep step, Pos pos) {
        CompanionEntity companion = context.companion();
        BlockPos blockPos = minecraft(pos);
        if (!bounds.contains(pos)
                || protectedSupports.contains(pos)
                || supportsFootprint(companion, blockPos)
                || !context.level().hasChunkAt(blockPos)
                || !companion.hands().canInteract(blockPos)) {
            return false;
        }
        if (MiningRefusal.check(context, blockPos, false, protectBuilds) != null) return false;
        BlockState state = context.level().getBlockState(blockPos);
        if (state.isAir()
                || state.getDestroySpeed(context.level(), blockPos) < 0
                || unsafeExposure(context.level(), blockPos)) {
            return false;
        }
        return new LevelCellView(companion, context.pathingConfig(), CostModel.DEFAULTS, context.breakList())
                .at(pos)
                .breakable();
    }

    @Override
    public boolean allowMove(TaskContext context, PathStep step) {
        Pos from = step.from().pos();
        Pos to = step.to().pos();
        if (!bounds.contains(from) || !bounds.contains(to)) {
            return false;
        }
        if (protectBuilds) {
            for (Pos broken : step.breaks()) {
                if (MiningRefusal.buildRefusal(context, minecraft(broken)) != null) return false;
            }
        }
        CellView view = planningView(context, context.pathingConfig(), protectBuilds);
        PathStep alreadyExcavated = new PathStep(
                step.from(),
                step.to(),
                step.move(),
                java.util.List.of(),
                java.util.List.of(),
                step.cost(),
                step.headUnderwater());
        return MiningSafety.reversible(
                view, alreadyExcavated, allowWaterMoves && hasBreathForWater(context.companion()));
    }

    /** Safe for a single explicitly requested resource, even when pathing blacklists its block tag. */
    public boolean allowTarget(TaskContext context, BlockPos target) {
        return allowTarget(context, target, false);
    }

    /**
     * @param stepDown the target batch is a carved passage, so a cell one block forward and one block down is an
     *     intended step of it; see {@link MiningSafety#canBreak(CellView, dev.friendai.foundation.spatial.Node,
     *     Pos, Set, boolean)}.
     */
    public boolean allowTarget(TaskContext context, BlockPos target, boolean stepDown) {
        return allowTarget(context, target, stepDown, false);
    }

    /**
     * @param sealFluid the caller will plug sealable water or lava beside or above the target before the first break,
     *     so those cells do not refuse the target here; see
     *     {@link MiningSafety#canBreak(CellView, dev.friendai.foundation.spatial.Node, Pos, Set, boolean, boolean)}.
     */
    public boolean allowTarget(TaskContext context, BlockPos target, boolean stepDown, boolean sealFluid) {
        CompanionEntity companion = context.companion();
        ServerLevel level = context.level();
        Pos targetPos = plain(target);
        BlockState state = level.getBlockState(target);
        if (!bounds.contains(targetPos)
                || state.isAir()
                || state.getDestroySpeed(level, target) < 0
                || !level.hasChunkAt(target)
                || !companion.hands().canInteract(target)
                || supportsFootprint(companion, target)) {
            return false;
        }
        Vec3 eye = companion.getEyePosition();
        if (eye.distanceTo(Vec3.atCenterOf(target)) > Approach.REACH || !Sight.canSee(level, companion, target)) {
            return false;
        }
        if (state.requiresCorrectToolForDrops() && !hasCorrectTool(companion, state)) {
            return false;
        }
        if (protectBuilds && MiningRefusal.buildRefusal(context, target) != null) return false;
        CellView view = planningView(context, context.pathingConfig());
        var block = companion.blockPosition();
        var stance = new dev.friendai.foundation.spatial.Node(block.getX(), block.getY(), block.getZ());
        return MiningSafety.canBreak(view, stance, targetPos, protectedSupports, stepDown, sealFluid);
    }

    /** Localized explanation for a refused explicit target. */
    public UserMessage targetFailure(TaskContext context, BlockPos target) {
        return targetFailure(context, target, false);
    }

    /** The seal-aware explanation: a sealable fluid neighbour is not "the passage is unsafe". */
    public UserMessage targetFailure(TaskContext context, BlockPos target, boolean sealFluid) {
        CompanionEntity companion = context.companion();
        BlockState state = context.level().getBlockState(target);
        if (state.requiresCorrectToolForDrops() && !hasCorrectTool(companion, state)) {
            return UserMessage.of("friendai.mining.no_tool");
        }
        Pos pos = plain(target);
        if (!bounds.contains(pos) || supportsFootprint(companion, target) || protectedSupports.contains(pos)) {
            return UserMessage.of("friendai.mining.unsafe_support");
        }
        if (!sealFluid && unsafeExposure(context.level(), target)) {
            return UserMessage.of("friendai.mining.unsafe_passage");
        }
        return UserMessage.of("friendai.mining.unreachable");
    }

    /** A mining-specific fresh view that treats waterlogged cells as water without changing normal navigation. */
    public static CellView planningView(TaskContext context, PathingConfig config) {
        return planningView(context, config, false);
    }

    /** The same view with recorded builds marked unbreakable when resource gathering must route around them. */
    public static CellView planningView(TaskContext context, PathingConfig config, boolean protectBuilds) {
        CompanionEntity companion = context.companion();
        ServerLevel level = context.level();
        CellView terrain = new LevelCellView(companion, config, CostModel.DEFAULTS, context.breakList());
        return (x, y, z) -> {
            BlockPos pos = new BlockPos(x, y, z);
            Cell cell = terrain.at(x, y, z);
            if (!level.hasChunkAt(pos)) {
                return cell;
            }
            // A cell refused by the position-independent break rules (server protection, a protected place, a
            // recorded build, an unbreakable block or a missing tool) is a wall to the planner. The support-under-feet
            // check is relative to the companion's current stance, so a static planning view leaves it to execution.
            if (cell.breakable() && planningRefused(context, pos, protectBuilds)) {
                return new Cell(cell.kind(), -1, cell.falls(), cell.placeable(), cell.top(), cell.sensitive());
            }
            BlockState state = level.getBlockState(pos);
            if (state.getFluidState().is(FluidTags.WATER)) {
                return new Cell(Cell.Kind.WATER, cell.breakTicks(), false, cell.placeable(), 0.0);
            }
            return cell;
        };
    }

    private static boolean planningRefused(TaskContext context, BlockPos pos, boolean protectBuilds) {
        MiningRefusal refusal = MiningRefusal.check(context, pos, true, protectBuilds);
        return refusal != null && !(refusal instanceof MiningRefusal.OwnSupport);
    }

    /**
     * Whether opening {@code pos} lets something into it: water or lava from any side, or a falling block resting on
     * top of it. Sand and gravel only move straight down, so one beside or under the cell stays where it is; a planned
     * dig breaks the falling column above first, top-down, so by the time this cell is checked that column is gone.
     */
    private static boolean unsafeExposure(ServerLevel level, BlockPos pos) {
        for (int[] d : NEIGHBORS) {
            BlockPos neighbor = pos.offset(d[0], d[1], d[2]);
            if (!level.hasChunkAt(neighbor)) {
                return true;
            }
            BlockState state = level.getBlockState(neighbor);
            if (state.getFluidState().is(FluidTags.WATER)
                    || state.getFluidState().is(FluidTags.LAVA)) {
                return true;
            }
        }
        return level.getBlockState(pos.above()).getBlock() instanceof FallingBlock;
    }

    private static boolean supportsFootprint(CompanionEntity companion, BlockPos pos) {
        AABB box = companion.getBoundingBox();
        return Math.abs(box.minY - (pos.getY() + 1.0)) < 0.2
                && box.maxX > pos.getX()
                && box.minX < pos.getX() + 1.0
                && box.maxZ > pos.getZ()
                && box.minZ < pos.getZ() + 1.0;
    }

    private static boolean hasCorrectTool(CompanionEntity companion, BlockState state) {
        if (companion.getMainHandItem().isCorrectToolForDrops(state)) {
            return true;
        }
        SimpleContainer inventory = companion.inventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (inventory.getItem(i).isCorrectToolForDrops(state)) {
                return true;
            }
        }
        return false;
    }

    private static BlockPos minecraft(Pos pos) {
        return new BlockPos(pos.x(), pos.y(), pos.z());
    }

    private static Pos plain(BlockPos pos) {
        return new Pos(pos.getX(), pos.getY(), pos.getZ());
    }
}
