package dev.friendai.world.movement;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.foundation.movement.ArrivalPolicy;
import dev.friendai.foundation.movement.PathSteering;
import dev.friendai.foundation.movement.StepProgress;
import dev.friendai.foundation.spatial.BlockList;
import dev.friendai.foundation.spatial.BodyClearance;
import dev.friendai.foundation.spatial.Cell;
import dev.friendai.foundation.spatial.CellView;
import dev.friendai.foundation.spatial.CostModel;
import dev.friendai.foundation.spatial.LeapPhysics;
import dev.friendai.foundation.spatial.Move;
import dev.friendai.foundation.spatial.MoveGenerator;
import dev.friendai.foundation.spatial.Node;
import dev.friendai.foundation.spatial.Path;
import dev.friendai.foundation.spatial.PathStep;
import dev.friendai.foundation.spatial.PathingConfig;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.foundation.spatial.Standable;
import dev.friendai.task.TaskContext;
import dev.friendai.task.inventory.DropSettle;
import dev.friendai.world.block.BreakAction;
import dev.friendai.world.block.MiningRefusal;
import dev.friendai.world.placement.PlacementLedger;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.jetbrains.annotations.Nullable;

/**
 * Walks one planned route step by step: re-checks the world, digs the cells the plan wanted gone, places the blocks
 * the plan wanted filled, then moves the companion into the next node.
 *
 * <p>Every step is checked against the world as it is now, not as the search saw it: a search runs on a snapshot and
 * several ticks may pass before its route starts. A step that no longer holds fails, and the caller searches again.
 */
public final class PathExecutor {
    public enum State {
        RUNNING,
        DONE,
        FAILED
    }

    /** The observed cause of a failed step, with its planned edge and any specific live cell that refused it. */
    public record Failure(
            String reason,
            int stepIndex,
            @Nullable PathStep step,
            @Nullable Pos cell,
            String detail) {}

    /** How many ticks a placement may take before the step is given up. */
    private static final int PLACE_TIMEOUT = 40;
    /** How many ticks the companion may take to rise one block after the jump of a pillar. */
    private static final int JUMP_TIMEOUT = 20;
    /** How long a step waits for a companion standing in its target cell before it fails and the route is replanned. */
    private static final int BLOCK_WAIT_LIMIT = 80;

    private static final double MOVE_SPEED = 1.0;
    /** Blocks per tick while swimming; set directly, because a mob's own water acceleration is very slow. */
    private static final double SWIM_SPEED = 0.14;

    private static final double DIVE_SPEED = 0.15;
    private static final double RISE_SPEED = 0.2;
    private static final int STUCK_WINDOW = 10;
    private static final double STUCK_PROGRESS = 0.15;
    private static final double FEET_TOLERANCE = 0.4;
    private static final double LOOSE_TOLERANCE = 0.7;
    /** A pillar's jump stays inside its clear cell, even when the previous walk ended near an overhang. */
    private static final double PILLAR_CENTER = 0.1;
    /** The lift a pillar checks its own column for: one block up and the body's own height above that. */
    private static final double PILLAR_CLEAR_RISE = 1.0;

    /**
     * How far into the source cell a gap jump waits before it leaves the ground, in blocks from the cell centre. The
     * leap is shortest from the cell's own edge, so jumping there costs the least flight.
     */
    private static final double GAP_RUN_UP = LeapPhysics.TAKE_OFF_OFFSET;
    /** How far off the leap's line the body may be and still take off. */
    private static final double GAP_LINE_TOLERANCE = 0.3;
    /** How far into the source cell the body is at the edge, where it must jump whatever its alignment. */
    private static final double GAP_EDGE = 0.5;
    /** How many ticks an off-line body may still correct its approach before the leap commits anyway. */
    private static final int GAP_ALIGN_WAIT = 4;

    /** How many blocks before a leap the sprint starts, so the run-up looks like one without running a whole leg. */
    private static final double RUN_UP_DISTANCE = 3.0;
    /** The lift of a stall-recovery jump, enough to clear a one-block lip. */
    private static final double NUDGE_RISE = 0.6;

    private record FeetTarget(double y, double tolerance) {}
    /** How close a drop must be to be picked up at the feet after a dug cell; a bridge material block is one. */
    private static final double PICKUP_RADIUS = 1.5;
    /** How long the companion picks up after a break: the vanilla pickup delay plus a few ticks to walk onto it. */
    private static final int PICKUP_TICKS = 15;

    private enum Phase {
        CHECK,
        BREAK,
        PLACE,
        MOVE
    }

    private final Path path;
    private final MaterialPicker materials;
    private final PathingConfig config;
    private final BlockList breakList;
    private final PathExecutionGuard guard;
    /** Generic resource gathering refuses incidental breaks of recorded player or companion builds. */
    private final boolean protectBuilds;
    /** Where blocks this route places are remembered for cleanup, or null when the caller does not want them. */
    private final PlacementLedger ledger;
    /** Horizontal length left from each step's start, so the pace decision is O(1) per tick. */
    private final double[] remaining;
    /** A live world view for the per-tick standability test: it re-reads every cell it is asked about. */
    private CellView liveView;

    private int index = -1;
    private @Nullable Failure failure;
    private Phase phase = Phase.CHECK;
    private final List<Pos> breaks = new ArrayList<>();
    private final List<Pos> places = new ArrayList<>();
    private BreakAction action;
    private boolean jumped;
    private boolean doorOpened;
    /** The lower/first closed door or gate this step opened, for the close-behind controller. */
    private @Nullable BlockPos openedDoorAt;
    /** Whether the live lava bridge step was checked against the policy before its first placement. */
    private boolean lavaBridgeChecked;
    /** Whether this route turned sprinting on for a run-up, so it can hand the pace back when the leap is over. */
    private boolean runUpSprint;

    private int stepTicks;
    private int placeTicks;
    private int jumpTicks;
    /** The companion standing in the next cell, while this step waits for it to move. */
    private CompanionEntity waitingFor;

    private int blockedTicks;
    /** Clears living bodies touching the cell the next placed block will fill. */
    private PlacementClearance clearance;
    /** Whether the placement cell is currently being cleared, so the step timeout must not run. */
    private boolean clearingPlacement;
    /** The cell whose placement a body blocked persistently, for the navigator to avoid on the next route. */
    private @Nullable Pos obstructedPlacement;

    private @Nullable Pos obstructedStepTo;
    /** Retargeting suspended uncommitted terrain edits while the old walking route may still carry momentum. */
    private boolean terrainEditsPaused;
    /** The drop of a just-broken cell, taken at the feet once the vanilla pickup delay has run out. */
    private DropSettle settle;
    /** Ticks between two pickup scans; the delay is ten ticks, so every other tick is enough and halves the scans. */
    private int settlePhase;

    /** Horizontal velocity the airborne body is held to during a leap, or zero outside one. */
    private double leapVx;

    private double leapVz;
    /** Ticks the current leap has been under way; the body counts as landed only after the first. */
    private int leapTicks;

    private boolean leaping;
    /** Ticks an off-line leap approach has been held while the body corrects; bounded by {@link #GAP_ALIGN_WAIT}. */
    private int gapAlignTicks;

    private double stepStartY;
    private int lowestY;
    private StepProgress progress;
    private int brokenBlocks;

    public PathExecutor(Path path, MaterialPicker materials, PathingConfig config) {
        this(path, materials, config, PathExecutionGuard.DEFAULT);
    }

    public PathExecutor(Path path, MaterialPicker materials, PathingConfig config, PathExecutionGuard guard) {
        this(path, materials, config, guard, null);
    }

    /**
     * @param ledger records every block this route places, so the caller can take a pillar or bridge down after the
     *     job; null for routes whose placements are meant to stay, like a build.
     */
    public PathExecutor(
            Path path,
            MaterialPicker materials,
            PathingConfig config,
            PathExecutionGuard guard,
            PlacementLedger ledger) {
        this(path, materials, config, guard, ledger, BlockList.parse(config.breakBlacklist(), ignored -> {}));
    }

    public PathExecutor(
            Path path,
            MaterialPicker materials,
            PathingConfig config,
            PathExecutionGuard guard,
            PlacementLedger ledger,
            BlockList breakList) {
        this(path, materials, config, guard, ledger, breakList, false);
    }

    public PathExecutor(
            Path path,
            MaterialPicker materials,
            PathingConfig config,
            PathExecutionGuard guard,
            PlacementLedger ledger,
            BlockList breakList,
            boolean protectBuilds) {
        this.path = path;
        this.materials = materials;
        this.config = config;
        this.guard = guard;
        this.ledger = ledger;
        this.breakList = breakList;
        this.protectBuilds = protectBuilds;
        this.remaining = new double[path.steps().size() + 1];
        for (int i = path.steps().size() - 1; i >= 0; i--) {
            PathStep step = path.steps().get(i);
            double dx = step.to().x() - step.from().x();
            double dz = step.to().z() - step.from().z();
            this.remaining[i] = this.remaining[i + 1] + Math.hypot(dx, dz);
        }
    }

    /** How many steps are finished; the step being worked on starts at this index. */
    public int stepIndex() {
        return Math.max(0, index);
    }

    /** The terminal failure, or null until the route fails. */
    public @Nullable Failure failure() {
        return failure;
    }

    /** Number of blocks this executor actually destroyed; vanished blocks do not count. */
    public int brokenBlocks() {
        return brokenBlocks;
    }

    /** Suspends or resumes uncommitted breaks and placements without discarding the walking route. */
    public void pauseTerrainEdits(boolean paused) {
        this.terrainEditsPaused = paused;
    }

    /** The cell whose placement was persistently blocked by a body on the last failed step, or null. */
    public @Nullable Pos obstructedPlacement() {
        return obstructedPlacement;
    }

    /** The destination cell of the failed placement step, so a search can avoid that column too. */
    public @Nullable Pos obstructedStepTo() {
        return obstructedStepTo;
    }

    /** Horizontal blocks left on the route from the body, for the pace decision. */
    public double remainingDistance(CompanionEntity companion) {
        if (remaining.length <= 1) {
            return 0.0;
        }
        if (index < 0) {
            return remaining[0];
        }
        if (index >= path.steps().size()) {
            return 0.0;
        }
        PathStep step = path.steps().get(index);
        double stepX = step.to().x() - step.from().x();
        double stepZ = step.to().z() - step.from().z();
        double length = Math.hypot(stepX, stepZ);
        if (length < 1.0e-6) {
            return remaining[index];
        }
        double dx = companion.getX() - (step.from().x() + 0.5);
        double dz = companion.getZ() - (step.from().z() + 0.5);
        double done = Math.max(0.0, Math.min(length, (dx * stepX + dz * stepZ) / length));
        return remaining[index + 1] + (length - done);
    }

    public State tick(TaskContext c) {
        if (failure != null) return State.FAILED;
        CompanionEntity companion = c.companion();
        companion.setPathing(true);
        if (settle != null && (settlePhase++ & 1) == 0 && settle.tick(c)) {
            settle = null;
        }
        if (index < 0) {
            if (path.steps().isEmpty()) {
                return State.DONE;
            }
            begin(c, 0);
        }
        if (index >= path.steps().size()) {
            return State.DONE;
        }
        PathStep step = path.steps().get(index);
        if (waitingFor != null) {
            if (waitingStill(c, companion, step, waitingFor)) {
                if (++blockedTicks > BLOCK_WAIT_LIMIT) {
                    return fail(c, "occupant-wait-timeout", step.to().pos(), "");
                }
                holdStill(companion);
                return State.RUNNING;
            }
            // The cell cleared (or the blocker went away): resume the step with a fresh progress window.
            waitingFor = null;
            blockedTicks = 0;
            progress.reset(companion.getX(), companion.getY(), companion.getZ());
        }
        if (clearingPlacement) {
            // The placement cell is being cleared; PlacementClearance bounds that wait on its own.
        } else if (++stepTicks > (int) (step.cost() * 3) + 40) {
            if (phase == Phase.MOVE && closedDoorAhead(c, step)) {
                return fail(c, "closed-door-timeout", step.to().pos(), "");
            }
            return fail(c, "step-timeout", null, phase.name());
        }
        if (companion.getY() < lowestY - 1.0) {
            return fail(c, "fell-below-step");
        }
        if (terrainEditsPaused) {
            if (action != null) {
                action.stop(c);
                action = null;
            }
            if (phase == Phase.BREAK || phase == Phase.PLACE) {
                // The old route is obsolete while its replacement search runs: keep safe walking momentum, but no
                // new stale block edits until the new route justifies them.
                return State.RUNNING;
            }
        }
        return switch (phase) {
            case CHECK -> {
                State checked = check(c);
                if (checked == State.RUNNING && phase == Phase.MOVE && step.move() == Move.WALK) {
                    yield move(c, step);
                }
                yield checked;
            }
            case BREAK -> breakCell(c);
            case PLACE -> place(c, step);
            case MOVE -> move(c, step);
        };
    }

    /** Stops navigation and clears the crack overlay; safe to call at any time. */
    public void stop(TaskContext c) {
        if (openedDoorAt != null) {
            // A route that stops after opening a door schedules the same bounded close check: occupancy still waits.
            c.companion().routePassedDoor(openedDoorAt);
            openedDoorAt = null;
        }
        if (action != null) {
            action.stop(c);
            action = null;
        }
        settle = null;
        waitingFor = null;
        blockedTicks = 0;
        clearingPlacement = false;
        if (clearance != null) {
            clearance.reset();
        }
        releaseRunUp(c.companion());
        c.companion().getNavigation().stop();
        c.companion().setPathing(false);
        c.companion().body().setCrawling(false);
    }

    private void begin(TaskContext c, int next) {
        index = next;
        PathStep step = path.steps().get(next);
        if (step.move() == Move.DIG_DESCEND && !step.breaks().isEmpty()) {
            // Until the tread is removed, the previous walk's momentum can put the body over its own next break.
            holdStill(c.companion());
        }
        if (runUpSprint && !runsUpFrom(next)) {
            // The leap is behind us; whoever owns the pace decides again from the next tick.
            releaseRunUp(c.companion());
        }
        breaks.clear();
        breaks.addAll(step.breaks());
        places.clear();
        places.addAll(step.places());
        action = null;
        waitingFor = null;
        blockedTicks = 0;
        clearingPlacement = false;
        obstructedPlacement = null;
        obstructedStepTo = null;
        if (clearance != null) {
            clearance.reset();
        }
        jumped = false;
        leaping = false;
        gapAlignTicks = 0;
        doorOpened = false;
        openedDoorAt = null;
        lavaBridgeChecked = false;
        stepTicks = 0;
        placeTicks = 0;
        jumpTicks = 0;
        stepStartY = c.companion().getY();
        lowestY = Math.min(step.from().y(), step.to().y());
        progress = new StepProgress(step.from(), step.to(), STUCK_WINDOW, STUCK_PROGRESS);
        progress.reset(c.companion().getX(), c.companion().getY(), c.companion().getZ());
        phase = Phase.CHECK;
    }

    private State check(TaskContext c) {
        // A step check reads its own breaks and places and the cells around them: a handful, not a search's cache.
        LevelCellView view = new LevelCellView(c.companion(), config, CostModel.DEFAULTS, breakList, 32);
        liveView = LevelCellView.liveTerrain(c.companion());
        for (int i = breaks.size() - 1; i >= 0; i--) {
            Pos pos = breaks.get(i);
            BlockState state = stateAt(c, pos);
            if (state.isAir()) {
                breaks.remove(i);
            } else if (!view.at(pos).breakable()) {
                MiningRefusal refusal =
                        MiningRefusal.check(c, new BlockPos(pos.x(), pos.y(), pos.z()), false, protectBuilds);
                return fail(
                        c,
                        "break-cell-unavailable",
                        pos,
                        refusal == null ? view.at(pos).kind().name() : refusal.cause());
            }
        }
        for (int i = places.size() - 1; i >= 0; i--) {
            Pos pos = places.get(i);
            BlockPos blockPos = new BlockPos(pos.x(), pos.y(), pos.z());
            if (!stateAt(c, pos).canBeReplaced()) {
                places.remove(i);
            } else if (!view.at(pos).placeable()) {
                return fail(
                        c,
                        "placement-cell-unavailable",
                        pos,
                        view.at(pos).kind().name());
            } else if (!c.companion().hands().canInteract(blockPos)) {
                return fail(c, "placement-protected", pos, "");
            }
        }
        if (!breaks.isEmpty()) {
            phase = Phase.BREAK;
        } else if (!places.isEmpty()) {
            phase = Phase.PLACE;
        } else {
            phase = Phase.MOVE;
        }
        return State.RUNNING;
    }

    private State breakCell(TaskContext c) {
        if (terrainEditsPaused) {
            if (action != null) {
                action.stop(c);
                action = null;
            }
            return State.RUNNING;
        }
        Pos pos = breaks.get(0);
        PathStep step = path.steps().get(index);
        if (!guard.allowBreak(c, step, pos)) {
            if (action != null) {
                action.stop(c);
            }
            return fail(c, "path-break-vetoed", pos, "");
        }
        if (action == null) {
            action = new BreakAction(new BlockPos(pos.x(), pos.y(), pos.z()), false, protectBuilds);
        }
        return switch (action.tick(c, state -> !state.isAir())) {
            case WORKING -> State.RUNNING;
            case BROKEN -> {
                brokenBlocks++;
                action = null;
                breaks.remove(0);
                settle = new DropSettle(PICKUP_TICKS, PICKUP_RADIUS, null);
                settlePhase = 0;
                phase = breaks.isEmpty() ? (places.isEmpty() ? Phase.MOVE : Phase.PLACE) : Phase.BREAK;
                yield State.RUNNING;
            }
            case GONE -> {
                action = null;
                breaks.remove(0);
                phase = breaks.isEmpty() ? (places.isEmpty() ? Phase.MOVE : Phase.PLACE) : Phase.BREAK;
                yield State.RUNNING;
            }
            case BLOCKED -> {
                MiningRefusal refusal = action.refusal();
                yield fail(c, "break-refused", pos, refusal == null ? "" : refusal.cause());
            }
        };
    }

    private State place(TaskContext c, PathStep step) {
        if (terrainEditsPaused) return State.RUNNING;
        CompanionEntity companion = c.companion();
        if (placeTicks > PLACE_TIMEOUT) {
            return fail(c, "placement-timeout", places.getFirst(), "");
        }
        if (step.move() == Move.LAVA_BRIDGE && !lavaBridgeChecked) {
            Optional<String> refusal = companion.verifyLavaBridge(step, false, materials);
            if (refusal.isPresent()) {
                c.debug("lava_bridge refused: " + refusal.get());
                return fail(c, "lava-bridge-refused", step.to().pos(), refusal.get());
            }
            lavaBridgeChecked = true;
        }
        Pos place = places.get(0);
        BlockPos target = new BlockPos(place.x(), place.y(), place.z());
        boolean pillarAirborne = step.move() == Move.PILLAR && jumped;
        PlacementClearance.State clear = clearance(companion).tick(c.level(), target);
        if (clear != PlacementClearance.State.CLEAR) {
            if (clear == PlacementClearance.State.BLOCKED || pillarAirborne) {
                obstructedPlacement = place;
                obstructedStepTo =
                        new Pos(step.to().x(), step.to().y(), step.to().z());
                return fail(c, "placement-obstructed", place, clear.name());
            }
            // Hold the body still on the ground until another companion steps aside or a mob is pushed clear.
            clearingPlacement = true;
            if (companion.onGround()) {
                holdStill(companion);
            }
            return State.RUNNING;
        }
        clearingPlacement = false;
        if (placeTicks++ > PLACE_TIMEOUT) {
            return fail(c, "placement-timeout", place, "");
        }
        if (step.move() == Move.PILLAR && !jumped) {
            if (!centerForPillar(companion, step)) {
                return State.RUNNING;
            }
            // The companion must be above the cell it fills: jump first, place once it has risen a block.
            if (jumpTicks++ > JUMP_TIMEOUT) {
                return fail(c, "pillar-jump-timeout", place, "");
            }
            if (companion.getY() < stepStartY + 1.0) {
                if (companion.onGround()) {
                    companion.getJumpControl().jump();
                }
                return State.RUNNING;
            }
            jumped = true;
        }
        Optional<ItemStack> taken = materials.takeCheapest(companion.inventory());
        if (taken.isEmpty()) {
            return fail(c, "placement-material-unavailable", place, "");
        }
        Pos against;
        Direction face;
        if (step.move() == Move.BRIDGE) {
            against = step.from().support();
            face = faceBetween(against, place);
        } else if (step.move() == Move.LAVA_BRIDGE) {
            against = bridgeAgainst(c, step, place);
            face = faceBetween(against, place);
        } else {
            against = new Pos(place.x(), place.y() - 1, place.z());
            face = Direction.UP;
        }
        // Route supports are temporary navigation ground: the route ledger owns their cleanup, and they never
        // belong in the owner's permanent placed-block ledger.
        InteractionResult result = companion
                .hands()
                .placeTransient(taken.get(), new BlockPos(against.x(), against.y(), against.z()), face);
        if (stateAt(c, place).canBeReplaced()) {
            // Vanilla refused the placement (a protection rule, an occupied cell, a shape that does not fit). The
            // stack went back to the inventory with the fake player's remainder, so this step costs time, not
            // material, and the search re-plans around whatever is in the way.
            return fail(c, "placement-refused", place, "");
        }
        if (ledger != null && result.consumesAction()) {
            // Record only what this route made: a cell someone else filled is not this route's to take down.
            ledger.record(new BlockPos(place.x(), place.y(), place.z()), taken.get());
        }
        places.remove(0);
        if (places.isEmpty()) {
            phase = Phase.MOVE;
        }
        return State.RUNNING;
    }

    private PlacementClearance clearance(CompanionEntity companion) {
        if (clearance == null) {
            clearance = new PlacementClearance(companion);
        }
        return clearance;
    }

    /** Walk into the source cell before rising: a neighbouring ceiling may overlap an off-centre body. */
    private static boolean centerForPillar(CompanionEntity companion, PathStep step) {
        double x = step.from().x() + 0.5;
        double z = step.from().z() + 0.5;
        if (Math.abs(companion.getX() - x) > PILLAR_CENTER || Math.abs(companion.getZ() - z) > PILLAR_CENTER) {
            companion.getMoveControl().setWantedPosition(x, companion.getY(), z, MOVE_SPEED * 0.5);
            return false;
        }
        holdPillar(companion);
        return true;
    }

    /** A pillar has no horizontal leg; old movement input and momentum must not carry it under the next ceiling. */
    private static void holdPillar(CompanionEntity companion) {
        holdStill(companion);
    }

    /** Stops horizontal drive without removing vertical momentum. */
    private static void holdStill(CompanionEntity companion) {
        companion.getMoveControl().setWait();
        companion.setZza(0.0f);
        companion.setXxa(0.0f);
        companion.setDeltaMovement(0.0, companion.getDeltaMovement().y, 0.0);
    }

    private static boolean waitingStill(TaskContext c, CompanionEntity self, PathStep step, CompanionEntity blocker) {
        return blocker.level() == c.level() && PassageYield.blocksCell(blocker, step.to());
    }

    /** Whether a crawl starts upright into a dry passage rather than continuing in water or an already low body. */
    private static boolean dryEntry(CompanionEntity companion, PathStep step) {
        ServerLevel level = (ServerLevel) companion.level();
        BlockPos foot =
                new BlockPos(step.from().x(), step.from().y(), step.from().z());
        BlockPos head = foot.above();
        if (!level.getFluidState(foot).isEmpty()
                || !level.getFluidState(head).isEmpty()
                || !level.getFluidState(new BlockPos(
                                step.to().x(), step.to().y(), step.to().z()))
                        .isEmpty()) {
            return false;
        }
        return true;
    }

    /**
     * Lowers the body into a dry passage the way a player does: a correctly placed top-half trapdoor over the entry
     * is closed through the ordinary interaction path, and the resulting low hatch pose must be in effect before the
     * companion advances. A missing, misplaced or protected hatch refuses the crawl so the route can detour or wait.
     */
    private static boolean closeTrapdoorOver(TaskContext c, PathStep step) {
        CompanionEntity companion = c.companion();
        BlockPos feet = companion.blockPosition();
        BlockPos entry = new BlockPos(step.to().x(), step.to().y(), step.to().z());
        for (BlockPos hatch : java.util.List.of(feet.above(), entry.above())) {
            BlockState state = c.level().getBlockState(hatch);
            if (!state.is(BlockTags.TRAPDOORS)
                    || !state.hasProperty(BlockStateProperties.OPEN)
                    || !state.hasProperty(BlockStateProperties.HALF)) {
                continue;
            }
            if (state.getValue(BlockStateProperties.HALF)
                    != net.minecraft.world.level.block.state.properties.Half.TOP) {
                continue;
            }
            if (!state.getValue(BlockStateProperties.OPEN)) continue;
            if (!companion.hands().canInteract(hatch) || dev.friendai.task.autonomy.PlaceGuard.protects(c, hatch)) {
                continue;
            }
            companion.hands().use(hatch);
            BlockState closed = c.level().getBlockState(hatch);
            if (!closed.is(BlockTags.TRAPDOORS)
                    || !closed.hasProperty(BlockStateProperties.OPEN)
                    || closed.getValue(BlockStateProperties.OPEN)
                    || !closed.hasProperty(BlockStateProperties.HALF)
                    || closed.getValue(BlockStateProperties.HALF)
                            != net.minecraft.world.level.block.state.properties.Half.TOP) {
                continue;
            }
            // The lowered hatch is what forces the low pose; assert it took effect before the first crawl step.
            companion.body().setCrawling(true);
            return companion.body().crawling() && companion.getPose() == net.minecraft.world.entity.Pose.SWIMMING;
        }
        return false;
    }

    /**
     * Whether the step enters a shut wooden door or gate at its feet or head. The search offers every step kind into
     * such a cell — a walk, a diagonal, a leap or a dug rise — so the door is opened for any of them, not only for a
     * step the planner happened to label as one.
     */
    private static boolean closedDoorAhead(TaskContext c, PathStep step) {
        BlockPos foot = new BlockPos(step.to().x(), step.to().y(), step.to().z());
        return LevelCellView.isClosedDoor(c.level().getBlockState(foot))
                || LevelCellView.isClosedDoor(c.level().getBlockState(foot.above()));
    }

    private State move(TaskContext c, PathStep step) {
        CompanionEntity companion = c.companion();
        if (!guard.allowMove(c, step)) {
            return fail(
                    c,
                    "path-move-vetoed",
                    step.to().pos(),
                    "source " + stanceCells(step.from()) + ", destination " + stanceCells(step.to()));
        }
        if (step.move() == Move.CRAWL && !companion.body().crawling() && dryEntry(companion, step)) {
            if (!closeTrapdoorOver(c, step)) {
                obstructedStepTo =
                        new Pos(step.to().x(), step.to().y(), step.to().z());
                return fail(c, "crawl-entry-refused", step.to().pos(), "");
            }
        }
        boolean crawlNode = step.move() == Move.CRAWL && Standable.crawlable(liveView, step.to());
        if (!MoveGenerator.standable(liveView, step.to()) && !crawlNode) {
            return failDestination(c, step.to());
        }
        boolean stepCrawls = step.move() == Move.CRAWL
                || step.move() == Move.WALK
                        && !Standable.enterable(liveView.at(step.from().head()));
        companion.body().setCrawling(stepCrawls);
        if (step.move() == Move.LAVA_BRIDGE) {
            Optional<String> refusal = companion.verifyLavaBridge(step, true, materials);
            if (refusal.isPresent()) {
                c.debug("lava_bridge step refused: " + refusal.get());
                return fail(c, "lava-bridge-refused", step.to().pos(), refusal.get());
            }
        }
        if (step.move() == Move.PILLAR) {
            holdPillar(companion);
            if (arrived(c, step, feetTarget(c, step)) && companion.onGround()) {
                return advance(c);
            }
            return State.RUNNING;
        }
        boolean mayRunUp = companion.pace().mayRunUp();
        if (step.move() == Move.JUMP_GAP && sensitiveLanding(c, step)) {
            // The world changed since the route was planned: never land on a sensitive farm cell.
            return fail(c, "sensitive-gap-landing", step.to().pos(), "");
        }
        if (step.move() == Move.JUMP_GAP && needsSprint(step) && !mayRunUp) {
            // A wide crossing is cleared by a running jump; a body that cannot sprint, is walking or is crouching
            // gives the step up before takeoff so the route is replanned around the gap.
            return fail(c, "gap-run-up-unavailable");
        }
        if (runUpDue(companion) && mayRunUp && !runUpSprint) {
            // The sprint starts a few blocks early: the leap itself leaves the ground within a few ticks. The pace
            // owner applies it on its next update rather than a second writer toggling the flag back off.
            companion.pace().requestRunUp(true);
            runUpSprint = true;
        }
        if (!doorOpened && closedDoorAhead(c, step)) {
            doorOpened = true;
            BlockPos foot = new BlockPos(step.to().x(), step.to().y(), step.to().z());
            BlockPos head = foot.above();
            BlockState footState = c.level().getBlockState(foot);
            // A door the companion may not touch is not opened: protection and place guards are checked at the world
            // action, not only when the route was planned, because either can change while the body walks.
            if (LevelCellView.isClosedDoor(footState) && opensDoors(c, foot)) {
                rememberOpenedDoor(c, companion, foot, footState);
                companion.hands().use(foot);
            }
            BlockState headState = c.level().getBlockState(head);
            if (LevelCellView.isClosedDoor(headState) && opensDoors(c, head)) {
                if (openedDoorAt == null) {
                    rememberOpenedDoor(c, companion, head, headState);
                }
                companion.hands().use(head);
            }
        }
        if (closedDoorAhead(c, step)) {
            // A move into a shut door is a collision: hold the step until the open state has reached the server.
            return State.RUNNING;
        }
        FeetTarget target = feetTarget(c, step);
        boolean climbing = step.move() == Move.CLIMB;
        boolean holding = climbing || (!companion.onGround() && step.move() == Move.DESCEND);
        float yaw =
                PathSteering.yaw(path.steps(), index, companion.getX(), companion.getZ(), companion.getYRot(), holding);
        companion.facing().travelYaw(yaw);
        double radians = Math.toRadians(yaw);
        double speed = MOVE_SPEED;
        if (companion.onGround()) {
            // A running body slides on after it turns; brake at corners and let a body facing away turn in place.
            speed = PathSteering.readyToWalk(step, companion.getX(), companion.getZ(), yaw)
                    ? PathSteering.speed(path.steps(), index, companion.getX(), companion.getZ())
                            * companion.pace().movementScale()
                    : 0.0;
        }
        companion
                .getMoveControl()
                .setWantedPosition(
                        companion.getX() - Math.sin(radians),
                        // The leap is the only thing that lifts the body for a gap: a wanted point above its feet
                        // would make the mob's own step-up logic hop early, short of the take-off point.
                        step.move() == Move.JUMP_GAP ? companion.getY() : target.y(),
                        companion.getZ() + Math.cos(radians),
                        speed);
        boolean up = step.to().y() > step.from().y();
        if (companion.isInWater()) {
            double dx = step.to().x() + 0.5 - companion.getX();
            double dz = step.to().z() + 0.5 - companion.getZ();
            double distance = Math.hypot(dx, dz);
            var velocity = companion.getDeltaMovement();
            // Never step further than the distance left, so it does not overshoot and shuffle back and forth.
            double horizontal = distance < 1.0e-4 ? 0.0 : Math.min(SWIM_SPEED, distance) / distance;
            companion.setDeltaMovement(dx * horizontal, swimVertical(c, step, target, velocity.y, up), dz * horizontal);
        }
        // A swim step is steered by swimVertical alone: forcing a rise on it overshoots the cell it is climbing to.
        if (up
                && (step.move() == Move.CLIMB || step.move() == Move.ASCEND || step.move() == Move.DIG_ASCEND)
                && (climbing || companion.onClimbable() || companion.isInWater())) {
            var velocity = companion.getDeltaMovement();
            // At the top of a scaffold vanilla switches from climbing to a normal jump.  The climb impulse alone
            // stops at the top collision face, so hand that transition to the mob's jump control below.
            double vertical = climbing && !companion.onClimbable() ? velocity.y : Math.max(velocity.y, 0.2);
            companion.setDeltaMovement(climbing ? 0.0 : velocity.x, vertical, climbing ? 0.0 : velocity.z);
        }
        switch (progress.sample(companion.getX(), companion.getY(), companion.getZ())) {
            case NUDGE -> {
                CompanionEntity blocker = PassageYield.blockerInCell(c, companion, step.to());
                if (blocker != null) {
                    // Another companion stands in the next cell: wait for it to clear instead of bumping or replanning.
                    waitingFor = blocker;
                    blockedTicks = 0;
                    holdStill(companion);
                    return State.RUNNING;
                }
                // A nudge is a jump: under an overhang it is the head collision itself. Skip it when the body has
                // no room to rise, so the next window reports the stall and the route is replanned once.
                if (BodyClearance.rise(liveView, companion.getX(), companion.getY(), companion.getZ(), NUDGE_RISE)) {
                    companion.getJumpControl().jump();
                }
            }
            case STALLED -> {
                CompanionEntity blocker = PassageYield.blockerInCell(c, companion, step.to());
                if (blocker != null) {
                    waitingFor = blocker;
                    blockedTicks = 0;
                    holdStill(companion);
                    return State.RUNNING;
                }
                return fail(c, companion.horizontalCollision ? "movement-stalled-at-collision" : "movement-stalled");
            }
            case MOVING -> {}
        }
        if (step.move() == Move.ASCEND || step.move() == Move.DIG_ASCEND || (step.move() == Move.PILLAR && !jumped)) {
            if (companion.onGround() && needsJump(companion, step, target)) {
                if (!ascentClear(c, companion, step)) {
                    if (!centerUnderOpening(c, companion, step)) {
                        // Even the destination column has no room to rise into: replan instead of jumping into the
                        // same ceiling every tick.
                        return fail(c, "ascent-clearance-blocked", step.to().head(), "");
                    }
                } else {
                    companion.getJumpControl().jump();
                }
            }
        }
        if (leaping) {
            holdLeap(companion);
        } else if (step.move() == Move.JUMP_GAP && companion.onGround() && gapRunUpSpent(companion, step)) {
            if (!landingStillClear(step)) {
                // The landing was taken away after the route was planned: stop on the edge rather than leap into
                // whatever replaced it.
                return fail(c, "gap-landing-changed", step.to().pos(), "");
            }
            if (gapAcross(companion, step) > GAP_LINE_TOLERANCE
                    && gapAlong(companion, step) < GAP_EDGE
                    && gapAlignTicks < GAP_ALIGN_WAIT) {
                // The body is still off the leap's line and has ground left to correct on: a leap from here lands
                // beside the target support. Keep steering; at the very edge it commits regardless.
                gapAlignTicks++;
                return State.RUNNING;
            }
            leap(companion, step);
        }
        if (climbing && !companion.onClimbable() && companion.getY() < target.y() - target.tolerance()) {
            companion.getJumpControl().jump();
        }
        if (arrived(c, step, target) && (companion.onGround() || companion.isInWater() || companion.onClimbable())) {
            return advance(c);
        }
        return State.RUNNING;
    }

    private State advance(TaskContext c) {
        if (openedDoorAt != null) {
            c.companion().routePassedDoor(openedDoorAt);
            openedDoorAt = null;
        }
        int next = index + 1;
        if (next >= path.steps().size()) {
            if (path.steps().get(index).move() == Move.DIG_DESCEND) holdStill(c.companion());
            index = next;
            c.companion().getNavigation().stop();
            c.companion().body().setCrawling(false);
            return State.DONE;
        }
        begin(c, next);
        return State.RUNNING;
    }

    /**
     * The vertical speed while in water. A swim step holds the depth of its own cell: a mob's own buoyancy is gone
     * (the float goal no longer runs in water), so nothing else would keep the companion at the level the route chose.
     * A step that ends with its head under water gets the tight correction; a surface one follows it too, which keeps
     * it from bobbing between the two.
     */
    private static double swimVertical(TaskContext c, PathStep step, FeetTarget target, double current, boolean up) {
        if (step.move() == Move.SWIM || step.move() == Move.DESCEND) {
            BlockPos head =
                    new BlockPos(step.to().x(), step.to().y() + 1, step.to().z());
            boolean submerged = c.level().getFluidState(head).is(FluidTags.WATER);
            if (submerged || step.move() == Move.SWIM) {
                double error = target.y() - c.companion().getY();
                return Math.max(-DIVE_SPEED, Math.min(RISE_SPEED, error * 0.5));
            }
        }
        return up ? Math.max(current, RISE_SPEED) : current;
    }

    /**
     * Whether a grounded companion still has to leave the ground for this step. Without the check it hops again each
     * time it lands short of the arrival radius, e.g. on the edge of the block it climbed onto.
     */
    private static boolean needsJump(CompanionEntity companion, PathStep step, FeetTarget target) {
        if (step.move() == Move.PILLAR) {
            return true;
        }
        return companion.getY() < target.y() - 0.3;
    }

    /**
     * Whether the body has room to leave the ground where it stands now. A pillar rises from its own cell, so it is
     * checked there; every ascent is checked against the body's current column at its real position, because the grid
     * only knows cell centres and the head is what hits an overhang that overlaps an off-centre body.
     */
    private boolean ascentClear(TaskContext c, CompanionEntity companion, PathStep step) {
        double rise = step.move() == Move.PILLAR ? PILLAR_CLEAR_RISE : 1.0;
        if (!BodyClearance.rise(liveView, companion.getX(), companion.getY(), companion.getZ(), rise)) {
            return false;
        }
        return step.move() != Move.ASCEND || cornerHeadsClear(step);
    }

    /**
     * Whether the two corner columns a diagonal climb carries the body's head through are still clear at the
     * destination's head level. The body's box overlaps both while it rises and crosses them diagonally, so a ring of
     * blocks around the opening stops it even though the destination cell itself is clear.
     */
    private boolean cornerHeadsClear(PathStep step) {
        if (step.from().x() == step.to().x() || step.from().z() == step.to().z()) {
            return true;
        }
        int headY = Math.max(step.from().y(), step.to().y()) + 1;
        return liveView.at(step.to().x(), headY, step.from().z()).free()
                && liveView.at(step.from().x(), headY, step.to().z()).free();
    }

    /**
     * Walks an off-centre body back to the middle of its source cell, where the planned rise was checked, and reports
     * whether that aligned position can rise at all. A body already centred and still unable to rise has nowhere to go
     * on this leg, so the step fails and the navigator replans rather than jumping into the same ceiling.
     */
    private boolean centerUnderOpening(TaskContext c, CompanionEntity companion, PathStep step) {
        double x = step.from().x() + 0.5;
        double z = step.from().z() + 0.5;
        double rise = step.move() == Move.PILLAR ? PILLAR_CLEAR_RISE : 1.0;
        if (!BodyClearance.rise(liveView, x, step.from().y(), z, rise)) {
            return false;
        }
        if (Math.hypot(companion.getX() - x, companion.getZ() - z) < PILLAR_CENTER) {
            return false;
        }
        companion.getMoveControl().setWantedPosition(x, companion.getY(), z, MOVE_SPEED * 0.5);
        return true;
    }

    /**
     * Whether the companion has walked far enough into the source cell to make a gap jump as short as it gets. It
     * waits instead of leaping from the cell centre, which needs a whole extra block of flight.
     */
    private static boolean gapRunUpSpent(CompanionEntity companion, PathStep step) {
        double along = gapAlong(companion, step);
        // A body that is still sliding sideways keeps steering onto the line rather than leaping off it; only at the
        // very edge does it jump regardless, because walking on would be a fall.
        return along >= GAP_RUN_UP && (gapAcross(companion, step) <= GAP_LINE_TOLERANCE || along >= GAP_EDGE);
    }

    /** Whether the leap's landing cell and the flight column above it are still what the route planned for. */
    private boolean landingStillClear(PathStep step) {
        Node landing = step.to();
        if (!MoveGenerator.standable(liveView, landing)) {
            return false;
        }
        // The body flies in at the take-off level, so everything up to that height over the landing must be free.
        int top = Math.max(step.from().y(), landing.y()) + 1;
        for (int y = landing.y() + 1; y <= top; y++) {
            if (!liveView.at(landing.x(), y, landing.z()).free()) {
                return false;
            }
        }
        return BodyClearance.rise(liveView, landing.x() + 0.5, landing.y(), landing.z() + 0.5, 0.0);
    }

    /** How many blocks higher (negative: lower) the leap lands than it starts. */
    private static int rise(PathStep step) {
        return step.to().y() - step.from().y();
    }

    /** Horizontal empty cells the leap flies over. */
    private static int gapWidth(PathStep step) {
        return Math.max(
                        Math.abs(step.to().x() - step.from().x()),
                        Math.abs(step.to().z() - step.from().z()))
                - 1;
    }

    /** Whether the crossing is beyond a walking jump, so only a sprinting body clears it. */
    private static boolean needsSprint(PathStep step) {
        return LeapPhysics.needsSprint(gapWidth(step), rise(step));
    }

    /** How far past the source cell's centre the companion is, along the direction of the leap. */
    private static double gapAlong(CompanionEntity companion, PathStep step) {
        int sx = Integer.signum(step.to().x() - step.from().x());
        int sz = Integer.signum(step.to().z() - step.from().z());
        double dx = companion.getX() - (step.from().x() + 0.5);
        double dz = companion.getZ() - (step.from().z() + 0.5);
        return dx * sx + dz * sz;
    }

    /** How far off the leap's line the companion is, in blocks. */
    private static double gapAcross(CompanionEntity companion, PathStep step) {
        int sx = Integer.signum(step.to().x() - step.from().x());
        double dx = companion.getX() - (step.from().x() + 0.5);
        double dz = companion.getZ() - (step.from().z() + 0.5);
        return Math.abs(sx == 0 ? dx : dz);
    }

    /**
     * Leaves the ground for a gap jump with the take-off speed the crossing needs. A mob's own jump only carries the
     * speed it already had, which falls short of a one-block gap; the run-up's sprint is what makes it look like a
     * leap, and this take-off is what makes it land, so the leap is a running jump the companion could not take
     * without the food for the sprint.
     */
    private void leap(CompanionEntity companion, PathStep step) {
        double dx = step.to().x() + 0.5 - companion.getX();
        double dz = step.to().z() + 0.5 - companion.getZ();
        double distance = Math.hypot(dx, dz);
        companion.jumpFromGround();
        if (distance < 1.0e-4) {
            return;
        }
        double speed = LeapPhysics.takeoffSpeed(distance, rise(step), companion.canSprint());
        leapVx = dx / distance * speed;
        leapVz = dz / distance * speed;
        leapTicks = 0;
        leaping = true;
        companion.setDeltaMovement(leapVx, companion.getDeltaMovement().y, leapVz);
    }

    /**
     * Keeps the airborne body on the speed the planner's flight model assumes. A mob in the air sheds horizontal speed
     * faster than a player does, so left alone it falls short of a wide gap or a ledge; holding the decay to the
     * vanilla air drag makes the crossing the planner priced the crossing that happens.
     */
    private void holdLeap(CompanionEntity companion) {
        if (leapTicks > 0 && companion.onGround()) {
            leaping = false;
            return;
        }
        leapVx *= LeapPhysics.AIR_DRAG;
        leapVz *= LeapPhysics.AIR_DRAG;
        leapTicks++;
        companion.setDeltaMovement(leapVx, companion.getDeltaMovement().y, leapVz);
    }

    private static boolean sensitiveLanding(TaskContext c, PathStep step) {
        BlockPos foot = new BlockPos(step.to().x(), step.to().y(), step.to().z());
        BlockState support = c.level().getBlockState(foot.below());
        BlockState feet = c.level().getBlockState(foot);
        BlockState head = c.level().getBlockState(foot.above());
        return LevelCellView.isFarmSurface(support)
                || LevelCellView.isFarmSurface(feet)
                || LevelCellView.isFarmSurface(head);
    }

    /**
     * Whether a step at this index needs a running start: a gap jump itself, or the step before one, during which the
     * sprint builds up so the leap does not begin from a walking pace.
     */
    private boolean runsUpFrom(int at) {
        if (at < 0 || at >= path.steps().size()) {
            return false;
        }
        if (path.steps().get(at).move() == Move.JUMP_GAP) {
            return true;
        }
        return at + 1 < path.steps().size() && path.steps().get(at + 1).move() == Move.JUMP_GAP;
    }

    /**
     * Whether the sprint is due now: on the leap itself, or over the last few blocks before it. Sprinting a whole
     * approach leg would charge the food for a run-up the leap does not need.
     */
    private boolean runUpDue(CompanionEntity companion) {
        if (!runsUpFrom(index)) {
            return false;
        }
        if (path.steps().get(index).move() == Move.JUMP_GAP) {
            return true;
        }
        Node from = path.steps().get(index + 1).from();
        double dx = from.x() + 0.5 - companion.getX();
        double dz = from.z() + 0.5 - companion.getZ();
        return Math.hypot(dx, dz) <= RUN_UP_DISTANCE;
    }

    /** Ends a run-up this route started, so the pace owner decides again rather than the sprint outliving the leap. */
    private void releaseRunUp(CompanionEntity companion) {
        if (runUpSprint) {
            runUpSprint = false;
            companion.pace().requestRunUp(false);
        }
    }

    private FeetTarget feetTarget(TaskContext c, PathStep step) {
        BlockPos footPos = new BlockPos(step.to().x(), step.to().y(), step.to().z());
        BlockState foot = c.level().getBlockState(footPos);
        if (isClimbable(foot) || !foot.getFluidState().isEmpty()) {
            return new FeetTarget(step.to().y(), LOOSE_TOLERANCE);
        }
        BlockPos supportPos = footPos.below();
        BlockState support = c.level().getBlockState(supportPos);
        if (isClimbable(support)) {
            return new FeetTarget(step.to().y(), LOOSE_TOLERANCE);
        }
        var shape = support.getCollisionShape(c.level(), supportPos);
        return shape.isEmpty()
                ? new FeetTarget(step.to().y(), LOOSE_TOLERANCE)
                : new FeetTarget(supportPos.getY() + shape.max(Direction.Axis.Y), FEET_TOLERANCE);
    }

    private static boolean isClimbable(BlockState state) {
        return state.is(BlockTags.CLIMBABLE) || state.getBlock() instanceof ScaffoldingBlock;
    }

    private boolean arrived(TaskContext c, PathStep step, FeetTarget target) {
        double dx = c.companion().getX() - (step.to().x() + 0.5);
        double dz = c.companion().getZ() - (step.to().z() + 0.5);
        double radius = arriveRadius(step);
        boolean level = Math.abs(c.companion().getY() - target.y()) <= target.tolerance();
        // Momentum can carry the body past the centre (a fall or a jump keeps the horizontal speed); the policy
        // counts that as arrived so the route does not turn it around and step back.
        return ArrivalPolicy.arrived(
                step.move(),
                step.to().x() - step.from().x(),
                step.to().z() - step.from().z(),
                dx,
                dz,
                radius,
                level);
    }

    /** Mid-run, only a collinear plain step may keep the wider arrival radius. */
    private double arriveRadius(PathStep step) {
        if (index + 1 >= path.steps().size()) {
            return 0.5;
        }
        PathStep next = path.steps().get(index + 1);
        boolean plain = (step.move() == Move.WALK || step.move() == Move.WALK_DIAGONAL || step.move() == Move.SWIM)
                && next.move() == step.move()
                && next.breaks().isEmpty()
                && next.places().isEmpty()
                && step.to().x() - step.from().x()
                        == next.to().x() - next.from().x()
                && step.to().z() - step.from().z()
                        == next.to().z() - next.from().z();
        return plain ? 0.8 : 0.5;
    }

    private void rememberOpenedDoor(TaskContext c, CompanionEntity companion, BlockPos pos, BlockState state) {
        if (openedDoorAt == null) {
            openedDoorAt = pos.immutable();
        }
        boolean wooden = state.is(BlockTags.WOODEN_DOORS);
        boolean gate = state.is(BlockTags.FENCE_GATES);
        if (wooden || gate) {
            companion.routeOpenedDoor(pos, wooden, gate);
        }
    }

    /** The solid neighbour a lava bridge cell is placed against, preferring the shore and already placed cells. */
    private Pos bridgeAgainst(TaskContext c, PathStep step, Pos place) {
        Pos source = step.from().support();
        Pos landing = step.to().support();
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            Pos neighbour = new Pos(place.x() + direction.getStepX(), place.y(), place.z() + direction.getStepZ());
            if (neighbour.equals(source) || neighbour.equals(landing)) {
                return neighbour;
            }
        }
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            Pos neighbour = new Pos(place.x() + direction.getStepX(), place.y(), place.z() + direction.getStepZ());
            BlockState state = stateAt(c, neighbour);
            if (!state.canBeReplaced()
                    && !state.getCollisionShape(c.level(), new BlockPos(neighbour.x(), neighbour.y(), neighbour.z()))
                            .isEmpty()) {
                return neighbour;
            }
        }
        return landing;
    }

    /** The live cells explain a guard veto without guessing which geometry the guard rejected. */
    private String stanceCells(Node stance) {
        return "feet=" + liveView.at(stance.pos()).kind()
                + " head=" + liveView.at(stance.head()).kind()
                + " footing=" + liveView.at(stance.support()).kind();
    }

    private State failDestination(TaskContext c, Node destination) {
        Cell foot = liveView.at(destination.pos());
        Cell head = liveView.at(destination.head());
        Cell support = liveView.at(destination.support());
        if (!Standable.enterable(foot)) {
            return fail(
                    c,
                    "destination-foot-blocked",
                    destination.pos(),
                    foot.kind().name());
        }
        if (!Standable.enterable(head)) {
            return fail(
                    c,
                    "destination-head-blocked",
                    destination.head(),
                    head.kind().name());
        }
        return fail(
                c,
                "destination-footing-unavailable",
                destination.support(),
                support.kind().name());
    }

    private State fail(TaskContext c, String reason) {
        return fail(c, reason, null, "");
    }

    private State fail(TaskContext c, String reason, @Nullable Pos cell, String detail) {
        PathStep step = index >= 0 && index < path.steps().size() ? path.steps().get(index) : null;
        failure = new Failure(reason, stepIndex(), step, cell, detail);
        stop(c);
        return State.FAILED;
    }

    private static BlockState stateAt(TaskContext c, Pos pos) {
        return c.level().getBlockState(new BlockPos(pos.x(), pos.y(), pos.z()));
    }

    private static Direction faceBetween(Pos from, Pos to) {
        int dx = to.x() - from.x();
        if (dx > 0) {
            return Direction.EAST;
        }
        if (dx < 0) {
            return Direction.WEST;
        }
        return to.z() > from.z() ? Direction.SOUTH : Direction.NORTH;
    }

    /** Whether the companion may right-click this door or gate open right now. */
    private static boolean opensDoors(TaskContext c, BlockPos pos) {
        return c.companion().hands().canInteract(pos) && !dev.friendai.task.autonomy.PlaceGuard.protects(c, pos);
    }
}
