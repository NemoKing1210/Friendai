package dev.friendai.perception.resource;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.knowledge.ResourceObservation;
import dev.friendai.features.knowledge.search.TargetKind;
import dev.friendai.foundation.spatial.Pos;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** Produces direct block and entity observations from geometrically visible sight lines. */
public final class ResourceObserver {
    public static final int MAX_SIGHT_RADIUS = 128;
    private static final int MAX_ENTITY_SIGHTINGS = 64;
    private static final long ENTITY_SIGHTING_TICKS = 200;
    private static final int MAX_QUEUED_RAYS = 512;
    private static final int MAX_CHANGED_JOBS = 256;
    private static final int MAX_COMPLETED_TARGETS = 512;
    private static final int DEFAULT_RADIUS = 16;
    private static final long SWEEP_INTERVAL = 20;
    private static final int SWEEP_RAYS = 128;
    private static final int NEAR_FACE_CHECKS_PER_AXIS = 8;
    private static final Vec3[] CARDINALS = {
        new Vec3(1, 0, 0), new Vec3(-1, 0, 0), new Vec3(0, 1, 0),
        new Vec3(0, -1, 0), new Vec3(0, 0, 1), new Vec3(0, 0, -1)
    };
    private static final BlockPos[] FACES = {
        new BlockPos(1, 0, 0), new BlockPos(-1, 0, 0), new BlockPos(0, 1, 0),
        new BlockPos(0, -1, 0), new BlockPos(0, 0, 1), new BlockPos(0, 0, -1)
    };
    private static final int[][] NEAR_DIRECTIONS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };

    private final CompanionEntity companion;
    private final IntSupplier observationRadius;
    private final ArrayDeque<PendingRay> queue = new ArrayDeque<>();
    private final Set<BlockPos> queuedTargets = new HashSet<>();
    private final Map<Long, TargetResult> completedTargets = new LinkedHashMap<>();
    private final Map<UUID, EntitySighting> entitySightings = new LinkedHashMap<>();
    private String dimension;
    private UUID owner;
    private long nextSweep = Long.MIN_VALUE;
    private Vec3 lastSweepEye;
    private long coneSweep;
    private boolean entitySweepPending;
    private int changedQueued;
    private long nextTargetRequest = 1;

    public ResourceObserver(CompanionEntity companion) {
        this(companion, () -> DEFAULT_RADIUS);
    }

    public ResourceObserver(CompanionEntity companion, IntSupplier observationRadius) {
        this.companion = companion;
        this.observationRadius = observationRadius;
        this.dimension = dimension();
        this.owner = companion.ownerUuid();
    }

    /** Schedules a deterministic, viewpoint-based sweep at most once per second. */
    public int scheduleSweep(long tick) {
        return scheduleSweep(tick, null);
    }

    /**
     * Schedules the passive sweep and, when a search is running, a bounded set of target-directed attention rays
     * along the horizon and treeline so a family search looks where its target lives first.
     */
    public int scheduleSweep(long tick, @Nullable TargetKind target) {
        if (!activeLevel()) return 0;
        Vec3 eye = companion.getEyePosition();
        // Sweep rays are valid only within two blocks of their source. A moving follower can
        // otherwise spend most of every sweep discarding stale rays and wait another second
        // before scheduling checks from its new viewpoint. A targeted ray — a block the companion
        // broke or asks about — is re-aimed from the current eye instead, and the face a dig just
        // opened is exactly the evidence that must not be swept away with the old sweep.
        if (lastSweepEye != null && lastSweepEye.distanceToSqr(eye) > 4.0) {
            dropSweepRays();
            nextSweep = Long.MIN_VALUE;
        }
        if (tick < nextSweep) return 0;
        // A sweep is a fresh aim from where the companion stands now, so a second batch only queues behind the
        // first one and re-aims its leftovers later. A busy server drains a sweep slower than the interval, and
        // stacking them fills the whole queue with rays from an old viewpoint: the evidence a task waits for then
        // arrives seconds late or not at all. Wait for the sweep in flight instead.
        if (sweepInFlight()) {
            nextSweep = tick + SWEEP_INTERVAL;
            return 0;
        }
        nextSweep = tick + SWEEP_INTERVAL;
        lastSweepEye = eye;
        BlockPos center = BlockPos.containing(eye);
        BlockPos foot = companion.blockPosition();
        int scheduled = 0;
        double reach = sightRadius();
        // Cardinal rays are the shortest route to current surface evidence, so put them
        // ahead of the broad scan while keeping the scan itself in FIFO order.
        for (Vec3 direction : CARDINALS)
            if (enqueue(eye, eye.add(direction.scale(reach)), null, false, false, true)) scheduled++;
        if (target != null) scheduled += scheduleAttention(eye, foot, reach, target, tick);
        for (Vec3 endpoint : VisionCone.endpoints(companion, eye, reach, ++coneSweep)) {
            if (enqueueCone(eye, endpoint, null)) scheduled++;
        }
        entitySweepPending = true;
        // Aim a bounded set of near-field checks at geometric face centers. These targets are
        // selected without reading block identity; ResourceSight emits a block only when it is
        // the first visible obstruction on the ray.
        for (int distance = 1; distance <= NEAR_FACE_CHECKS_PER_AXIS; distance++) {
            if (inspectTarget(center.offset(distance, 0, 0), false, true)) scheduled++;
            if (inspectTarget(center.offset(-distance, 0, 0), false, true)) scheduled++;
            if (inspectTarget(center.offset(0, 0, distance), false, true)) scheduled++;
            if (inspectTarget(center.offset(0, 0, -distance), false, true)) scheduled++;
        }
        // Trunks are taller than the eye line: inspect the first three body heights and the diagonals so a tree
        // standing beside the companion is not missed by horizontal rays alone.
        for (int dy = 0; dy <= 2; dy++) {
            BlockPos level = foot.above(dy);
            for (int[] direction : NEAR_DIRECTIONS) {
                if (inspectTarget(level.offset(direction[0] * 3, 0, direction[1] * 3), false, true)) scheduled++;
            }
        }
        // A short fan in the facing direction catches the surface the companion is walking toward.
        Direction facing = companion.getDirection();
        int forwardX = facing.getStepX();
        int forwardZ = facing.getStepZ();
        int sideX = -forwardZ;
        int sideZ = forwardX;
        for (int dy = 0; dy <= 1; dy++) {
            for (int lateral : new int[] {-1, 1}) {
                for (int distance : new int[] {3, 5}) {
                    if (inspectTarget(
                            foot.above(dy)
                                    .offset(
                                            forwardX * distance + sideX * lateral,
                                            0,
                                            forwardZ * distance + sideZ * lateral),
                            false,
                            true)) scheduled++;
                }
            }
        }
        double rotation = ((companion.getId() * 0.6180339887498949 + tick * 0.017) % 1.0) * Math.PI * 2.0;
        double golden = Math.PI * (3.0 - Math.sqrt(5.0));
        int sphericalRays =
                SWEEP_RAYS - CARDINALS.length - 4 * NEAR_FACE_CHECKS_PER_AXIS - NEAR_DIRECTIONS.length * 3 - 8;
        for (int i = 0; i < sphericalRays; i++) {
            double y = 1.0 - 2.0 * (i + 0.5) / sphericalRays;
            double ring = Math.sqrt(Math.max(0.0, 1.0 - y * y));
            double angle = i * golden + rotation;
            Vec3 direction = new Vec3(Math.cos(angle) * ring, y, Math.sin(angle) * ring);
            if (enqueue(eye, eye.add(direction.scale(reach)), null, false, false, true)) scheduled++;
        }
        return scheduled;
    }

    /**
     * A bounded fan of target-directed attention rays over candidate regions: horizontal horizon rays at eye level
     * and treeline rays a few blocks higher, evenly spaced (12 headings) and rotated per companion and tick so two
     * standing companions do not repeat the same gaze. Block-family searches (logs, plants, crops) get both bands,
     * other targets the horizon band. Every ray is an ordinary sight ray charged against the shared scheduler budget.
     */
    private int scheduleAttention(Vec3 eye, BlockPos foot, double reach, TargetKind target, long tick) {
        boolean canopy = target instanceof TargetKind.BlockFamily;
        int headings = 12;
        int scheduled = 0;
        double offset = ((companion.getId() * 0.6180339887498949 + tick * 0.017) % 1.0) * Math.PI * 2.0;
        for (int i = 0; i < headings; i++) {
            double angle = offset + i * (Math.PI * 2.0 / headings);
            double dx = Math.cos(angle);
            double dz = Math.sin(angle);
            if (enqueue(
                    eye,
                    new Vec3(eye.x + dx * reach, foot.getY() + 1.5, eye.z + dz * reach),
                    null,
                    false,
                    true,
                    true)) {
                scheduled++;
            }
            if (canopy
                    && enqueue(
                            eye,
                            new Vec3(eye.x + dx * reach, foot.getY() + 5.0, eye.z + dz * reach),
                            null,
                            false,
                            true,
                            true)) {
                scheduled++;
            }
        }
        return scheduled;
    }

    /** Whether rays of an earlier passive sweep are still queued, so a new sweep would only stack behind them. */
    private boolean sweepInFlight() {
        for (PendingRay ray : queue) {
            if (ray.sweep) return true;
        }
        return false;
    }

    /**
     * Schedules inspection after a block change; the changed block and its six neighbors are candidates. A crowded
     * server drains the passive sweep slowly enough that the queue stays full, and the face a dig just exposed is the
     * evidence the task is waiting for, so it displaces the backlog instead of being dropped behind it.
     */
    public void changed(BlockPos pos) {
        if (!activeLevel() || changedQueued >= MAX_CHANGED_JOBS) return;
        inspectTarget(pos, true);
        for (BlockPos face : FACES) {
            if (changedQueued >= MAX_CHANGED_JOBS) break;
            inspectTarget(pos.offset(face), true);
        }
    }

    /** Focuses a direct observation on a position without reading its block identity. */
    public void inspect(BlockPos pos) {
        inspectForVerification(pos);
    }

    /** Queues a focused exact-position sight request and returns its bounded result identity. */
    public long inspectForVerification(BlockPos pos) {
        if (!activeLevel()) return 0L;
        BlockPos key = pos.immutable();
        if (queuedTargets.contains(key)) {
            PendingRay pending = queue.stream()
                    .filter(ray -> key.equals(ray.target))
                    .findFirst()
                    .orElse(null);
            if (pending != null) {
                if (pending.requestId > 0) {
                    queue.remove(pending);
                    queue.addFirst(pending);
                    return pending.requestId;
                }
                queue.remove(pending);
                forgetTarget(pending);
            } else {
                return 0L;
            }
        }
        // Explicit verification must not be starved behind a full passive sweep queue.
        long requestId = nextTargetRequest++;
        if (!inspectTarget(key, false, false, requestId)) return 0L;
        queue.addFirst(queue.removeLast());
        return requestId;
    }

    /** The result for one exact-position request, or null until its current-viewpoint ray completed. */
    public TargetResult targetResult(long requestId) {
        return completedTargets.get(requestId);
    }

    /**
     * Evicts the most recently queued ray so a targeted check always fits. The passive sweep re-aims itself from the
     * current viewpoint every interval, while a targeted ray is the only copy of the evidence a task asked for; the
     * rays at the head are the ones that already had work spent on them.
     */
    private void makeRoom() {
        while (queue.size() >= MAX_QUEUED_RAYS) forgetTarget(queue.removeLast());
    }

    private boolean inspectTarget(BlockPos target, boolean changed) {
        return inspectTarget(target, changed, false, 0L);
    }

    private boolean inspectTarget(BlockPos target, boolean changed, boolean sweep) {
        return inspectTarget(target, changed, sweep, 0L);
    }

    private boolean inspectTarget(BlockPos target, boolean changed, boolean sweep, long requestId) {
        BlockPos key = target.immutable();
        double radius = sightRadius();
        if (companion.getEyePosition().distanceToSqr(Vec3.atCenterOf(key)) > radius * radius) return false;
        if (queuedTargets.contains(key)) return false;
        if (changed && changedQueued >= MAX_CHANGED_JOBS) return false;
        makeRoom();
        if (queue.size() >= MAX_QUEUED_RAYS || !queuedTargets.add(key)) return false;
        Vec3 eye = companion.getEyePosition();
        // Aim at the target's center; the visibility job verifies that it is the first opaque hit.
        PendingRay ray = new PendingRay(eye, Vec3.atCenterOf(key), key, changed, dimension, sweep, requestId);
        if (changed) {
            changedQueued++;
            queue.addFirst(ray);
        } else queue.addLast(ray);
        return true;
    }

    private boolean enqueue(Vec3 from, Vec3 to, BlockPos target, boolean changed, boolean focused, boolean sweep) {
        if (queue.size() >= MAX_QUEUED_RAYS) return false;
        if (target != null && !queuedTargets.add(target.immutable())) return false;
        PendingRay ray =
                new PendingRay(from, to, target == null ? null : target.immutable(), changed, dimension, sweep, 0L);
        if (focused) queue.addFirst(ray);
        else queue.addLast(ray);
        return true;
    }

    private boolean enqueueCone(Vec3 eye, Vec3 endpoint, @Nullable UUID entity) {
        if (queue.size() >= MAX_QUEUED_RAYS) return false;
        PendingRay ray = new PendingRay(eye, endpoint, null, false, dimension, true, 0);
        ray.cone = true;
        ray.entity = entity;
        if (entity != null) queue.addFirst(ray);
        else queue.addLast(ray);
        return true;
    }

    private void scheduleEntityVision(ServerLevel level, Vec3 eye, long tick) {
        for (LivingEntity entity : VisionCone.entities(level, companion, eye, sightRadius(), candidate -> {
            EntitySighting previous = entitySightings.get(candidate.getUUID());
            return previous == null || tick - previous.observedTick() >= SWEEP_INTERVAL;
        })) {
            enqueueCone(eye, entity.getBoundingBox().getCenter(), entity.getUUID());
        }
    }

    private void recordEntity(ServerLevel level, PendingRay ray, long tick) {
        if (!ray.job.reachedEnd()
                || !(level.getEntity(ray.entity) instanceof LivingEntity entity)
                || !entity.isAlive()
                || entity.isInvisible()
                || entity.getBoundingBox().getCenter().distanceToSqr(ray.end) > 0.25) return;
        entitySightings.remove(ray.entity);
        entitySightings.put(
                ray.entity,
                new EntitySighting(
                        ray.entity,
                        BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString(),
                        BlockPos.containing(ray.end),
                        tick));
        if (entitySightings.size() > MAX_ENTITY_SIGHTINGS) {
            entitySightings.remove(entitySightings.keySet().iterator().next());
        }
    }

    /** Last observed positions of living entities in the current owner and dimension, in sighting order. */
    public List<EntitySighting> recentEntitySightings(long tick) {
        if (entitySightings.isEmpty() || !refreshIdentity()) return List.of();
        return entitySightings.values().stream()
                .filter(sighting ->
                        tick >= sighting.observedTick() && tick - sighting.observedTick() <= ENTITY_SIGHTING_TICKS)
                .toList();
    }

    public int queuedJobs() {
        return queue.size();
    }

    /** Whether a targeted check of this position is queued; for diagnostics and tests. */
    public boolean queued(BlockPos pos) {
        return queuedTargets.contains(pos.immutable());
    }

    /**
     * The configured sight range, bounded to what the per-tick ray/cell budget can afford (4 to 128 blocks). The
     * distance a search may cover is decided by the search's own radius, so a wider sight is not silently cut back to
     * the old 64-block cap; the shared {@code ObservationScheduler} budget still bounds the work done each tick.
     */
    public int sightRadius() {
        return Math.clamp(observationRadius.getAsInt(), 4, MAX_SIGHT_RADIUS);
    }

    public ObservationBatch tick(int rayBudget, int cellBudget, long deadlineNanos) {
        if (!refreshIdentity() || rayBudget <= 0 || cellBudget <= 0) {
            return new ObservationBatch(List.of(), List.of(), 0, 0, queue.size());
        }
        List<ResourceObservation> observations = new ArrayList<>();
        List<CaveEntranceObservation> caveEntrances = new ArrayList<>();
        Set<ResourceObservation.Location> emitted = new HashSet<>();
        int rays = 0;
        int cells = 0;
        boolean attemptedWork = false;
        int reach = sightRadius();
        ServerLevel level = (ServerLevel) companion.level();
        while (!queue.isEmpty()
                && rays < rayBudget
                && cells < cellBudget
                && (!attemptedWork || System.nanoTime() < deadlineNanos)) {
            PendingRay pending = queue.peekFirst();
            Vec3 eye = companion.getEyePosition();
            if (pending.dimension == null
                    || !pending.dimension.equals(dimension)
                    || (pending.cone
                            && !VisionCone.contains(
                                    VisionCone.look(companion), pending.end.subtract(pending.origin), reach))) {
                queue.removeFirst();
                forgetTarget(pending);
                continue;
            }
            if (pending.origin.distanceToSqr(eye) > 4.0) {
                // The companion walked away from where it queued this ray. A cell it dug open is exactly what it must
                // not lose sight of, so aim the same ray from where it stands now; only a cell that left the
                // observation radius is dropped.
                if (pending.target == null || eye.distanceToSqr(Vec3.atCenterOf(pending.target)) > reach * reach) {
                    queue.removeFirst();
                    forgetTarget(pending);
                    continue;
                }
                queue.removeFirst();
                queue.addFirst(new PendingRay(
                        eye,
                        pending.end,
                        pending.target,
                        pending.changed,
                        pending.dimension,
                        pending.sweep,
                        pending.requestId));
                continue;
            }
            if (pending.job == null) {
                pending.job = ResourceSight.rayTo(level, pending.origin, pending.end, pending.target);
            }
            int allowance = Math.max(0, cellBudget - cells);
            ResourceSight.Outcome outcome = pending.job.step(allowance);
            attemptedWork = true;
            cells += pending.job.visitedCellsLastStep();
            if (outcome == ResourceSight.Outcome.PENDING) break;
            queue.removeFirst();
            rays++;
            forgetTarget(pending);
            boolean fromHere = pending.origin.distanceToSqr(companion.getEyePosition()) <= 4.0;
            if (pending.cone && fromHere) {
                long tick = level.getServer().overworld().getGameTime();
                if (pending.entity != null) {
                    recordEntity(level, pending, tick);
                    continue;
                }
                if (entitySweepPending && System.nanoTime() < deadlineNanos) {
                    entitySweepPending = false;
                    scheduleEntityVision(level, eye, tick);
                }
            }
            if (pending.requestId > 0 && fromHere) {
                String blockId = "";
                if (outcome == ResourceSight.Outcome.VISIBLE && pending.job.hitBlock() != null) {
                    blockId = BuiltInRegistries.BLOCK
                            .getKey(((ServerLevel) companion.level())
                                    .getBlockState(pending.job.hitBlock())
                                    .getBlock())
                            .toString();
                }
                completedTargets.put(pending.requestId, new TargetResult(outcome, blockId));
                while (completedTargets.size() > MAX_COMPLETED_TARGETS) {
                    completedTargets.remove(completedTargets.keySet().iterator().next());
                }
            }
            if (fromHere) {
                // Thin blocks the ray passed on its way are seen whether or not it then met an opaque block.
                for (BlockPos seen : pending.job.glimpsed()) {
                    record(seen, observations, emitted);
                }
            }
            if (outcome == ResourceSight.Outcome.VISIBLE && fromHere) {
                BlockPos hit = pending.job.hitBlock();
                if (hit != null) {
                    long observedTick = record(hit, observations, emitted);
                    if (pending.job.unobstructedOpenCorridor()) {
                        List<Pos> openCells = pending.job.openAirCells().stream()
                                .map(cell -> new Pos(cell.getX(), cell.getY(), cell.getZ()))
                                .toList();
                        BlockPos eyeCell = BlockPos.containing(pending.origin);
                        CaveEntranceDetector.detect(
                                        openCells,
                                        new Pos(eyeCell.getX(), eyeCell.getY(), eyeCell.getZ()),
                                        new Pos(hit.getX(), hit.getY(), hit.getZ()))
                                .ifPresent(entrance -> caveEntrances.add(new CaveEntranceObservation(
                                        dimension,
                                        entrance.approach(),
                                        entrance.opening(),
                                        entrance.interior(),
                                        observedTick)));
                    }
                }
            }
        }
        return new ObservationBatch(List.copyOf(observations), List.copyOf(caveEntrances), rays, cells, queue.size());
    }

    /** Adds one sighting of the block at {@code pos} unless this batch already has it; returns the observed tick. */
    private long record(
            BlockPos pos, List<ResourceObservation> observations, Set<ResourceObservation.Location> emitted) {
        ServerLevel level = (ServerLevel) companion.level();
        long observedTick = level.getServer().overworld().getGameTime();
        ResourceObservation.Location location =
                new ResourceObservation.Location(dimension, new Pos(pos.getX(), pos.getY(), pos.getZ()));
        if (emitted.add(location)) {
            String blockId = BuiltInRegistries.BLOCK
                    .getKey(level.getBlockState(pos).getBlock())
                    .toString();
            BlockPos viewpoint = companion.blockPosition();
            observations.add(new ResourceObservation(
                    blockId, location, new Pos(viewpoint.getX(), viewpoint.getY(), viewpoint.getZ()), observedTick));
        }
        return observedTick;
    }

    private void forgetTarget(PendingRay ray) {
        if (ray.target != null) queuedTargets.remove(ray.target);
        if (ray.changed) changedQueued = Math.max(0, changedQueued - 1);
    }

    private void clearQueue() {
        queue.clear();
        queuedTargets.clear();
        completedTargets.clear();
        entitySightings.clear();
        entitySweepPending = false;
        changedQueued = 0;
    }

    /**
     * Drops the previous sweep: the next one aims the same directions from the new viewpoint. Rays a task asked for
     * are kept and re-aimed when they reach the head.
     */
    private void dropSweepRays() {
        Iterator<PendingRay> rays = queue.iterator();
        while (rays.hasNext()) {
            PendingRay ray = rays.next();
            if (ray.sweep && ray.target == null) {
                rays.remove();
                forgetTarget(ray);
            }
        }
    }

    private boolean refreshIdentity() {
        if (!activeLevel()) return false;
        String currentDimension = dimension();
        UUID currentOwner = companion.ownerUuid();
        if (!currentDimension.equals(dimension) || !java.util.Objects.equals(currentOwner, owner)) {
            clearQueue();
            dimension = currentDimension;
            owner = currentOwner;
            nextSweep = Long.MIN_VALUE;
            lastSweepEye = null;
        }
        return true;
    }

    private String dimension() {
        return companion.level() instanceof ServerLevel level
                ? level.dimension().identifier().toString()
                : "";
    }

    private boolean activeLevel() {
        return companion.level() instanceof ServerLevel && !companion.isRemoved();
    }

    private static final class PendingRay {
        final Vec3 origin;
        final Vec3 end;
        final BlockPos target;
        final boolean changed;
        /** Passively scheduled by a sweep, so a later sweep supersedes it instead of queueing behind it. */
        final boolean sweep;

        final long requestId;

        final String dimension;
        boolean cone;
        UUID entity;
        ResourceSight.Job job;

        PendingRay(
                Vec3 origin,
                Vec3 end,
                BlockPos target,
                boolean changed,
                String dimension,
                boolean sweep,
                long requestId) {
            this.origin = origin;
            this.end = end;
            this.target = target;
            this.changed = changed;
            this.dimension = dimension;
            this.sweep = sweep;
            this.requestId = requestId;
        }
    }

    public record ObservationBatch(
            List<ResourceObservation> observations,
            List<CaveEntranceObservation> caveEntrances,
            int raysCompleted,
            int cellsVisited,
            int queuedRemaining) {}

    public record EntitySighting(UUID entity, String entityId, BlockPos position, long observedTick) {}

    public record TargetResult(ResourceSight.Outcome outcome, String blockId) {
        public TargetResult {
            outcome = outcome == null ? ResourceSight.Outcome.PENDING : outcome;
            blockId = blockId == null ? "" : blockId;
        }
    }
}
