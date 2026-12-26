package dev.friendai.features.navigation.minecraft.task;

import dev.friendai.agent.coordination.CrewFormation;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.features.navigation.minecraft.nav.ResourceJourney;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.spatial.GoalPoint;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.movement.LevelCellView;
import dev.friendai.world.movement.MoveHelper;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/** Stays close to the owner. Never finishes by itself. */
public final class FollowTask implements Task {
    /** The gap between where the companion stops and where it sets off again. */
    private static final double START_MARGIN = 2.0;

    private static final int RETRY_TICKS = 40;
    /** Bound on the idle counter reported as a declared wait; it is a label, not a deadline. */
    private static final int MAX_IDLE_TICKS = 1_000_000;
    /** How long the terrain view under an airborne owner is reused. */
    private static final int TERRAIN_TICKS = 5;
    /**
     * How far below the owner's feet the follower's goal may sit. The ground under an airborne owner is already
     * resolved by {@link #followTarget}, so the only step left for the snap is a slab edge or a gap of a block; a
     * deeper one put the goal on the floor of whatever hole the owner stood over, and the follower then walked to the
     * rim, found no route down and waited there, outside its follow distance.
     */
    private static final int SNAP_DROP = 2;

    private final boolean quiet;
    /** The same-owner companion to follow, or null to follow the owner. */
    private final CompanionId targetCompanion;
    /** True when the target is resolved as the crew's leader, so a later leader change is followed. */
    private final boolean leaderRole;

    private String targetName = "";
    private String failure = "";
    private String summary = "";
    private boolean moving;
    private MoveHelper mover;
    private double stopDistance = -1.0;
    private int retryCooldown;
    private LevelCellView terrain;
    private int terrainTick = Integer.MIN_VALUE;
    private static final double JOURNEY_DISTANCE = 64.0;
    private static final double JOURNEY_TARGET_MARGIN = 16.0;
    private ResourceJourney journey;
    private Pos journeyTarget;
    /** The last measured gap to the owner, for the debug view and a failing trace. */
    private double lastDistance = Double.NaN;
    /** Consecutive ticks spent stationary: a following companion inside its radius is waiting, not stalled. */
    private int idleTicks;
    /** Bounded wait for a delayed crew member before continuing separated. */
    private int regroupTicks;
    /** Latched once the wait passed so the follower continues until the crew regroups or the target changes. */
    private boolean regroupPassed;
    /** The followed body the latch belongs to; a changed target resets the bounded wait. */
    private java.util.UUID regroupTargetId;

    private boolean separated;

    /** Sticky formation choice: small owner turns or fractional jitter must not swap adjacent target cells. */
    private BlockPos formationCell;

    private Vec3 formationBase;
    private Vec3 formationForward;
    private int formationIndex;
    private int formationFollowers;
    private boolean formationConstrained;
    private java.util.UUID formationOwner;
    private CompanionId formationTargetId;
    private boolean formationLeaderRole;

    /** Owner movement or turning beyond this invalidates the retained formation choice as a real change. */
    private static final double FORMATION_MOVE_HYSTERESIS = 0.4;

    private static final double FORMATION_TURN_COS = 0.5;

    /** @param quiet true when started as the default activity, so the brain hears nothing about it */
    public FollowTask(boolean quiet) {
        this(quiet, null);
    }

    /** Follow one same-owner companion instead of the owner; null keeps ordinary owner following. */
    public FollowTask(boolean quiet, CompanionId targetCompanion) {
        this(quiet, targetCompanion, false);
    }

    /** Follow the crew's current leader, resolved live so a later promotion changes the followed body. */
    public FollowTask(boolean quiet, CompanionId targetCompanion, boolean leaderRole) {
        this.quiet = quiet;
        this.targetCompanion = targetCompanion;
        this.leaderRole = leaderRole;
    }

    /** The followed teammate identity, or null when this task follows the owner. */
    public CompanionId targetCompanion() {
        return targetCompanion;
    }

    /** Whether the follow target is the crew's leader role rather than one fixed companion. */
    public boolean leaderRole() {
        return leaderRole;
    }

    @Override
    public String type() {
        return "follow";
    }

    @Override
    public void start(TaskContext c) {
        clearFormation();
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        double wanted = c.companion().body().followDistance();
        if (mover == null || wanted != stopDistance) {
            if (mover != null) {
                mover.stop(c);
            }
            stopDistance = wanted;
            // Quiet default following preserves the haul: explicit follow orders may still scaffold, while
            // automatic following uses only an existing walkable route or waits at a safe reachable stance.
            mover = new MoveHelper(1.0, stopDistance, 4.0, SNAP_DROP, !quiet);
            moving = false;
        }
        ServerPlayer owner = c.owner().orElse(null);
        Entity followed;
        if (targetCompanion == null && !leaderRole) {
            if (owner == null || owner.level() != c.level()) {
                mover.stop(c);
                moving = false;
                releaseJourney(c);
                clearFormation();
                return waiting();
            }
            followed = owner;
        } else {
            if (!(c.level() instanceof ServerLevel level)) {
                mover.stop(c);
                moving = false;
                releaseJourney(c);
                clearFormation();
                return waiting();
            }
            CompanionId resolved = targetCompanion;
            if (leaderRole) {
                var roster = CompanionManager.get(level.getServer()).roster().roster();
                resolved = c.companion().ownerUuid() == null
                        ? null
                        : roster.primaryId(c.companion().ownerUuid()).orElse(null);
                if (resolved == null) {
                    if (quiet) {
                        mover.stop(c);
                        moving = false;
                        releaseJourney(c);
                        clearFormation();
                        return waiting();
                    }
                    return fail(c, "the crew has no leader yet");
                }
            }
            var manager = CompanionManager.get(level.getServer());
            CompanionEntity targetBody = manager.findById(resolved).orElse(null);
            if (targetBody == null || !targetBody.isAlive() || targetBody.isRemoved()) {
                if (quiet) {
                    mover.stop(c);
                    moving = false;
                    releaseJourney(c);
                    clearFormation();
                    // A retired or unknown target is gone, not merely unloaded: end the quiet follow so the
                    // default activity re-resolves the owner's fallback target on the next tick.
                    if (!manager.roster().roster().live(resolved)) {
                        return finish(c, "the companion I was following is gone");
                    }
                    return waiting();
                }
                return fail(c, "the companion I was following is no longer available");
            }
            if (targetBody == c.companion()) {
                if (leaderRole) {
                    return finish(c, "I am the leader now; stopped following the leader");
                }
                return fail(c, "that is this companion");
            }
            if (targetBody.level() != c.level()) {
                if (quiet) {
                    mover.stop(c);
                    moving = false;
                    releaseJourney(c);
                    clearFormation();
                    return waiting();
                }
                return fail(c, targetBody.getName().getString() + " is in another dimension");
            }
            followed = targetBody;
            targetName = targetBody.getName().getString();
        }
        if (c.companion().passageYield().active()) {
            // The shared passage override owns the body for a moment; keep the follow state for when it returns.
            return walking();
        }
        if (retryCooldown > 0) {
            retryCooldown--;
            return waiting();
        }
        Vec3 target = followTarget(c, followed);
        if (target == null) {
            mover.stop(c);
            moving = false;
            releaseJourney(c);
            return waiting();
        }
        if (crewWaitForLagging(c, followed)) {
            mover.stop(c);
            releaseJourney(c);
            moving = false;
            return waiting();
        }
        double distance = c.companion().position().distanceTo(target);
        lastDistance = distance;
        if (moving && distance <= stopDistance) {
            moving = false;
            mover.stopAtDestination(c);
            return waiting();
        }
        if (!moving && distance > stopDistance + START_MARGIN) {
            moving = true;
        }
        if (!moving) {
            releaseJourney(c);
            return waiting();
        }
        if (distance > JOURNEY_DISTANCE) {
            if (journey == null || journeyTarget == null || journeyTargetDistance(target) > JOURNEY_TARGET_MARGIN) {
                if (journey != null) journey.stop(c);
                Pos destination =
                        new Pos((int) Math.floor(target.x), (int) Math.floor(target.y), (int) Math.floor(target.z));
                var settings = c.resourceSearchSettings();
                journey = new ResourceJourney(
                        c,
                        c.level().dimension().identifier().toString(),
                        destination,
                        null,
                        c.ownerKnowledge().trails(),
                        settings.allowExpeditions() && settings.chunkLoadingEnabled());
                journeyTarget = destination;
            }
            switch (journey.tick(c)) {
                case ARRIVED -> {
                    releaseJourney(c);
                    moving = false;
                    return waiting();
                }
                case BLOCKED, CANCELLED -> {
                    releaseJourney(c);
                    retryCooldown = RETRY_TICKS;
                    return waiting();
                }
                case WAITING_FOR_CHUNK, WORKING -> {
                    // The journey owns movement and the lease for this leg.
                    return walking();
                }
            }
            return walking();
        }
        releaseJourney(c);
        boolean followedSneaking = followed instanceof ServerPlayer player
                ? player.isCrouching()
                : followed instanceof CompanionEntity other && other.body().sneaking();
        mover.following(distance, followedSneaking);
        switch (mover.tick(c, target)) {
            case ARRIVED -> {
                mover.stopAtDestination(c);
                moving = false;
                return waiting();
            }
            case STUCK -> {
                mover.stop(c);
                moving = false;
                retryCooldown = RETRY_TICKS;
                return waiting();
            }
            default -> {
                return walking();
            }
        }
    }

    /** Waits safely for a separated crew member for a bounded time, then continues and marks the separation. */
    private boolean crewWaitForLagging(TaskContext c, Entity followed) {
        CompanionEntity self = c.companion();
        if (self.ownerUuid() == null || !(c.level() instanceof ServerLevel level)) {
            return false;
        }
        var manager = CompanionManager.get(level.getServer());
        if (self.position().distanceTo(followed.position()) > stopDistance + 1.0) {
            regroupTicks = Math.max(0, regroupTicks - 1);
            return false;
        }
        java.util.UUID targetId = followed.getUUID();
        if (regroupTargetId != null && !regroupTargetId.equals(targetId)) {
            regroupTicks = 0;
            regroupPassed = false;
            separated = false;
        }
        regroupTargetId = targetId;
        boolean lagging = false;
        int followers = 0;
        for (CompanionEntity sibling : manager.loadedForOwner(self.ownerUuid())) {
            if (sibling == self || sibling == followed || !sibling.isAlive() || sibling.level() != level) continue;
            if (!followsSameTarget(sibling)) continue;
            followers++;
            if (sibling.position().distanceTo(followed.position()) > Math.max(16.0, stopDistance * 3.0)) {
                lagging = true;
            }
        }
        if (followers > 0 && lagging) {
            if (regroupPassed) {
                separated = true;
                return false;
            }
            if (regroupTicks < 200) {
                regroupTicks++;
                separated = false;
                return true;
            }
            // The bounded wait is spent: latch the right to continue until the crew regroups or the target changes.
            regroupPassed = true;
            separated = true;
            regroupTicks = 0;
            return false;
        }
        regroupTicks = 0;
        regroupPassed = false;
        separated = false;
        return false;
    }

    /**
     * Drops the long-distance leg and everything it holds: its navigator, its scaffold cleanup and its chunk ticket.
     * Every exit that stops following this owner goes through here, so a vanished target cannot leave a lease behind;
     * the next tick that has somewhere to go builds a fresh leg.
     */
    private void releaseJourney(TaskContext c) {
        if (journey != null) {
            journey.stop(c);
        }
        journey = null;
        journeyTarget = null;
    }

    /** Stationary ticks are an intentional wait: the follower is inside its radius or has nothing to walk to. */
    private TaskStatus waiting() {
        if (idleTicks < MAX_IDLE_TICKS) {
            idleTicks++;
        }
        return TaskStatus.RUNNING;
    }

    /** The task is walking, so the runner must not read the previous idle ticks as a declared wait. */
    private TaskStatus walking() {
        idleTicks = 0;
        return TaskStatus.RUNNING;
    }

    private double journeyTargetDistance(Vec3 target) {
        if (journeyTarget == null) return Double.MAX_VALUE;
        double dx = target.x - journeyTarget.x();
        double dy = target.y - journeyTarget.y();
        double dz = target.z - journeyTarget.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** The owner's feet when grounded; otherwise the highest standable cell beneath the owner. */
    private Vec3 followTarget(TaskContext c, Entity followed) {
        boolean passiveFlight = c.defaultActivity() && c.passiveFlightAllowed();
        if (c.flightAuthorized() || passiveFlight) {
            Vec3 away = c.companion().position().subtract(followed.position());
            away = new Vec3(away.x, 0.0, away.z);
            if (away.lengthSqr() < 1.0E-6) away = new Vec3(1.0, 0.0, 0.0);
            return followed.position().add(away.normalize().scale(1.5));
        }
        boolean grounded = followed.onGround()
                || followed.isInWater()
                || followed instanceof net.minecraft.world.entity.player.Player player && player.onClimbable()
                || followed.getVehicle() != null && followed.getVehicle().onGround();
        Vec3 base;
        if (grounded) {
            base = followed.position();
        } else {
            LevelCellView view = terrain(c.companion());
            base = GoalPoint.groundBelow(view, followed.getBlockX(), followed.getBlockY(), followed.getBlockZ(), 64)
                    .map(pos -> new Vec3(pos.x() + 0.5, pos.y(), pos.z() + 0.5))
                    .orElse(null);
        }
        if (base == null) return null;
        return formationTarget(c, followed, base);
    }

    /**
     * Distinct travelling slot for a crew of followers. A single follower keeps the ordinary owner position; a
     * constrained passage lines followers up instead of fanning them into walls, and an occupied or unsupported slot
     * falls back to the ordinary target rather than walking into a block.
     */
    private Vec3 formationTarget(TaskContext c, Entity followed, Vec3 base) {
        CompanionEntity self = c.companion();
        if (self.ownerUuid() == null || !(c.level() instanceof ServerLevel level)) {
            return base;
        }
        var manager = CompanionManager.get(level.getServer());
        var roster = manager.roster().roster();
        var selfId = self.companionId().orElse(null);
        if (selfId == null) return base;
        List<CompanionEntity> followers = new ArrayList<>();
        for (CompanionEntity sibling : manager.loadedForOwner(self.ownerUuid())) {
            if (sibling == followed || !sibling.isAlive() || sibling.level() != level) continue;
            if (!followsSameTarget(sibling)) continue;
            followers.add(sibling);
        }
        if (followers.size() < 2) {
            clearFormation();
            return base;
        }
        followers.sort(java.util.Comparator.comparingLong((CompanionEntity body) -> roster.entry(
                                body.companionId().orElseThrow())
                        .map(dev.friendai.foundation.companion.CompanionRoster.Entry::creationOrder)
                        .orElse(Long.MAX_VALUE))
                .thenComparing(body -> body.companionId().orElseThrow().value()));
        int index = -1;
        for (int i = 0; i < followers.size(); i++) {
            if (followers.get(i) == self) {
                index = i;
                break;
            }
        }
        if (index < 0) {
            clearFormation();
            return base;
        }
        Vec3 look = followed.getLookAngle();
        Vec3 forward = new Vec3(look.x, 0.0, look.z);
        if (forward.lengthSqr() < 1.0E-6) {
            forward = new Vec3(0.0, 0.0, 1.0);
        } else {
            forward = forward.normalize();
        }
        boolean constrained = constrainedPassage(level, followed, self);
        if (formationCell != null
                && formationRetains(c, self, level, followed, base, forward, constrained, index, followers.size())) {
            return new Vec3(formationCell.getX() + 0.5, base.y, formationCell.getZ() + 0.5);
        }
        CrewFormation.Slot slot = CrewFormation.slotFor(index, followers.size(), constrained);
        double max = Math.max(3.0, self.body().followDistance() + 2.0);
        if (!CrewFormation.validOffset(slot.right(), slot.forward(), max)) {
            clearFormation();
            return base;
        }
        Vec3 right = new Vec3(-forward.z, 0.0, forward.x);
        double x = base.x + right.x * slot.right() + forward.x * slot.forward();
        double z = base.z + right.z * slot.right() + forward.z * slot.forward();
        BlockPos targetCell = BlockPos.containing(x, base.y, z);
        if (!standable(level, targetCell, self)) {
            clearFormation();
            return base;
        }
        formationCell = targetCell;
        formationBase = base;
        formationForward = forward;
        formationIndex = index;
        formationFollowers = followers.size();
        formationConstrained = constrained;
        formationOwner = self.ownerUuid();
        formationTargetId = targetCompanion;
        formationLeaderRole = leaderRole;
        return new Vec3(targetCell.getX() + 0.5, base.y, targetCell.getZ() + 0.5);
    }

    /**
     * Whether the retained formation cell still represents this follower's place: the same crew membership and
     * passage shape, an owner at nearly the same ground point and facing roughly the same way, and a cell that is
     * still standable and free of a teammate. Real travel or turning, obstruction and membership changes invalidate it.
     */
    private boolean formationRetains(
            TaskContext c,
            CompanionEntity self,
            ServerLevel level,
            Entity followed,
            Vec3 base,
            Vec3 forward,
            boolean constrained,
            int index,
            int followerCount) {
        if (!java.util.Objects.equals(formationOwner, self.ownerUuid())
                || !java.util.Objects.equals(formationTargetId, targetCompanion)
                || formationLeaderRole != leaderRole
                || formationIndex != index
                || formationFollowers != followerCount
                || formationConstrained != constrained
                || formationBase == null
                || formationForward == null) {
            return false;
        }
        double dx = base.x - formationBase.x;
        double dy = base.y - formationBase.y;
        double dz = base.z - formationBase.z;
        if (dx * dx + dz * dz > FORMATION_MOVE_HYSTERESIS * FORMATION_MOVE_HYSTERESIS
                || Math.abs(dy) > FORMATION_MOVE_HYSTERESIS) {
            return false;
        }
        if (forward.dot(formationForward) < FORMATION_TURN_COS) {
            return false;
        }
        if (followed instanceof CompanionEntity body && body.blockPosition().equals(formationCell)) {
            return false;
        }
        return standable(level, formationCell, self);
    }

    private void clearFormation() {
        formationCell = null;
        formationBase = null;
        formationForward = null;
        formationOwner = null;
        formationTargetId = null;
        formationLeaderRole = false;
    }

    private static boolean standable(
            net.minecraft.server.level.ServerLevel level, BlockPos cell, CompanionEntity self) {
        if (!level.hasChunkAt(cell)) return false;
        var state = level.getBlockState(cell);
        if (!state.getCollisionShape(level, cell).isEmpty()) return false;
        if (!level.getBlockState(cell.above())
                .getCollisionShape(level, cell.above())
                .isEmpty()) return false;
        if (!level.getBlockState(cell.below()).isSolidRender()) return false;
        var manager = CompanionManager.get(level.getServer());
        if (self.ownerUuid() != null) {
            for (CompanionEntity sibling : manager.loadedForOwner(self.ownerUuid())) {
                if (sibling != self
                        && sibling.isAlive()
                        && sibling.blockPosition().equals(cell)) return false;
            }
        }
        return true;
    }

    /** A one-block-wide passage or stair: either side of the followed body is blocked, so followers form a file. */
    private static boolean constrainedPassage(ServerLevel level, Entity followed, CompanionEntity self) {
        Vec3 look = followed.getLookAngle();
        Vec3 forward = new Vec3(look.x, 0.0, look.z);
        if (forward.lengthSqr() < 1.0E-6) forward = new Vec3(0.0, 0.0, 1.0);
        forward = forward.normalize();
        Vec3 right = new Vec3(-forward.z, 0.0, forward.x);
        return narrowAt(level, followed.blockPosition(), right) || narrowAt(level, self.blockPosition(), right);
    }

    private static boolean narrowAt(ServerLevel level, BlockPos pos, Vec3 right) {
        BlockPos a = new BlockPos((int) Math.floor(pos.getX() + 0.5 + right.x * 1.25), pos.getY(), (int)
                Math.floor(pos.getZ() + 0.5 + right.z * 1.25));
        BlockPos b = new BlockPos((int) Math.floor(pos.getX() + 0.5 - right.x * 1.25), pos.getY(), (int)
                Math.floor(pos.getZ() + 0.5 - right.z * 1.25));
        return !passable(level, a) && !passable(level, b);
    }

    private static boolean passable(ServerLevel level, BlockPos pos) {
        if (!level.hasChunkAt(pos)) return true;
        return level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()
                && level.getBlockState(pos.above())
                        .getCollisionShape(level, pos.above())
                        .isEmpty();
    }

    /**
     * The terrain view for this follow tick. An airborne owner asks for the ground below every tick while nothing
     * moves, so the view is kept for a few ticks instead of rebuilding its cache each tick.
     */
    private LevelCellView terrain(CompanionEntity companion) {
        int now = companion.tickCount;
        if (terrain == null || now < terrainTick || now - terrainTick >= TERRAIN_TICKS) {
            terrain = LevelCellView.terrain(companion, 128);
            terrainTick = now;
        }
        return terrain;
    }

    @Override
    public void stop(TaskContext c) {
        releaseJourney(c);
        if (mover != null) {
            mover.stop(c);
        }
    }

    @Override
    public String describe() {
        if (leaderRole) {
            return targetName.isBlank() ? "following the leader" : "following the leader " + targetName;
        }
        if (targetCompanion == null) {
            return "following the owner";
        }
        return targetName.isBlank() ? "following a teammate" : "following " + targetName;
    }

    @Override
    public String debugStatus() {
        String gap = Double.isNaN(lastDistance) ? "?" : Double.toString(Math.round(lastDistance * 100.0) / 100.0);
        return (moving ? "moving" : "waiting") + " at " + gap + "/" + stopDistance + ", retry " + retryCooldown
                + (regroupTicks > 0 ? ", regrouping " + regroupTicks : "")
                + (separated ? ", separated" : "") + ", "
                + (mover == null ? "no mover" : mover.debugStatus());
    }

    @Override
    public String resultSummary() {
        if (!failure.isBlank()) return failure;
        return summary.isBlank() ? "stopped following" : summary;
    }

    /**
     * Whether another body follows the same target this task follows. Two leader-role followers share the live
     * leader even when one was built with the resolved leader id and the other with none.
     */
    private boolean followsSameTarget(CompanionEntity sibling) {
        Task active = sibling.currentTask();
        if (!(active instanceof FollowTask follow) || !"follow".equals(active.type())) return false;
        if (follow.leaderRole() != leaderRole) return false;
        if (leaderRole) return true;
        return java.util.Objects.equals(follow.targetCompanion(), targetCompanion);
    }

    /** Ends a role follow cleanly when this companion became the leader and can no longer follow itself. */
    private TaskStatus finish(TaskContext c, String message) {
        failure = "";
        summary = message;
        if (mover != null) {
            mover.stop(c);
        }
        moving = false;
        releaseJourney(c);
        clearFormation();
        return TaskStatus.SUCCESS;
    }

    /** Ends the task truthfully when its followed teammate disappeared, left the dimension or was wrong. */
    private TaskStatus fail(TaskContext c, String message) {
        failure = message;
        if (mover != null) {
            mover.stop(c);
        }
        moving = false;
        releaseJourney(c);
        clearFormation();
        return TaskStatus.FAILED;
    }

    @Override
    public boolean emitsEvents() {
        return !quiet;
    }

    @Override
    public boolean hasTimeout() {
        return false;
    }

    /**
     * A stationary follower is inside its radius or has nothing worth walking to: that is a declared wait with no
     * deadline of its own ({@link #waitingLimitTicks()} stays at its default), ended by the owner moving away.
     */
    @Override
    public int waitingTicks() {
        return idleTicks > 0 ? idleTicks : -1;
    }

    @Override
    public String saveData() {
        // An explicit order must not turn into the quiet default activity after a restart; a checkpoint written
        // before this flag existed carries "" and is read as explicit, which is what it was.
        String mode = quiet ? "quiet" : "loud";
        if (leaderRole) {
            return "v3|" + mode + "|leader";
        }
        return targetCompanion == null ? mode : "v2|" + mode + "|" + targetCompanion;
    }
}
