package dev.friendai.features.survival.minecraft.selfcare;

import dev.friendai.FriendaiMod;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.survival.selfcare.RescuePolicy;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskExecutionPort;
import dev.friendai.world.block.BreakAction;
import dev.friendai.world.movement.LevelCellView;
import dev.friendai.world.movement.Reach;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Bounded self-rescue reflex running before the task runner: escaping lava, surfacing or opening an air pocket
 * underwater, climbing out of a walled pit toward the owner, descending an isolated pillar or tree column, and
 * steering down from a high column toward an owner below.
 *
 * <p>At most one of the pure {@link RescuePolicy} actions is active at a time. A rescue takes the self-care hold, so
 * the running task resumes when the short action ends; combat, fire, item use and the owner's inventory window keep
 * the body and are never fought over. Every block read is a bounded local probe that checks the chunk is loaded, and
 * digging goes through {@link BreakAction} so reach, tool speed, protection and natural-block rules stay vanilla.
 */
public final class RescueReflex {
    private static final int CHECK_INTERVAL = 10;
    private static final int MOVEMENT_STALL_TICKS = 60;
    private static final int LAVA_CAP = 140;
    private static final int SURFACE_CAP = 240;
    private static final int POCKET_CAP = 260;
    private static final int DRY_EXIT_CAP = 280;
    private static final int PLACE_POCKET_CAP = 80;
    private static final int CLIMB_CAP = 220;
    private static final int DESCEND_CAP = 260;
    private static final int STEP_DOWN_CAP = 100;
    private static final String FIRE_TOOL = "extinguish_fire";
    private static final String WATER_TOOL = "recover_water";

    private final CompanionEntity companion;
    private TaskExecutionPort.Hold hold;
    private RescuePolicy.Action action = RescuePolicy.Action.NONE;
    private TaskContext context;
    private BlockPos actionStartFeet;
    private BlockPos actionTarget;
    private BlockPos actionDestination;
    private BlockState breakState;
    private BreakAction breaker;
    private Vec3 lastPos = Vec3.ZERO;
    private int actionTicks;
    private int lastProgressTick;
    private int cooldown;
    private int stallTicks;
    private int checkTicker;
    private int planDx;
    private int planDz;
    private int planCooldown = RescuePolicy.DEFAULT_COOLDOWN_TICKS;
    private boolean movePhase;

    public RescueReflex(CompanionEntity companion) {
        this.companion = companion;
    }

    /** True while this reflex owns the body for a rescue action. */
    public boolean busy() {
        return action != RescuePolicy.Action.NONE;
    }

    public void tick() {
        if (cooldown > 0) {
            cooldown--;
        }
        if (!companion.isAlive() || !(companion.level() instanceof ServerLevel level)) {
            finish(false, "not alive");
            return;
        }
        if (action != RescuePolicy.Action.NONE) {
            tickAction(level);
            return;
        }
        if (cooldown > 0) {
            return;
        }
        boolean urgent = rescueUrgent();
        if (!urgent && ++checkTicker % CHECK_INTERVAL != 0) {
            return;
        }
        if (externalBusy(urgent)) {
            Probe probe = new Probe(level);
            resetStallIfSafe(facts(level, probe));
            return;
        }
        Probe probe = new Probe(level);
        RescuePolicy.Facts facts = facts(level, probe);
        RescuePolicy.Plan plan = RescuePolicy.decide(facts, probe);
        if (plan.action() == RescuePolicy.Action.NONE) {
            resetStallIfSafe(facts);
            return;
        }
        start(level, probe, plan);
    }

    /**
     * Whether another reflex holds the body. Combat, eating and a running task keep an ordinary rescue away, but an
     * imminent hazard (lava, drowning, air running out) outranks them: fighting or eating while drowning is not a
     * choice the companion may make. An explicit owner pause or stop still wins, as does riding a mount, where the
     * key controls belong to the vehicle rather than to the body.
     */
    private boolean rescueUrgent() {
        boolean breathesWater = companion.canBreatheUnderwater()
                || companion.hasEffect(net.minecraft.world.effect.MobEffects.WATER_BREATHING);
        if (companion.isInLava()) return true;
        if (breathesWater) return false;
        if (companion.getAirSupply() <= 40) return true;
        return companion.isEyeInFluid(FluidTags.WATER) && companion.getAirSupply() <= RescuePolicy.DIVING_AIR_THRESHOLD;
    }

    private boolean externalBusy(boolean urgent) {
        TaskExecutionPort runner = companion.taskExecution();
        if (runner.paused() || runner.suspended()) {
            return true;
        }
        if (companion.isPassenger()) {
            return true;
        }
        if (companion.selfCare().busy()) {
            // A use in progress already holds the body and the hands; the rescue must not fight it for the same hold.
            return true;
        }
        if (urgent) {
            // The fire and water tools are the only reflexes a liquid hazard must still yield to, because they act on
            // the very hazard this reflex would otherwise fight.
            String tool = runner.currentToolName();
            return FIRE_TOOL.equals(tool) || WATER_TOOL.equals(tool);
        }
        if (companion.selfCare().busy() || companion.combatController().busy()) {
            return true;
        }
        String tool = runner.currentToolName();
        if (FIRE_TOOL.equals(tool) || WATER_TOOL.equals(tool)) {
            return true;
        }
        return companion.isSleeping();
    }

    private RescuePolicy.Facts facts(ServerLevel level, Probe probe) {
        BlockPos feet = probe.feet;
        int feetY = feet.getY();
        ServerPlayer owner =
                companion.owner().filter(player -> player.level() == level).orElse(null);
        int ownerY = owner == null ? feetY : owner.blockPosition().getY();
        boolean idle = companion.idle();
        boolean urgent = rescueUrgent();
        // Pit and column recovery stay idle-only: they are conveniences, not hazards, and must not interrupt work.
        boolean walledPit = idle && isWalledPit(level, feet);
        boolean onOwnColumn = idle && !walledPit && isOnOwnColumn(level, feet);
        // The policy itself may act on an imminent hazard even while a sibling reflex is busy; this flag only keeps
        // the non-emergency conveniences away from a running task. An owner pause is reported separately so it can
        // stop even a hazard rescue.
        boolean busy = !urgent && !idle;
        boolean paused = companion.taskExecution().paused();
        return new RescuePolicy.Facts(
                companion.isInLava(),
                companion.isEyeInFluid(FluidTags.WATER),
                companion.getAirSupply(),
                feetY,
                companion.onGround(),
                ownerY,
                false,
                walledPit,
                onOwnColumn,
                busy,
                paused,
                cooldown,
                stallTicks,
                companion.canBreatheUnderwater(),
                companion.hasEffect(net.minecraft.world.effect.MobEffects.WATER_BREATHING));
    }

    private void resetStallIfSafe(RescuePolicy.Facts facts) {
        boolean hazard = RescuePolicy.urgent(facts)
                || facts.walledPit()
                || facts.onOwnColumn()
                || (!facts.onGround() && facts.ownerY() < facts.feetY() - 1);
        if (!hazard) {
            stallTicks = 0;
        }
    }

    private void start(ServerLevel level, Probe probe, RescuePolicy.Plan plan) {
        action = plan.action();
        context = probe.context;
        actionStartFeet = probe.feet;
        actionTarget = null;
        actionDestination = null;
        breakState = null;
        breaker = null;
        actionTicks = 0;
        lastProgressTick = 0;
        movePhase = false;
        planDx = plan.dx();
        planDz = plan.dz();
        planCooldown = plan.cooldownTicks() > 0 ? plan.cooldownTicks() : RescuePolicy.DEFAULT_COOLDOWN_TICKS;
        switch (action) {
            case MOVE_TO_LAVA_BANK -> actionTarget = findBank(probe, plan.dx(), plan.dz());
            case DIG_AIR_POCKET, CLIMB_OUT_OF_PIT, SWIM_TO_DRY_EXIT, PLACE_AIR_POCKET ->
                actionTarget = actionStartFeet.offset(plan.dx(), plan.dy(), plan.dz());
            case DESCEND_COLUMN -> actionTarget = actionStartFeet.below();
            case SURFACE_WATER, STEP_DOWN, NONE -> {}
        }
        if (action == RescuePolicy.Action.NONE
                || ((action == RescuePolicy.Action.MOVE_TO_LAVA_BANK
                                || action == RescuePolicy.Action.DIG_AIR_POCKET
                                || action == RescuePolicy.Action.SWIM_TO_DRY_EXIT
                                || action == RescuePolicy.Action.PLACE_AIR_POCKET
                                || action == RescuePolicy.Action.CLIMB_OUT_OF_PIT
                                || action == RescuePolicy.Action.DESCEND_COLUMN)
                        && actionTarget == null)) {
            finish(false, "no target");
            return;
        }
        hold = companion.taskExecution().acquireSelfCareHold();
        lastPos = companion.position();
        log("start " + action + " at " + actionStartFeet);
    }

    private void tickAction(ServerLevel level) {
        actionTicks++;
        TaskExecutionPort runner = companion.taskExecution();
        if (companion.isSleeping()
                || companion.combatController().busy()
                || companion.selfCare().busy()
                || runner.suspended()
                || FIRE_TOOL.equals(runner.currentToolName())
                || WATER_TOOL.equals(runner.currentToolName())) {
            finish(false, "external control");
            return;
        }
        Vec3 pos = companion.position();
        if (pos.distanceToSqr(lastPos) > 0.0025) {
            lastPos = pos;
            lastProgressTick = actionTicks;
        }
        boolean movement = action == RescuePolicy.Action.MOVE_TO_LAVA_BANK
                || action == RescuePolicy.Action.SURFACE_WATER
                || action == RescuePolicy.Action.STEP_DOWN
                || (action == RescuePolicy.Action.DIG_AIR_POCKET && movePhase)
                || action == RescuePolicy.Action.SWIM_TO_DRY_EXIT
                || (action == RescuePolicy.Action.CLIMB_OUT_OF_PIT && movePhase);
        if (movement && actionTicks - lastProgressTick > MOVEMENT_STALL_TICKS) {
            finish(false, "no movement");
            return;
        }
        switch (action) {
            case MOVE_TO_LAVA_BANK -> tickLava(level);
            case SURFACE_WATER -> tickSurface(level);
            case DIG_AIR_POCKET -> tickDigPocket(level);
            case SWIM_TO_DRY_EXIT -> tickSwimToDryExit(level);
            case PLACE_AIR_POCKET -> tickPlaceAirPocket(level);
            case CLIMB_OUT_OF_PIT -> tickClimb(level);
            case DESCEND_COLUMN -> tickDescend(level);
            case STEP_DOWN -> tickStepDown(level);
            case NONE -> finish(false, "none");
        }
    }

    private void tickLava(ServerLevel level) {
        if (!companion.isInLava()) {
            finish(true, "out of lava");
            return;
        }
        if (actionTarget == null || !bankSafeAt(level, actionTarget)) {
            actionTarget = findBank(new Probe(level), planDx, planDz);
        }
        if (actionTarget == null) {
            finish(false, "no lava bank");
            return;
        }
        double tx = actionTarget.getX() + 0.5;
        double tz = actionTarget.getZ() + 0.5;
        double ty = actionTarget.getY();
        double dx = tx - companion.getX();
        double dz = tz - companion.getZ();
        double length = Math.sqrt(dx * dx + dz * dz);
        double speed = 0.22;
        double vx = length < 1.0e-4 ? 0.0 : dx / length * speed;
        double vz = length < 1.0e-4 ? 0.0 : dz / length * speed;
        boolean upward = ty > companion.getY() + 0.25;
        double vy = Math.max(companion.getDeltaMovement().y, upward ? 0.26 : 0.14);
        companion.setDeltaMovement(vx, vy, vz);
        if (upward || companion.onGround()) {
            companion.getJumpControl().jump();
        }
        if (actionTicks > LAVA_CAP) {
            finish(false, "lava escape stalled");
        }
    }

    private void tickSurface(ServerLevel level) {
        if (!companion.isEyeInFluid(FluidTags.WATER)) {
            finish(true, "surfaced");
            return;
        }
        Vec3 velocity = companion.getDeltaMovement();
        companion.setDeltaMovement(velocity.x * 0.8, Math.max(velocity.y, 0.22), velocity.z * 0.8);
        companion.getJumpControl().jump();
        if (actionTicks > SURFACE_CAP) {
            finish(false, "surface stalled");
        }
    }

    private void tickDigPocket(ServerLevel level) {
        if (!movePhase) {
            if (actionTarget == null || !level.hasChunkAt(actionTarget)) {
                finish(false, "air pocket lost");
                return;
            }
            BlockState state = level.getBlockState(actionTarget);
            if (!state.isAir() && !state.canBeReplaced()) {
                if (breaker == null) {
                    if (!mayDig(level, actionTarget, state)) {
                        finish(false, "air pocket refused");
                        return;
                    }
                    breakState = state;
                    breaker = new BreakAction(actionTarget);
                }
                BreakAction.State breakResult = breaker.tick(context, current -> current.is(breakState.getBlock()));
                if (breakResult == BreakAction.State.WORKING) {
                    return;
                }
                if (breakResult == BreakAction.State.BLOCKED) {
                    finish(false, "air pocket blocked");
                    return;
                }
                breaker = null;
            }
            BlockPos destination = actionTarget.below();
            if (!passable(level, destination) || !passable(level, destination.above())) {
                finish(false, "air pocket unreachable");
                return;
            }
            actionDestination = destination;
            movePhase = true;
            lastProgressTick = actionTicks;
            return;
        }
        BlockPos destination = actionDestination;
        if (destination == null || !passable(level, destination) || !passable(level, destination.above())) {
            finish(false, "air pocket blocked");
            return;
        }
        double tx = destination.getX() + 0.5;
        double tz = destination.getZ() + 0.5;
        double ty = destination.getY();
        double dx = tx - companion.getX();
        double dz = tz - companion.getZ();
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        double speed = 0.14;
        double vx = horizontal < 1.0e-4 ? 0.0 : dx / horizontal * speed;
        double vz = horizontal < 1.0e-4 ? 0.0 : dz / horizontal * speed;
        double vy = Math.max(-speed, Math.min(speed, (ty - companion.getY()) * 0.5 + 0.04));
        companion.setDeltaMovement(vx, vy, vz);
        if (!companion.isEyeInFluid(FluidTags.WATER)) {
            finish(true, "air pocket reached");
        } else if (actionTicks > POCKET_CAP) {
            finish(false, "air pocket stalled");
        }
    }

    private void tickSwimToDryExit(ServerLevel level) {
        if (!companion.isEyeInFluid(FluidTags.WATER)) {
            finish(true, "reached dry ground");
            return;
        }
        BlockPos destination = actionTarget;
        if (destination == null || !level.hasChunkAt(destination)) {
            finish(false, "dry exit lost");
            return;
        }
        double tx = destination.getX() + 0.5;
        double tz = destination.getZ() + 0.5;
        double ty = destination.getY();
        double dx = tx - companion.getX();
        double dz = tz - companion.getZ();
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        double speed = 0.18;
        double vx = horizontal < 1.0e-4 ? 0.0 : dx / horizontal * speed;
        double vz = horizontal < 1.0e-4 ? 0.0 : dz / horizontal * speed;
        double vy = Math.max(-speed, Math.min(speed, (ty - companion.getY()) * 0.5 + 0.08));
        companion.setDeltaMovement(vx, Math.max(companion.getDeltaMovement().y * 0.5, vy), vz);
        if (horizontal < 0.8 && Math.abs(companion.getY() - ty) < 1.0) {
            companion.getJumpControl().jump();
        }
        if (actionTicks > DRY_EXIT_CAP) {
            finish(false, "dry exit stalled");
        }
    }

    private void tickPlaceAirPocket(ServerLevel level) {
        BlockPos cell = actionTarget;
        if (cell == null || !level.hasChunkAt(cell)) {
            finish(false, "air pocket lost");
            return;
        }
        if (!level.getFluidState(cell).is(FluidTags.WATER)) {
            finish(true, "air pocket open");
            return;
        }
        if (placeBlockInPocket(level, cell)) {
            finish(true, "placed an air pocket");
            return;
        }
        if (actionTicks > PLACE_POCKET_CAP) finish(false, "air pocket placement stalled");
    }

    /** Places one carried block into the water cell against a sturdy neighbour face through vanilla placement. */
    private boolean placeBlockInPocket(ServerLevel level, BlockPos cell) {
        if (!companion.hands().canInteract(cell)) return false;
        Direction face = null;
        BlockPos against = null;
        for (Direction direction : Direction.values()) {
            BlockPos neighbour = cell.relative(direction);
            if (!level.hasChunkAt(neighbour)) continue;
            BlockState state = level.getBlockState(neighbour);
            if (state.isFaceSturdy(level, neighbour, direction.getOpposite())) {
                against = neighbour;
                face = direction.getOpposite();
                break;
            }
        }
        if (against == null || face == null) return false;
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (stack.isEmpty() || !(stack.getItem() instanceof net.minecraft.world.item.BlockItem)) continue;
            ItemStack one = stack.copyWithCount(1);
            stack.shrink(1);
            if (stack.isEmpty()) companion.inventory().setItem(slot, ItemStack.EMPTY);
            companion.inventory().setChanged();
            companion.hands().place(one, against, face);
            return !level.getFluidState(cell).is(FluidTags.WATER);
        }
        return false;
    }

    private void tickClimb(ServerLevel level) {
        if (!movePhase) {
            if (actionTarget == null || !level.hasChunkAt(actionTarget)) {
                finish(false, "pit target lost");
                return;
            }
            BlockPos destination = actionStartFeet.offset(planDx, 1, planDz);
            // The exit cell and the head cell above it must both be clear before the body may move: the companion
            // stands in the exit, so a solid cell above it would block the climb even after the floor is dug.
            Clear foot = clearClimbCell(level, destination, "dig");
            if (foot == Clear.WORKING) return;
            if (foot == Clear.FAILED) return;
            Clear head = clearClimbCell(level, destination.above(), "head");
            if (head == Clear.WORKING) return;
            if (head == Clear.FAILED) return;
            if (!passable(level, destination) || !passable(level, destination.above())) {
                finish(false, "pit step blocked");
                return;
            }
            actionDestination = destination;
            movePhase = true;
            lastProgressTick = actionTicks;
            return;
        }
        BlockPos destination = actionDestination;
        if (destination == null || !passable(level, destination) || !passable(level, destination.above())) {
            finish(false, "pit step blocked");
            return;
        }
        companion
                .getMoveControl()
                .setWantedPosition(destination.getX() + 0.5, destination.getY(), destination.getZ() + 0.5, 1.0);
        if (companion.onGround()) {
            companion.getJumpControl().jump();
        }
        if (companion.blockPosition().getY() > actionStartFeet.getY()
                || companion.getY() >= actionStartFeet.getY() + 1.001) {
            finish(true, "climbed out of pit");
        } else if (actionTicks > CLIMB_CAP) {
            finish(false, "pit climb stalled");
        }
    }

    private void tickDescend(ServerLevel level) {
        if (actionTarget == null || !level.hasChunkAt(actionTarget)) {
            finish(false, "column lost");
            return;
        }
        if (breaker == null && !movePhase) {
            BlockState state = level.getBlockState(actionTarget);
            if (!isNatural(state) || !mayDig(level, actionTarget, state)) {
                finish(false, "column refused");
                return;
            }
            breakState = state;
            breaker = new BreakAction(actionTarget, true);
        }
        if (breaker != null) {
            BreakAction.State breakResult = breaker.tick(context, current -> current.is(breakState.getBlock()));
            if (breakResult == BreakAction.State.WORKING) {
                if (actionTicks > DESCEND_CAP) {
                    finish(false, "column break stalled");
                }
                return;
            }
            if (breakResult == BreakAction.State.BLOCKED) {
                finish(false, "column break blocked");
                return;
            }
            breaker = null;
            movePhase = true;
        }
        if (companion.onGround()) {
            finish(true, "descended a column block");
        } else if (actionTicks > DESCEND_CAP) {
            finish(false, "column descent stalled");
        }
    }

    private void tickStepDown(ServerLevel level) {
        if (companion.onGround()) {
            finish(true, "stepped down");
            return;
        }
        Vec3 velocity = companion.getDeltaMovement();
        companion.setDeltaMovement(velocity.x, Math.min(velocity.y, -0.08), velocity.z);
        if (actionTicks > STEP_DOWN_CAP) {
            finish(false, "step down stalled");
        }
    }

    private boolean mayDig(ServerLevel level, BlockPos pos, BlockState state) {
        if (!level.hasChunkAt(pos) || state.getDestroySpeed(level, pos) < 0) {
            return false;
        }
        if (!isNatural(state) || !companion.hands().canInteract(pos)) {
            return false;
        }
        if (context != null && dev.friendai.task.autonomy.PlaceGuard.protects(context, pos)) {
            return false;
        }
        return companion.getEyePosition().distanceTo(Vec3.atCenterOf(pos)) <= Reach.DISTANCE + 0.75;
    }

    private enum Clear {
        DONE,
        WORKING,
        FAILED
    }

    /** Clears one cell of the climb; a refusal or break failure is reported before {@link Clear#FAILED}. */
    private Clear clearClimbCell(ServerLevel level, BlockPos pos, String what) {
        if (passable(level, pos)) {
            return Clear.DONE;
        }
        if (!level.hasChunkAt(pos)) {
            finish(false, "pit target lost");
            return Clear.FAILED;
        }
        BlockState state = level.getBlockState(pos);
        if (!state.isAir() && !state.canBeReplaced()) {
            if (breaker == null) {
                if (!mayDig(level, pos, state)) {
                    finish(false, "pit " + what + " refused");
                    return Clear.FAILED;
                }
                breakState = state;
                breaker = new BreakAction(pos);
            }
            BreakAction.State result = breaker.tick(context, current -> current.is(breakState.getBlock()));
            if (result == BreakAction.State.WORKING) {
                return Clear.WORKING;
            }
            if (result == BreakAction.State.BLOCKED) {
                finish(false, "pit " + what + " blocked");
                return Clear.FAILED;
            }
            breaker = null;
        }
        return passable(level, pos) ? Clear.DONE : Clear.FAILED;
    }

    private void finish(boolean success, String reason) {
        if (action != RescuePolicy.Action.NONE || hold != null) {
            log((success ? "finished " : "aborted ") + action + ": " + reason);
        }
        if (breaker != null && context != null) {
            breaker.stop(context);
            breaker = null;
        }
        if (hold != null) {
            hold.close();
            hold = null;
        }
        if (!success
                && (action == RescuePolicy.Action.MOVE_TO_LAVA_BANK
                        || action == RescuePolicy.Action.SURFACE_WATER
                        || action == RescuePolicy.Action.DIG_AIR_POCKET
                        || action == RescuePolicy.Action.CLIMB_OUT_OF_PIT
                        || action == RescuePolicy.Action.DESCEND_COLUMN
                        || action == RescuePolicy.Action.STEP_DOWN)) {
            stallTicks += 40;
            if ("no target".equals(reason) || "external control".equals(reason)) {
                stallTicks = 0;
            }
        } else if (success) {
            stallTicks = 0;
        }
        action = RescuePolicy.Action.NONE;
        actionTarget = null;
        actionDestination = null;
        breakState = null;
        movePhase = false;
        context = null;
        cooldown = planCooldown;
    }

    private void log(String message) {
        FriendaiMod.LOGGER.info("Self-rescue for {}: {}", companion.getName().getString(), message);
    }

    private BlockPos findBank(Probe probe, int dxSign, int dzSign) {
        BlockPos best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (int radius = 1; radius <= 2; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (dx == 0 && dz == 0 || Integer.signum(dx) != dxSign || Integer.signum(dz) != dzSign) {
                        continue;
                    }
                    BlockPos cell = probe.bankCell(dx, dz);
                    if (cell == null) {
                        continue;
                    }
                    int distance = dx * dx + dz * dz;
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = cell;
                    }
                }
            }
        }
        return best;
    }

    private boolean bankSafeAt(ServerLevel level, BlockPos cell) {
        Probe probe = new Probe(level);
        int dx = cell.getX() - probe.feet.getX();
        int dz = cell.getZ() - probe.feet.getZ();
        return probe.bankCell(dx, dz) != null;
    }

    private boolean passable(ServerLevel level, BlockPos pos) {
        if (!level.hasChunkAt(pos)) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        if (LevelCellView.hazardous(state) || state.getFluidState().is(FluidTags.LAVA)) {
            return false;
        }
        return state.getCollisionShape(level, pos).isEmpty();
    }

    private boolean isWalledPit(ServerLevel level, BlockPos feet) {
        if (!level.hasChunkAt(feet) || !level.hasChunkAt(feet.above())) {
            return false;
        }
        BlockPos floor = feet.below();
        if (!level.hasChunkAt(floor)
                || level.getBlockState(floor).getCollisionShape(level, floor).isEmpty()) {
            return false;
        }
        int blockedFeet = 0;
        int blockedHead = 0;
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            BlockPos sideFeet = feet.relative(direction);
            BlockPos sideHead = sideFeet.above();
            if (!level.hasChunkAt(sideFeet) || !level.hasChunkAt(sideHead)) {
                return false;
            }
            if (!level.getBlockState(sideFeet)
                    .getCollisionShape(level, sideFeet)
                    .isEmpty()) {
                blockedFeet++;
            }
            if (!level.getBlockState(sideHead)
                    .getCollisionShape(level, sideHead)
                    .isEmpty()) {
                blockedHead++;
            }
        }
        return blockedFeet >= 2 && blockedFeet + blockedHead >= 4;
    }

    private boolean isOnOwnColumn(ServerLevel level, BlockPos feet) {
        BlockPos support = feet.below();
        if (!level.hasChunkAt(support)) {
            return false;
        }
        BlockState state = level.getBlockState(support);
        if (!isNatural(state) || state.getCollisionShape(level, support).isEmpty()) {
            return false;
        }
        if (state.is(BlockTags.LOGS)) {
            return !level.hasChunkAt(support.below())
                    || level.getBlockState(support.below()).is(BlockTags.LOGS)
                    || isolated(level, support);
        }
        return isolated(level, support);
    }

    private boolean isolated(ServerLevel level, BlockPos support) {
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            BlockPos side = support.relative(direction);
            if (!level.hasChunkAt(side)
                    || !level.getBlockState(side).getCollisionShape(level, side).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private static boolean isNatural(BlockState state) {
        if (state.isAir()) {
            return false;
        }
        return state.is(BlockTags.DIRT)
                || state.is(Blocks.GRASS_BLOCK)
                || state.is(Blocks.MYCELIUM)
                || state.is(Blocks.PODZOL)
                || state.is(Blocks.MUD)
                || state.is(BlockTags.BASE_STONE_OVERWORLD)
                || state.is(BlockTags.SAND)
                || state.is(BlockTags.LEAVES)
                || state.is(BlockTags.LOGS)
                || state.is(Blocks.GRAVEL)
                || state.is(Blocks.CLAY)
                || state.is(BlockTags.SNOW)
                || state.is(Blocks.POWDER_SNOW)
                || state.is(BlockTags.ICE)
                || state.is(BlockTags.FLOWERS)
                || state.is(BlockTags.SAPLINGS)
                || state.is(BlockTags.REPLACEABLE_BY_TREES)
                || (state.canBeReplaced() && state.getFluidState().isEmpty());
    }

    /** Bounded local world view for one rescue decision: every read checks the chunk is loaded first. */
    private final class Probe implements RescuePolicy.World {
        final ServerLevel level;
        final BlockPos feet;
        final TaskContext context;

        Probe(ServerLevel level) {
            this.level = level;
            this.feet = companion.blockPosition();
            this.context = new TaskContext(companion, level);
        }

        @Override
        public boolean safeBank(int dx, int dz) {
            return bankCell(dx, dz) != null;
        }

        @Override
        public boolean openAirAbove(int steps) {
            // Relative to the companion's own head and bounded: an absolute altitude would miss a shallow lake high
            // up and falsely open a deep cave, so the scan starts at the head whatever the world height.
            int limit = Math.max(1, Math.min(RescuePolicy.AIR_SCAN, steps));
            BlockPos head = feet.above();
            for (int i = 0; i <= limit; i++) {
                BlockPos cell = head.above(i);
                if (!level.hasChunkAt(cell)) {
                    return false;
                }
                BlockState state = level.getBlockState(cell);
                if (LevelCellView.hazardous(state) || state.getFluidState().is(FluidTags.LAVA)) {
                    return false;
                }
                if (!state.getCollisionShape(level, cell).isEmpty()) {
                    return false;
                }
                if (state.getFluidState().isEmpty()) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean naturalCell(int dx, int dy, int dz) {
            BlockPos pos = feet.offset(dx, dy, dz);
            if (!level.hasChunkAt(pos)) {
                return false;
            }
            BlockState state = level.getBlockState(pos);
            if (LevelCellView.hazardous(state) || !state.getFluidState().isEmpty()) {
                return false;
            }
            if (state.isAir() || state.canBeReplaced()) {
                return true;
            }
            return isNatural(state);
        }

        @Override
        public boolean protectedCell(int dx, int dy, int dz) {
            BlockPos pos = feet.offset(dx, dy, dz);
            if (!level.hasChunkAt(pos)) {
                return true;
            }
            if (!companion.hands().canInteract(pos)) {
                return true;
            }
            if (dev.friendai.task.autonomy.PlaceGuard.protects(context, pos)) {
                return true;
            }
            BlockState state = level.getBlockState(pos);
            return !state.isAir() && state.getDestroySpeed(level, pos) < 0;
        }

        @Override
        public boolean dryExit(int dx, int dy, int dz) {
            BlockPos cell = feet.offset(dx, dy, dz);
            if (!level.hasChunkAt(cell) || !level.hasChunkAt(cell.above()) || !level.hasChunkAt(cell.below())) {
                return false;
            }
            BlockState foot = level.getBlockState(cell);
            BlockState head = level.getBlockState(cell.above());
            BlockState below = level.getBlockState(cell.below());
            if (!dryPassable(cell, foot) || !dryPassable(cell.above(), head)) return false;
            if (!safeGround(cell.below(), below)) return false;
            if (!companion.hands().canInteract(cell) || dev.friendai.task.autonomy.PlaceGuard.protects(context, cell)) {
                return false;
            }
            return true;
        }

        @Override
        public boolean placeablePocket(int dx, int dy, int dz) {
            BlockPos cell = feet.above().offset(dx, dy, dz);
            if (!level.hasChunkAt(cell) || cell.equals(feet) || cell.equals(feet.above())) return false;
            if (!level.getFluidState(cell).is(FluidTags.WATER)) return false;
            if (!companion.hands().canInteract(cell) || dev.friendai.task.autonomy.PlaceGuard.protects(context, cell)) {
                return false;
            }
            for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
                ItemStack stack = companion.inventory().getItem(slot);
                if (!stack.isEmpty() && stack.getItem() instanceof net.minecraft.world.item.BlockItem) return true;
            }
            return false;
        }

        BlockPos bankCell(int dx, int dz) {
            for (int dy = 0; dy <= 1; dy++) {
                BlockPos cell = feet.offset(dx, dy, dz);
                if (!level.hasChunkAt(cell) || !level.hasChunkAt(cell.above()) || !level.hasChunkAt(cell.below())) {
                    continue;
                }
                BlockState foot = level.getBlockState(cell);
                BlockState head = level.getBlockState(cell.above());
                BlockState below = level.getBlockState(cell.below());
                if (!dryPassable(cell, foot) || !dryPassable(cell.above(), head)) {
                    continue;
                }
                if (!safeGround(cell.below(), below)) {
                    continue;
                }
                return cell;
            }
            return null;
        }

        private boolean dryPassable(BlockPos pos, BlockState state) {
            return state.getCollisionShape(level, pos).isEmpty()
                    && state.getFluidState().isEmpty()
                    && !LevelCellView.hazardous(state);
        }

        private boolean safeGround(BlockPos pos, BlockState state) {
            return !state.getCollisionShape(level, pos).isEmpty()
                    && state.getFluidState().isEmpty()
                    && !LevelCellView.hazardous(state);
        }
    }
}
