package dev.friendai.entity;

import dev.friendai.features.memory.CompanionDescription;
import dev.friendai.features.memory.PersonaPresets;
import dev.friendai.features.navigation.minecraft.task.FollowTask;
import dev.friendai.features.survival.DeathRecord;
import dev.friendai.features.survival.minecraft.task.SleepTask;
import dev.friendai.foundation.companion.CompanionCreationPolicy;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.companion.CompanionName;
import dev.friendai.foundation.companion.CompanionRoster;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Keeps track of loaded companions.
 *
 * <p>A world may hold several companions per owner. Every loaded body is indexed by its logical
 * {@link CompanionId}; the owner-keyed lookup stays as a compatibility adapter that always resolves the owner's
 * stable primary, so the legacy commands, packets and services keep their meaning while the roster is the
 * authority for who exists.
 */
public final class CompanionManager {
    public interface Listener {
        /**
         * One body left the world. {@code id} names the logical companion that went away; owner-wide listeners that
         * do not care about siblings may ignore it, while a per-companion session uses it to drop exactly its own
         * brain and keep its siblings' work.
         */
        void onRemoved(UUID owner, CompanionId id);

        /** Compatibility for an owner-wide listener; the default forwards to the identity-aware form. */
        default void onRemoved(UUID owner) {
            onRemoved(owner, null);
        }
    }

    private static final Map<MinecraftServer, CompanionManager> INSTANCES = new WeakHashMap<>();
    /** Furnaces and station leases are not saved by the entity; they cross a death in this session only. */
    private record TransientCarry(
            List<dev.friendai.features.cooking.minecraft.FurnaceJob> furnaces,
            List<dev.friendai.features.crafting.StationLease.Kept> leases) {}

    private final MinecraftServer server;
    private ServerRuntime runtime;
    /** Every loaded body, by its permanent logical identity. */
    private final Map<CompanionId, CompanionEntity> byId = new HashMap<>();
    /** Owner to the bodies currently loaded for them, for the owner-wide and primary lookups. */
    private final Map<UUID, java.util.Set<CompanionId>> loadedByOwner = new HashMap<>();
    /** Sorted live membership reused across follower and crew ticks; invalidated by every membership change. */
    private final Map<UUID, List<CompanionEntity>> loadedView = new HashMap<>();

    private final Map<UUID, java.util.List<UUID>> pendingDeaths = new HashMap<>();
    /** The identity each dead body carried, so its replacement is spawned under the same one. */
    private final Map<UUID, CompanionId> dyingIdentities = new HashMap<>();
    /** Test seam: the next respawn attempt of this identity refuses to build a body, so a failure path can run. */
    private final java.util.Set<CompanionId> failNextRespawn = new java.util.HashSet<>();

    private final Map<CompanionId, TransientCarry> transientCarry = new HashMap<>();
    private final List<Listener> listeners = new ArrayList<>();

    private CompanionManager(MinecraftServer server) {
        this.server = server;
    }

    public static synchronized CompanionManager get(MinecraftServer server) {
        return INSTANCES.computeIfAbsent(server, CompanionManager::new);
    }
    /** Detaches this server's owner-thread index after runtime shutdown. */
    public static synchronized void close(MinecraftServer server) {
        INSTANCES.remove(server);
    }

    public void attachRuntime(ServerRuntime runtime) {
        ServerRuntime attached = java.util.Objects.requireNonNull(runtime, "runtime");
        if (attached.server() != server) {
            throw new IllegalArgumentException("companion manager and runtime belong to different servers");
        }
        if (this.runtime != null && this.runtime != attached) {
            throw new IllegalStateException("companion manager already belongs to another runtime");
        }
        this.runtime = attached;
    }

    private ServerRuntime runtime() {
        if (runtime == null) throw new IllegalStateException("companion manager has no server runtime");
        return runtime;
    }

    /**
     * Legacy owner-keyed lookup: the owner's stable primary body, when it is loaded. A sibling is never substituted
     * for it, and a caller that names a specific companion must resolve it by {@link CompanionId}.
     */
    public Optional<CompanionEntity> find(UUID owner) {
        return primaryId(owner).flatMap(this::findById).filter(e -> !e.isRemoved());
    }

    /** The loaded body of one logical companion, when it exists and has not been removed. */
    public Optional<CompanionEntity> findById(CompanionId id) {
        return Optional.ofNullable(byId.get(id)).filter(e -> !e.isRemoved());
    }

    /** Every loaded body of one owner, including siblings, in creation order when the roster knows them. */
    public List<CompanionEntity> loadedForOwner(UUID owner) {
        java.util.Set<CompanionId> ids = loadedByOwner.get(owner);
        if (ids == null || ids.isEmpty()) {
            loadedView.remove(owner);
            return List.of();
        }
        List<CompanionEntity> cached = loadedView.get(owner);
        if (cached != null) {
            boolean stale = false;
            for (CompanionEntity body : cached) {
                if (body == null || body.isRemoved()) {
                    stale = true;
                    break;
                }
            }
            if (!stale) return cached;
        }
        List<CompanionEntity> bodies = new ArrayList<>(ids.size());
        for (CompanionId id : ids) {
            CompanionEntity body = byId.get(id);
            if (body != null && !body.isRemoved()) {
                bodies.add(body);
            }
        }
        bodies.sort(java.util.Comparator.comparingLong(this::creationOrderOf));
        List<CompanionEntity> view = List.copyOf(bodies);
        loadedView.put(owner, view);
        return view;
    }

    private void invalidateLoaded(UUID owner) {
        loadedView.remove(owner);
    }

    /**
     * The owner's stable primary identity from the roster; empty when the owner has no live slot.
     *
     * <p>A world that predates the roster has live bodies and no roster row yet. Rather than inventing an identity
     * here — which would let a load callback mint a second primary — it is imported from the one loaded body under
     * the deterministic legacy identity, the same identity that body's own save carries.
     */
    public Optional<CompanionId> primaryId(UUID owner) {
        Optional<CompanionId> primary = roster().roster().primaryId(owner);
        if (primary.isPresent()) {
            return primary;
        }
        for (CompanionEntity body : loadedForOwner(owner)) {
            CompanionId id = body.companionId().orElse(null);
            if (id != null) {
                roster().ensurePublished(owner, id, body.getUUID(), displayNameOf(body));
                return Optional.of(id);
            }
        }
        return Optional.empty();
    }

    /** Loaded companions that have not been removed. */
    public List<CompanionEntity> all() {
        return byId.values().stream().filter(e -> !e.isRemoved()).toList();
    }

    /**
     * Indexes a loaded companion under its logical identity.
     *
     * <p>The same body may be registered twice (a chunk reload, a duplicate load notification); that is idempotent.
     * A second different body claiming an identity that already has a live one keeps its own entity but is not
     * indexed under that identity: only the body a registry admitted may be bound to it.
     */
    public void register(CompanionEntity entity) {
        UUID owner = entity.ownerUuid();
        CompanionId id = entity.companionId().orElse(null);
        if (owner == null || id == null) {
            return;
        }
        CompanionEntity existing = byId.get(id);
        // A load callback from a body other than the one a death is waiting to replace only clears that entry: a
        // sibling still waiting for its own replacement keeps its pending entry, so two deaths of one owner cannot
        // cancel each other. The entity still indexes normally; the roster and the caller decide what it may do.
        java.util.List<UUID> dying = pendingDeaths.get(owner);
        if (dying != null && dying.remove(entity.getUUID()) && dying.isEmpty()) {
            pendingDeaths.remove(owner);
        }
        if (existing != null && existing != entity && !existing.isRemoved()) {
            // The rejected body is not bound to this identity, but it is still a live entity; give it a fresh
            // identity so it stays traceable and can be dismissed. The admitted body keeps the binding. The fresh
            // identity is indexed too: a body that loads twice next to its admitted twin would otherwise be found
            // by nothing, and every owner-wide sweep would miss it.
            CompanionId fresh = CompanionId.create();
            entity.bindCompanionId(fresh);
            entity.syncCreativeModePreference();
            entity.syncOutlinePreference();
            byId.put(fresh, entity);
            loadedByOwner
                    .computeIfAbsent(owner, ignored -> new java.util.LinkedHashSet<>())
                    .add(fresh);
            invalidateLoaded(owner);
            // A second body that loads beside a live one under the same identity is still a real body in the world:
            // it is indexed, and it gets a row so the owner can see it in the menu and dismiss it. Publishing under
            // the fresh identity is stable — the identity is saved with the body, so its next load finds its own row
            // instead of inventing another. When its name would take the live body's address, the roster gives it one
            // of its own and the body wears it, so the tab and the name tag agree and the live companion keeps its
            // orders.
            roster().ensurePublished(owner, fresh, entity.getUUID(), displayNameOf(entity));
            roster().roster()
                    .entry(fresh)
                    .map(CompanionRoster.Entry::name)
                    .filter(name -> !name.equals(displayNameOf(entity)))
                    .ifPresent(name -> CompanionRenamer.applyToBody(entity, name));
            applyLeaderFlag(entity, owner);
            return;
        }
        entity.syncCreativeModePreference();
        entity.syncOutlinePreference();
        byId.put(id, entity);
        loadedByOwner
                .computeIfAbsent(owner, ignored -> new java.util.LinkedHashSet<>())
                .add(id);
        invalidateLoaded(owner);
        // A body's own save may predate the roster: publish it so the identity has a roster row and can be found.
        roster().ensurePublished(owner, id, entity.getUUID(), displayNameOf(entity));
        applyLeaderFlag(entity, owner);
        if (existing != entity) runtime().skinHandler().restore(entity);
        if (entity.hasCustomName()) {
            // Saves made before the name tag was shown carry a name but not the visible flag.
            entity.setCustomNameVisible(true);
        }
        // The execution pause is per owner: an offline owner suspends every body, but one body going away must not
        // suspend its siblings.
        if (server.getPlayerList().getPlayer(owner) == null)
            entity.executionCoordinator().suspend();
        else entity.executionCoordinator().resume();
        runtime().coordination().onCompanionLoaded(owner);
    }

    public void unregister(CompanionEntity entity) {
        UUID owner = entity.ownerUuid();
        CompanionId id = entity.companionId().orElse(null);
        if (id == null || byId.get(id) != entity) {
            return;
        }
        byId.remove(id);
        java.util.Set<CompanionId> siblings = loadedByOwner.get(owner);
        if (siblings != null) {
            siblings.remove(id);
            if (siblings.isEmpty()) {
                loadedByOwner.remove(owner);
            }
            invalidateLoaded(owner);
        }
        runtime().skinHandler().onRemoved(entity);
        new ArrayList<>(listeners).forEach(l -> l.onRemoved(owner, id));
    }

    /** The roster store this manager reads and writes through; the world save is its durable record. */
    public dev.friendai.entity.CompanionRosterData roster() {
        return CompanionRosterData.get(server);
    }

    private long creationOrderOf(CompanionEntity body) {
        CompanionId id = body.companionId().orElse(null);
        if (id == null) {
            return Long.MAX_VALUE;
        }
        return roster().roster()
                .entry(id)
                .map(dev.friendai.foundation.companion.CompanionRoster.Entry::creationOrder)
                .orElse(Long.MAX_VALUE);
    }

    private static String displayNameOf(CompanionEntity entity) {
        return entity.hasCustomName() ? entity.getCustomName().getString() : "";
    }

    /** Copies the roster's leader selection into the synced flag of every loaded body of the owner. */
    private void syncLeaderFlags(UUID owner) {
        for (CompanionEntity body : loadedForOwner(owner)) {
            applyLeaderFlag(body, owner);
        }
    }

    private void applyLeaderFlag(CompanionEntity body, UUID owner) {
        CompanionId id = body.companionId().orElse(null);
        body.setLeader(id != null && roster().roster().primaryId(owner).equals(Optional.of(id)));
    }

    public void addListener(Listener listener) {
        listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }
    /** Called only from the entity's actual death path; removals and unloads do not qualify. */
    public void onDeath(
            CompanionEntity companion,
            ServerLevel level,
            DamageSource source,
            List<CompanionEntity.DeathDrop> dropped) {
        UUID owner = companion.ownerUuid();
        CompanionId id = companion.companionId().orElse(null);
        if (owner == null || id == null) {
            return;
        }
        CompanionCarryData.get(server).record(id, companion.captureCarry(), deathOf(companion, level, source, dropped));
        transientCarry.put(
                id,
                new TransientCarry(
                        companion.furnaceJobs().all(), companion.stationLease().snapshot()));
        dyingIdentities.put(companion.getUUID(), id);
        pendingDeaths.computeIfAbsent(owner, ignored -> new ArrayList<>()).add(companion.getUUID());
    }

    private DeathRecord deathOf(
            CompanionEntity companion,
            ServerLevel level,
            DamageSource source,
            List<CompanionEntity.DeathDrop> dropped) {
        BlockPos pos = companion.blockPosition();
        Entity attacker = source.getEntity();
        String killer = attacker == null ? "" : attacker.getName().getString();
        List<UUID> entities = new ArrayList<>(dropped.size());
        List<String> stacks = new ArrayList<>(dropped.size());
        for (CompanionEntity.DeathDrop drop : dropped) {
            if (drop.entity() != null) {
                entities.add(drop.entity());
            }
            stacks.add(drop.stack());
        }
        DeathRecord.Drops drops = new DeathRecord.Drops(entities, stacks, unrecoverableSpot(level, pos, source));
        return new DeathRecord(
                level.dimension().identifier().getPath(),
                pos.getX(),
                pos.getY(),
                pos.getZ(),
                source.getMsgId(),
                killer,
                level.getGameTime(),
                drops,
                respawnPointOf(companion.ownerUuid(), companion.companionId().orElse(null), level));
    }

    /**
     * Lava, fire and the void destroy the drops before anyone can walk back: the stacks are still remembered, but the
     * recovery is not promised a trip that cannot succeed.
     */
    private static boolean unrecoverableSpot(ServerLevel level, BlockPos pos, DamageSource source) {
        if (source.is(DamageTypes.FELL_OUT_OF_WORLD) || pos.getY() < level.getMinY()) {
            return true;
        }
        BlockState state = level.getBlockState(pos);
        return level.getFluidState(pos).is(FluidTags.LAVA) || state.is(Blocks.FIRE) || state.is(Blocks.LAVA);
    }

    /** The checkpoint respawn will use, recorded at death so the prompt can say where the body came back. */
    private DeathRecord.Respawn respawnPointOf(
            @Nullable UUID owner, @Nullable CompanionId identity, ServerLevel level) {
        if (owner == null) {
            return null;
        }
        return runtime()
                .companionLife()
                .respawnPoint(owner, identity)
                .map(point -> new DeathRecord.Respawn(
                        point.dimension().identifier().getPath(),
                        point.bed().getX(),
                        point.bed().getY(),
                        point.bed().getZ()))
                .orElse(null);
    }
    /** Replaces eligible dead companions after their entity-unload callback has removed the old index entry. */
    public void tick() {
        CompanionLifeData life = runtime().companionLife();
        for (Map.Entry<UUID, java.util.List<UUID>> entry : new ArrayList<>(pendingDeaths.entrySet())) {
            UUID owner = entry.getKey();
            for (UUID dyingEntity : new ArrayList<>(entry.getValue())) {
                // Look the dead body up by its vanilla entity id across every loaded body of the owner, so a sibling
                // that is still alive does not cancel the respawn of the one that died.
                CompanionEntity indexed = null;
                for (CompanionEntity body : loadedForOwner(owner)) {
                    if (body.getUUID().equals(dyingEntity)) {
                        indexed = body;
                        break;
                    }
                }
                if (indexed != null && !indexed.isRemoved()) {
                    continue;
                }
                if (server.isHardcore() || !life.autoRespawn(owner)) {
                    // The carry stays in CompanionCarryData: the owner's next summon restores it.
                    entry.getValue().remove(dyingEntity);
                    continue;
                }
                // The identity of the body that died is what the replacement must keep; the primary of the owner is
                // only the legacy fallback for a death recorded before identities were saved, so an attempt that
                // fails must leave the remembered identity in place for the next one.
                CompanionId identity = identityOf(owner, dyingEntity);
                if (respawn(owner, identity, life)) {
                    entry.getValue().remove(dyingEntity);
                    dyingIdentities.remove(dyingEntity);
                }
            }
            if (entry.getValue().isEmpty()) {
                pendingDeaths.remove(owner);
            }
        }
    }

    /** The identity each dead body carried, so its replacement is spawned under the same one. */
    private CompanionId identityOf(UUID owner, UUID body) {
        CompanionId remembered = dyingIdentities.get(body);
        if (remembered != null) {
            return remembered;
        }
        return roster().roster().primaryId(owner).orElseGet(() -> CompanionId.legacy(owner));
    }

    /**
     * Makes the next respawn attempt of {@code identity} refuse to build a body, so a test can exercise the failure
     * path without a world that happens to have no room. Test support only.
     */
    public void failNextRespawnForTest(CompanionId identity) {
        failNextRespawn.add(identity);
    }

    private boolean respawn(UUID owner, CompanionId identity, CompanionLifeData life) {
        if (failNextRespawn.remove(identity)) {
            return false;
        }
        ServerLevel level = server.overworld();
        BlockPos spawn = null;
        CompanionLifeData.RespawnPoint point =
                life.respawnPoint(owner, identity).orElse(null);
        if (point != null) {
            ServerLevel checkpointLevel = server.getLevel(point.dimension());
            if (checkpointLevel != null) {
                spawn = checkpointSpawnSpot(checkpointLevel, point.bed());
                if (spawn != null) {
                    level = checkpointLevel;
                }
            }
        }
        if (spawn == null) {
            BlockPos sharedSpawn = level.getRespawnData().pos();
            spawn = safeSpawnSpot(level, List.of(sharedSpawn));
            if (spawn == null) {
                // The shared spawn is a column, not a free cell: in a desert or under a build it can sit inside
                // sand or stone, and a body put there suffocates at once and dies again.
                spawn = surfaceSpawnSpot(level, sharedSpawn);
            }
        }
        CompanionEntity companion = FriendaiEntities.COMPANION.create(level, EntitySpawnReason.COMMAND);
        if (companion == null) {
            return false;
        }
        companion.setOwner(owner);
        // The replacement keeps the identity the dead body carried, so its carry, anchor and roster row still match.
        companion.bindCompanionId(identity);
        companion.applyName(nameOf(identity, owner));
        companion.snapTo(spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5, 0.0F, 0.0F);
        if (!level.addFreshEntity(companion)) {
            // The carry and the pending death stay for the next attempt.
            return false;
        }
        register(companion);
        runtime().sessions().onEntityReplaced(owner, identity);
        restoreCarry(companion, owner);
        return true;
    }

    /** Applies the pending body, furnaces and leases to a freshly created companion and clears the record. */
    private void restoreCarry(CompanionEntity companion, UUID owner) {
        CompanionId id = companion.companionId().orElse(CompanionId.legacy(owner));
        CompanionCarryData.get(server).carry(id).ifPresent(companion::restoreCarry);
        TransientCarry carried = transientCarry.remove(id);
        if (carried != null) {
            companion.furnaceJobs().restore(carried.furnaces());
            companion.stationLease().restore(carried.leases());
        }
        CompanionCarryData.get(server).clearCarry(id);
    }

    /** A saved checkpoint may be a bed or a charged respawn anchor in a dimension where anchors work. */
    @Nullable
    private BlockPos checkpointSpawnSpot(ServerLevel level, BlockPos point) {
        if (!level.hasChunkAt(point)) return null;
        BlockState state = level.getBlockState(point);
        if (state.is(BlockTags.BEDS)) return bedSpawnSpot(level, point);
        if (state.getBlock() instanceof net.minecraft.world.level.block.RespawnAnchorBlock
                && state.getValue(net.minecraft.world.level.block.RespawnAnchorBlock.CHARGE) > 0
                && net.minecraft.world.level.block.RespawnAnchorBlock.canSetSpawn(level, point)) {
            List<BlockPos> candidates = new ArrayList<>();
            candidates.add(point.above());
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                candidates.add(point.relative(direction));
                candidates.add(point.relative(direction).above());
            }
            BlockPos spawn = safeSpawnSpot(level, candidates);
            if (spawn != null) {
                int charge = state.getValue(net.minecraft.world.level.block.RespawnAnchorBlock.CHARGE);
                level.setBlock(
                        point,
                        state.setValue(net.minecraft.world.level.block.RespawnAnchorBlock.CHARGE, charge - 1),
                        3);
            }
            return spawn;
        }
        return null;
    }

    @Nullable
    private BlockPos bedSpawnSpot(ServerLevel level, BlockPos foot) {
        if (!SleepTask.bedsWork(level) || !level.hasChunkAt(foot)) {
            return null;
        }
        BlockState footState = level.getBlockState(foot);
        if (!footState.is(BlockTags.BEDS)
                || !footState.hasProperty(BlockStateProperties.BED_PART)
                || !footState.hasProperty(HorizontalDirectionalBlock.FACING)
                || footState.getValue(BlockStateProperties.BED_PART) != BedPart.FOOT) {
            return null;
        }
        BlockPos head = foot.relative(footState.getValue(HorizontalDirectionalBlock.FACING));
        if (!level.hasChunkAt(head)) {
            return null;
        }
        BlockState headState = level.getBlockState(head);
        if (!headState.is(BlockTags.BEDS)
                || !headState.hasProperty(BlockStateProperties.BED_PART)
                || !headState.hasProperty(HorizontalDirectionalBlock.FACING)
                || headState.getValue(BlockStateProperties.BED_PART) != BedPart.HEAD
                || headState.getValue(HorizontalDirectionalBlock.FACING)
                        != footState.getValue(HorizontalDirectionalBlock.FACING)
                || !headState.hasProperty(BedBlock.OCCUPIED)
                || headState.getValue(BedBlock.OCCUPIED)) {
            return null;
        }
        List<BlockPos> candidates = new ArrayList<>();
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            candidates.add(foot.relative(direction));
            candidates.add(head.relative(direction));
        }
        return safeSpawnSpot(level, candidates);
    }

    /** How far around the shared spawn a free surface cell is looked for, in blocks. */
    static final int SURFACE_SEARCH_RADIUS = 8;

    /**
     * The nearest loaded surface cell around {@code origin} where a body stands free, nearest ring first; the top of
     * the origin's own column when none is free, which is still above ground instead of inside it.
     */
    public static BlockPos surfaceSpawnSpot(ServerLevel level, BlockPos origin) {
        List<BlockPos> candidates = new ArrayList<>();
        for (int ring = 0; ring <= SURFACE_SEARCH_RADIUS; ring++) {
            for (int dx = -ring; dx <= ring; dx++) {
                for (int dz = -ring; dz <= ring; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) continue;
                    BlockPos column = origin.offset(dx, 0, dz);
                    if (!level.hasChunkAt(column)) continue;
                    candidates.add(level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column));
                }
            }
        }
        BlockPos safe = safeSpawnSpot(level, candidates);
        if (safe != null) return safe;
        return level.hasChunkAt(origin)
                ? level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, origin)
                : origin;
    }

    private static BlockPos safeSpawnSpot(ServerLevel level, List<BlockPos> candidates) {
        for (BlockPos pos : candidates) {
            BlockPos spot = safeStandingSpot(level, pos, null);
            if (spot != null) {
                return spot;
            }
        }
        return null;
    }

    /**
     * The cell a body can stand in near {@code base}, or null. Usually {@code base} itself. When {@code base} is a
     * low surface that cannot be occupied — accumulated snow layers, carpet, a bottom slab — the cell above it is
     * returned so the body settles onto the surface instead of sharing it.
     */
    @Nullable
    private static BlockPos safeStandingSpot(ServerLevel level, BlockPos base, @Nullable Entity ignoredEntity) {
        BlockPos spot = standableAt(level, base, ignoredEntity);
        if (spot != null) {
            return spot;
        }
        if (!isLowSurface(level, base)) {
            return null;
        }
        return standableAt(level, base.above(), ignoredEntity);
    }

    /**
     * A cell a body can stand in: both it and the cell above admit the body, the cell below is a solid floor or a low
     * surface, and no entity already occupies it. "Admits" means no collision, no fluid and no hazard: snow layers,
     * grass, flowers, vines and other non-solid cover are fine, while water, lava, powder snow, fire, cobwebs and berry
     * bushes are not.
     */
    @Nullable
    private static BlockPos standableAt(ServerLevel level, BlockPos pos, @Nullable Entity ignoredEntity) {
        BlockPos above = pos.above();
        BlockPos below = pos.below();
        if (!level.hasChunkAt(pos) || !level.hasChunkAt(above) || !level.hasChunkAt(below)) {
            return null;
        }
        BlockState floor = level.getBlockState(below);
        if ((!floor.isFaceSturdy(level, below, Direction.UP) && !isLowSurface(level, below, floor))
                || !floor.getFluidState().isEmpty()
                || hazardous(floor)) {
            return null;
        }
        if (!clearSpawnCell(level, pos)
                || !clearSpawnCell(level, above)
                || !level.getEntities(ignoredEntity, new AABB(pos).expandTowards(0, 1, 0))
                        .isEmpty()) {
            return null;
        }
        return pos;
    }

    private static boolean isLowSurface(ServerLevel level, BlockPos pos) {
        return isLowSurface(level, pos, level.getBlockState(pos));
    }

    /**
     * A block that holds a body above its own lower top surface: snow layers with collision, carpet, a bottom slab.
     * It must touch the bottom of its cell, be lower than a full block and rest on solid ground.
     */
    private static boolean isLowSurface(ServerLevel level, BlockPos pos, BlockState state) {
        if (!level.hasChunkAt(pos) || hazardous(state)) {
            return false;
        }
        var shape = state.getCollisionShape(level, pos);
        if (shape.isEmpty() || shape.min(Direction.Axis.Y) > 0.0 || shape.max(Direction.Axis.Y) >= 1.0) {
            return false;
        }
        BlockPos support = pos.below();
        if (!level.hasChunkAt(support)) {
            return false;
        }
        BlockState under = level.getBlockState(support);
        return under.isFaceSturdy(level, support, Direction.UP)
                && under.getFluidState().isEmpty()
                && !hazardous(under);
    }

    /** A spawn cell that does not obstruct, drown, sink or hurt a body placed in it. */
    private static boolean clearSpawnCell(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.getCollisionShape(level, pos).isEmpty()
                && state.getFluidState().isEmpty()
                && !hazardous(state);
    }

    private static boolean hazardous(BlockState state) {
        return state.is(Blocks.MAGMA_BLOCK)
                || state.is(Blocks.CAMPFIRE)
                || state.is(Blocks.SOUL_CAMPFIRE)
                || state.is(Blocks.FIRE)
                || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.POWDER_SNOW)
                || state.is(Blocks.COBWEB)
                || state.is(Blocks.SWEET_BERRY_BUSH)
                || state.is(Blocks.WITHER_ROSE);
    }

    /**
     * Spawns a companion next to the owner, or calls an existing companion over on foot. A roster primary that is
     * only unloaded (an anchor or a still-living row without a death carry) is never replaced by an empty body: the
     * legacy command returns null and leaves the identity, anchor, inventory and queue for the original body's load.
     * Only a verified death with its carry record admits a restored body; with no roster identity at all the legacy
     * command keeps its historical first-create behaviour.
     */
    public @Nullable CompanionEntity summon(ServerPlayer owner) {
        ServerLevel level = (ServerLevel) owner.level();
        Optional<CompanionEntity> existing = primaryId(owner.getUUID()).flatMap(this::findById);
        if (existing.isPresent()) {
            CompanionEntity companion = existing.get();
            ensureName(companion);
            if (companion.level() == level) {
                // Summoning is the owner's command, even though the companion is the one that walks over.
                companion
                        .executionCoordinator()
                        .start(new FollowTask(false), "follow", null, false, ExecutionCoordinator.ORIGIN_COMMAND);
            }
            return companion;
        }
        // The roster knows a primary but no body is loaded. Only an admitted replacement after verified death may
        // claim its identity; a living unloaded body stays with its anchor and loads later.
        Optional<CompanionId> primary = primaryId(owner.getUUID());
        if (primary.isPresent()) {
            CompanionId id = primary.get();
            if (CompanionCarryData.get(server).carry(id).isEmpty()) {
                return null;
            }
            CompanionEntity restored = restoreBody(owner, id, level, spawnSpot(level, owner));
            if (restored != null) {
                settlePendingDeath(owner.getUUID(), id);
                return restored;
            }
            return null;
        }
        // No roster identity at all: this is the owner's first companion, so an ordinary creation is the right
        // answer. Its spawn spot keeps the old fallback to the owner's own cell, because the command has always
        // placed a body on a crowded platform; an explicit Create is the strict path. The owner's configured name
        // is what a legacy summon has always given that first body (and what a dismissal followed by a summon
        // gives again), so the drawn name pool is not consulted here.
        return create(owner, runtime().companionName(owner.getUUID()), false)
                .body()
                .orElseGet(() -> find(owner.getUUID()).orElse(null));
    }

    /**
     * Puts a body back into the world under an identity the roster already holds, at the given spot, restoring the
     * carry that identity left behind. Used by the legacy summon and by an explicit call of a dead companion.
     */
    @Nullable
    private CompanionEntity restoreBody(ServerPlayer owner, CompanionId id, ServerLevel level, BlockPos spot) {
        CompanionEntity companion = FriendaiEntities.COMPANION.create(level, EntitySpawnReason.COMMAND);
        if (companion == null) {
            return null;
        }
        companion.setOwner(owner.getUUID());
        companion.bindCompanionId(id);
        // The roster is the authoritative address: a rename made while the body was unloaded lives there, not in
        // the old body's saved tag, so the returning body shows the name chat and commands will match.
        companion.applyName(nameOf(id, owner.getUUID()));
        companion.snapTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, owner.getYRot() + 180.0F, 0.0F);
        if (!level.addFreshEntity(companion)) {
            return null;
        }
        register(companion);
        roster().bindBody(id, companion.getUUID());
        runtime().sessions().onEntityReplaced(owner.getUUID(), id);
        restoreCarry(companion, owner.getUUID());
        return companion;
    }

    /** Drops a dead-body respawn wait once a replacement for that identity has actually been admitted. */
    private void settlePendingDeath(UUID owner, CompanionId identity) {
        java.util.List<UUID> pending = pendingDeaths.get(owner);
        if (pending == null) return;
        java.util.Iterator<UUID> iterator = pending.iterator();
        while (iterator.hasNext()) {
            UUID body = iterator.next();
            CompanionId remembered = dyingIdentities.get(body);
            if (identity.equals(remembered)) {
                iterator.remove();
                dyingIdentities.remove(body);
            }
        }
        if (pending.isEmpty()) {
            pendingDeaths.remove(owner);
        }
    }

    /**
     * Creates a new companion for {@code owner}: the plan's explicit Create, distinct from Summon (which calls or
     * restores the primary) and from Teleport.
     *
     * <p>The roster slot and the normalized name are reserved on the server thread before a body exists, so the
     * quota is enforced at exactly the point a caller could exceed it. Every failure after the reservation — no safe
     * standing cell, or the world refusing insertion — rolls the reservation back, leaving the owner's quota and
     * name index exactly as they were. A null or blank name draws the next free curated name.
     *
     * <p>It runs on the server thread and returns a typed result: only {@link CompanionCreateResult.Created#body()}
     * proves a body exists, and a repeated call after a refusal starts from a clean slot.
     */
    public CompanionCreateResult create(ServerPlayer owner, @Nullable String requestedName) {
        return create(owner, requestedName, true);
    }

    /**
     * The shared creation path. {@code requireSafeSpot} is true for an explicit Create, which refuses rather than
     * stacking a body on the owner; the legacy summon passes false and keeps its historical fallback.
     */
    public CompanionCreateResult create(ServerPlayer owner, @Nullable String requestedName, boolean requireSafeSpot) {
        ServerLevel level = (ServerLevel) owner.level();
        UUID ownerId = owner.getUUID();
        CompanionRosterData store = roster();
        int cap = runtime().settings().maxCompanionsPerOwner();
        CompanionCreationPolicy.Decision decision = CompanionCreationPolicy.decide(
                store.roster(), ownerId, requestedName, cap, new java.util.Random(), store.readOnly());
        CompanionId id = decision.id();
        String name = decision.name();
        if (!decision.admitted()) {
            return new CompanionCreateResult.Refused(id, refusalOf(decision.outcome()), name);
        }
        // The reservation lives on the roster already; mark it dirty so the world save that completes it is the
        // same one the body relies on. A refused body is rolled back before anything is written to the world.
        store.changed();
        CompanionEntity companion = FriendaiEntities.COMPANION.create(level, EntitySpawnReason.COMMAND);
        if (companion == null) {
            store.rollback(id);
            return new CompanionCreateResult.InsertionFailed(id, name);
        }
        companion.setOwner(ownerId);
        companion.bindCompanionId(id);
        companion.applyName(name);
        companion.setBundledSkin(BundledCompanionSkin.random(companion.getRandom()));
        // Record the body the slot expects before insertion, so a load callback from anything else is refused.
        store.expectBody(id, companion.getUUID());
        BlockPos spot = requireSafeSpot ? createSpawnSpot(level, owner) : spawnSpot(level, owner);
        if (spot == null) {
            companion.discard();
            store.rollback(id);
            return new CompanionCreateResult.UnsafeSpawn(id, name);
        }
        companion.snapTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, owner.getYRot() + 180.0F, 0.0F);
        if (!level.addFreshEntity(companion)) {
            store.rollback(id);
            return new CompanionCreateResult.InsertionFailed(id, name);
        }
        register(companion);
        // Only a known body may complete the reservation it was created for, so a coincidental load callback
        // cannot publish the slot first.
        store.publishExpected(id, companion.getUUID());
        applyLeaderFlag(companion, ownerId);
        assignCreationDescription(ownerId, id);
        runtime().sessions().onEntityReplaced(ownerId, id);
        if (CompanionCarryData.get(server).carry(id).isPresent()) {
            restoreCarry(companion, ownerId);
        }
        return new CompanionCreateResult.Created(id, companion, name);
    }

    /**
     * Gives a newly created companion a random preset personality, preferring one no other active companion of the
     * same owner uses. The description is stored before the session is announced, so its first prompt already has
     * it; a restored or respawned body keeps the description it had.
     */
    private void assignCreationDescription(UUID ownerId, CompanionId id) {
        java.util.Set<String> used = new java.util.HashSet<>();
        for (CompanionRoster.Entry entry : roster().roster().all()) {
            if (!entry.owner().equals(ownerId)
                    || entry.state() == CompanionRoster.State.RETIRED
                    || entry.id().equals(id)) continue;
            used.add(runtime().profiles().description(entry.id(), ownerId).summary());
        }
        long seed = id.value().getMostSignificantBits() ^ id.value().getLeastSignificantBits();
        PersonaPresets.Preset preset = PersonaPresets.random(new java.util.Random(seed), used);
        runtime().profiles().saveDescription(id, ownerId, new CompanionDescription(preset.text(), ""));
    }

    /**
     * Where a new body stands: the first free cell around the owner, or {@code null} when the owner is boxed in.
     * Unlike the legacy summon spot, creation must not fall back to the owner's own cell: inserting a body into the
     * cell the owner already occupies is exactly the unsafe spawn the plan refuses.
     */
    @Nullable
    private static BlockPos createSpawnSpot(ServerLevel level, ServerPlayer owner) {
        Vec3 ahead = owner.position().add(owner.getLookAngle().multiply(1.5, 0, 1.5));
        BlockPos feet = owner.blockPosition();
        List<BlockPos> candidates = new ArrayList<>();
        candidates.add(BlockPos.containing(ahead));
        // Neighbouring cells first, then a bounded ring: several creations in a row must be able to stand beside
        // the owner without ever sharing a cell, and the search must stay cheap.
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            candidates.add(feet.relative(direction));
        }
        for (int radius = 2; radius <= CREATE_SEARCH_RADIUS; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                        continue;
                    }
                    candidates.add(feet.offset(dx, 0, dz));
                }
            }
        }
        return safeSpawnSpot(level, candidates);
    }

    /** How far around the owner an explicit Create looks for a free standing cell, in blocks. */
    private static final int CREATE_SEARCH_RADIUS = 3;

    private static CompanionCreateResult.Refused.Kind refusalOf(CompanionCreationPolicy.Outcome outcome) {
        return switch (outcome) {
            case LIMIT -> CompanionCreateResult.Refused.Kind.LIMIT;
            case INVALID_NAME -> CompanionCreateResult.Refused.Kind.INVALID_NAME;
            case NAME_TAKEN -> CompanionCreateResult.Refused.Kind.NAME_TAKEN;
            case READ_ONLY -> CompanionCreateResult.Refused.Kind.READ_ONLY;
            case ADMITTED -> throw new IllegalArgumentException("an admitted creation has no refusal");
        };
    }

    /**
     * Explicitly moves a companion to its owner, preserving the index across dimension changes. With no identity the
     * owner's stable primary moves; an explicit target moves that body and never a sibling.
     */
    public boolean teleportToOwner(ServerPlayer owner) {
        return primaryId(owner.getUUID()).map(id -> teleportTo(owner, id)).orElse(false);
    }

    /** Moves one loaded companion to its owner; false when it is not loaded or could not be moved. */
    public boolean teleportTo(ServerPlayer owner, CompanionId id) {
        Optional<CompanionEntity> found = findById(id);
        if (found.isEmpty()) {
            return false;
        }
        CompanionEntity companion = found.get();
        ServerLevel level = (ServerLevel) owner.level();
        BlockPos spot = spawnSpot(level, owner);
        Vec3 target = new Vec3(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5);
        companion.getNavigation().stop();
        if (companion.level() == level) {
            companion.teleportTo(target.x, target.y, target.z);
            roster().bindBody(id, companion.getUUID());
            return true;
        }
        // Detach without notifying removal listeners: the replacement may load before the old entity unloads.
        byId.remove(id);
        Entity moved = companion.teleport(
                new TeleportTransition(level, target, Vec3.ZERO, owner.getYRot(), 0.0F, TeleportTransition.DO_NOTHING));
        if (moved instanceof CompanionEntity next) {
            next.bindCompanionId(id);
            register(next);
            roster().bindBody(id, next.getUUID());
            // The replacement is a new body for the same identity, so the old body's brain is invalidated here, as
            // create, restore and respawn already do. Without it the session keeps running work for an entity the
            // world has removed, until some later use happens to re-read the binding.
            runtime().sessions().onEntityReplaced(owner.getUUID(), id);
            return true;
        }
        byId.put(id, companion);
        return false;
    }

    /** Tries nearby standing cells before falling back to the owner's own cell. */
    private static BlockPos spawnSpot(ServerLevel level, ServerPlayer owner) {
        Vec3 ahead = owner.position().add(owner.getLookAngle().multiply(1.5, 0, 1.5));
        BlockPos feet = owner.blockPosition();
        List<BlockPos> candidates = new ArrayList<>();
        candidates.add(BlockPos.containing(ahead));
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            candidates.add(feet.relative(direction));
        }
        candidates.add(feet);
        for (BlockPos pos : candidates) {
            BlockPos spot = safeStandingSpot(level, pos, owner);
            if (spot != null) {
                return spot;
            }
        }
        return feet;
    }

    /** A loaded companion keeps the name it was given; an old save without one gets the owner's current name. */
    private void ensureName(CompanionEntity companion) {
        if (companion.hasCustomName()) {
            companion.setCustomNameVisible(true);
            return;
        }
        CompanionId id = companion.companionId().orElse(null);
        String name = id == null ? null : nameOf(id, companion.ownerUuid());
        companion.applyName(name == null ? runtime().companionName(companion.ownerUuid()) : name);
    }

    /** The name the roster holds for one identity, falling back to the owner's configured name. */
    private String nameOf(CompanionId id, UUID owner) {
        return roster().roster()
                .entry(id)
                .map(CompanionRoster.Entry::name)
                .filter(name -> !name.isBlank())
                .orElseGet(() -> runtime().companionName(owner));
    }

    /** Removes the owner's primary companion, dropping what it carries. Returns false if there was none. */
    public boolean dismiss(ServerPlayer owner) {
        return primaryId(owner.getUUID()).map(id -> dismiss(owner, id)).orElse(false);
    }

    /**
     * Removes one loaded companion and retires its roster slot once, dropping what its body carries. A body that is
     * not loaded keeps its inventory in the world and is not dismissed here; false says nothing was removed.
     *
     * <p>It is a management action on one explicitly selected companion: it never substitutes a sibling for a
     * missing identity, and the retirement is written to the roster only after the body has actually left the world.
     */
    public boolean dismiss(ServerPlayer owner, CompanionId id) {
        return dismissTarget(owner.getUUID(), id).succeeded();
    }

    /**
     * The plan's typed dismissal for an explicitly selected companion. A missing identity stays {@link
     * CompanionControlResult.Missing}; a body that is not loaded stays {@link CompanionControlResult.Unavailable}
     * and keeps its slot and inventory. The inventory of a loaded body is dropped exactly once, through {@link
     * CompanionEntity#dropInventory()}, and the roster slot is retired only after the body is gone.
     */
    public CompanionControlResult dismissTarget(UUID owner, CompanionId id) {
        Optional<CompanionRoster.Entry> entry = roster().roster().entry(id);
        if (entry.isEmpty()
                || !entry.get().owner().equals(owner)
                || !roster().roster().live(id)) {
            return new CompanionControlResult.Missing(id);
        }
        Optional<CompanionEntity> existing = findById(id);
        if (existing.isEmpty()) {
            return new CompanionControlResult.Unavailable(id, "not-loaded");
        }
        CompanionEntity companion = existing.get();
        // Cancel the body's own work first, running its cancel cleanup (scaffold/support/water leftovers) while it can
        // still tick; a build or climb dismissed mid-action must not leave its temporary blocks behind.
        companion.executionCoordinator().cancelForDismissal("companion dismissed");
        CompanionEntity.DropOutcome dropped = companion.dropInventory();
        if (!dropped.complete()) {
            return new CompanionControlResult.Unavailable(id, "drop-refused");
        }
        companion.discard();
        unregister(companion);
        roster().retire(id);
        syncLeaderFlags(owner);
        CompanionCarryData.get(server).clearCarry(id);
        transientCarry.remove(id);
        runtime().memory().book(owner).clearCompanionData(id);
        return new CompanionControlResult.Ok(id);
    }

    /**
     * Calls one explicitly selected companion to its owner on foot, in the same dimension, or restores it when the
     * owner is eligible for a respawn of that identity. It never relocates another body.
     *
     * <p>A loaded sibling in the owner's dimension is told to follow, which is the same on-foot path the legacy
     * summon uses. A loaded body in another dimension stays where it is and is reported {@link
     * CompanionControlResult.Unavailable}: Teleport is the explicit management action that crosses dimensions. A
     * companion with no loaded body follows the bounded anchor restore when its carry record proves a death the
     * respawn rules allow.
     */
    public CompanionControlResult call(UUID owner, CompanionId id) {
        Optional<CompanionRoster.Entry> entry = roster().roster().entry(id);
        if (entry.isEmpty()
                || !entry.get().owner().equals(owner)
                || !roster().roster().live(id)) {
            return new CompanionControlResult.Missing(id);
        }
        ServerPlayer player = server.getPlayerList().getPlayer(owner);
        if (player == null) {
            return new CompanionControlResult.Unavailable(id, "owner-offline");
        }
        Optional<CompanionEntity> loaded = findById(id);
        if (loaded.isEmpty()) {
            CompanionLifeData life = runtime().companionLife();
            if (life.autoRespawn(owner)
                    && CompanionCarryData.get(server).carry(id).isPresent()) {
                return respawn(owner, id, life)
                        ? new CompanionControlResult.Ok(id)
                        : new CompanionControlResult.Unavailable(id, "respawn-failed");
            }
            if (runtime().chunkLoader().anchorFor(id).isPresent()) {
                return new CompanionControlResult.Loading(id);
            }
            return new CompanionControlResult.Unavailable(id, "not-loaded");
        }
        CompanionEntity companion = loaded.get();
        ensureName(companion);
        if (companion.level() != player.level()) {
            return new CompanionControlResult.Unavailable(id, "other-dimension");
        }
        companion
                .executionCoordinator()
                .start(new FollowTask(false), "follow", null, false, ExecutionCoordinator.ORIGIN_COMMAND);
        return new CompanionControlResult.Ok(id);
    }

    /**
     * Renames one explicitly selected companion. The roster name index is the single source of truth, so two
     * companions of an owner can never share an address; the profile and the name tag are updated through the
     * existing {@code CompanionRenamer} once the roster admits the new name.
     */
    public CompanionControlResult rename(UUID owner, CompanionId id, String raw) {
        Optional<CompanionRoster.Entry> entry = roster().roster().entry(id);
        if (entry.isEmpty()
                || !entry.get().owner().equals(owner)
                || !roster().roster().live(id)) {
            return new CompanionControlResult.Missing(id);
        }
        Optional<String> parsed = CompanionName.parse(raw);
        if (parsed.isEmpty()) {
            return new CompanionControlResult.InvalidName(id);
        }
        CompanionRoster.Admission renamed = roster().rename(id, parsed.get());
        if (!renamed.admitted()) {
            return new CompanionControlResult.NameTaken(id, parsed.get());
        }
        // The roster is the authority for the address; the body always shows it. The owner book keeps the legacy
        // single-companion reading in step only for the primary, whose name that reading means.
        Optional<CompanionEntity> loaded = findById(id);
        if (loaded.isPresent()) {
            if (roster().roster().primaryId(owner).equals(Optional.of(id))) {
                CompanionRenamer.apply(runtime().profiles(), loaded.get(), parsed.get());
            } else {
                CompanionRenamer.applyToBody(loaded.get(), parsed.get());
            }
        }
        return new CompanionControlResult.Ok(id);
    }

    /**
     * Makes one of the owner's live companions the leader (the roster primary) and persists the choice. The body may
     * be loaded or not; the roster is the authority.
     *
     * @return true when the leader changed
     */
    public boolean promote(UUID owner, CompanionId id) {
        if (owner == null || id == null) {
            return false;
        }
        CompanionRoster.Entry entry = roster().roster().entry(id).orElse(null);
        if (entry == null || !entry.owner().equals(owner) || entry.state() != CompanionRoster.State.PUBLISHED) {
            return false;
        }
        boolean changed = roster().promote(id);
        if (changed) {
            syncLeaderFlags(owner);
        }
        return changed;
    }

    /** Resolves one of the owner's companions by the address chat and commands use, refusing an unknown name. */
    public Optional<CompanionId> resolveName(UUID owner, String name) {
        return roster().roster().findByName(owner, name).map(CompanionRoster.Entry::id);
    }

    /** How many registered slots the owner currently has, for the create message and the roster view. */
    public int countedFor(UUID owner) {
        return roster().roster().ownerView(owner).counted();
    }

    /** The owner quota this server applies to explicit creation; 0 is unlimited. */
    public int limitPerOwner() {
        return runtime().settings().maxCompanionsPerOwner();
    }
}
