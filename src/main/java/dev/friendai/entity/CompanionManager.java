package dev.friendai.entity;

import dev.friendai.features.navigation.minecraft.task.FollowTask;
import dev.friendai.features.survival.DeathRecord;
import dev.friendai.features.survival.minecraft.task.SleepTask;
import dev.friendai.foundation.companion.CompanionId;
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
        void onRemoved(UUID owner);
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

    private final Map<UUID, UUID> pendingDeaths = new HashMap<>();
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
            return List.of();
        }
        List<CompanionEntity> bodies = new ArrayList<>(ids.size());
        for (CompanionId id : ids) {
            CompanionEntity body = byId.get(id);
            if (body != null && !body.isRemoved()) {
                bodies.add(body);
            }
        }
        bodies.sort(java.util.Comparator.comparingLong(this::creationOrderOf));
        return bodies;
    }

    /** The owner's stable primary identity from the roster; empty when the owner has no live slot. */
    public Optional<CompanionId> primaryId(UUID owner) {
        return roster().roster().primaryId(owner);
    }

    /** Loaded companions that have not been removed. */
    public List<CompanionEntity> all() {
        return byId.values().stream().filter(e -> !e.isRemoved()).toList();
    }

    /**
     * Indexes a loaded companion under its logical identity.
     *
     * <p>The same body may be registered twice (a chunk reload, a duplicate load notification); that is idempotent.
     * A second <em>different</em> body claiming an identity that already has a live one is refused and discarded:
     * only the body a registry admitted may be bound to that identity.
     */
    public void register(CompanionEntity entity) {
        UUID owner = entity.ownerUuid();
        CompanionId id = entity.companionId().orElse(null);
        if (owner == null || id == null) {
            return;
        }
        CompanionEntity existing = byId.get(id);
        UUID dyingEntity = pendingDeaths.get(owner);
        if (dyingEntity != null && !dyingEntity.equals(entity.getUUID())) {
            pendingDeaths.remove(owner);
        }
        if (existing != null && existing != entity && !existing.isRemoved()) {
            entity.discard();
            return;
        }
        entity.syncCreativeModePreference();
        entity.syncOutlinePreference();
        byId.put(id, entity);
        loadedByOwner
                .computeIfAbsent(owner, ignored -> new java.util.LinkedHashSet<>())
                .add(id);
        // A body's own save may predate the roster: publish it so the identity has a roster row and can be found.
        roster().ensurePublished(owner, id, entity.getUUID(), displayNameOf(entity));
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
        }
        runtime().skinHandler().onRemoved(entity);
        new ArrayList<>(listeners).forEach(l -> l.onRemoved(owner));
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
        pendingDeaths.put(owner, companion.getUUID());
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
                respawnPointOf(companion.ownerUuid(), level));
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
    private DeathRecord.Respawn respawnPointOf(@Nullable UUID owner, ServerLevel level) {
        if (owner == null) {
            return null;
        }
        return runtime()
                .companionLife()
                .respawnPoint(owner)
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
        for (Map.Entry<UUID, UUID> entry : new ArrayList<>(pendingDeaths.entrySet())) {
            UUID owner = entry.getKey();
            // Look the dead body up by its vanilla entity id across every loaded body of the owner, so a sibling that
            // is still alive does not cancel the respawn of the one that died.
            CompanionEntity indexed = null;
            for (CompanionEntity body : loadedForOwner(owner)) {
                if (body.getUUID().equals(entry.getValue())) {
                    indexed = body;
                    break;
                }
            }
            if (indexed != null && !indexed.isRemoved()) {
                if (!indexed.getUUID().equals(entry.getValue())) {
                    pendingDeaths.remove(owner);
                }
                continue;
            }
            if (server.isHardcore() || !life.autoRespawn(owner)) {
                // The carry stays in CompanionCarryData: the owner's next summon restores it.
                pendingDeaths.remove(owner);
                continue;
            }
            if (respawn(owner, life)) {
                pendingDeaths.remove(owner);
            }
        }
    }

    private boolean respawn(UUID owner, CompanionLifeData life) {
        ServerLevel level = server.overworld();
        BlockPos spawn = null;
        CompanionLifeData.RespawnPoint point = life.respawnPoint(owner).orElse(null);
        if (point != null) {
            ServerLevel checkpointLevel = server.getLevel(point.dimension());
            if (checkpointLevel != null) {
                spawn = bedSpawnSpot(checkpointLevel, point.bed());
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
        companion.bindCompanionId(roster().roster().primaryId(owner).orElseGet(() -> CompanionId.legacy(owner)));
        companion.applyName(runtime().companionName(owner));
        companion.snapTo(spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5, 0.0F, 0.0F);
        if (!level.addFreshEntity(companion)) {
            // The carry and the pending death stay for the next attempt.
            return false;
        }
        register(companion);
        runtime().sessions().onEntityReplaced(owner);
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
            BlockPos below = pos.below();
            if (!level.hasChunkAt(pos) || !level.hasChunkAt(pos.above()) || !level.hasChunkAt(below)) {
                continue;
            }
            if (level.getBlockState(pos).isAir()
                    && level.getBlockState(pos.above()).isAir()
                    && level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)
                    && level.getEntities(null, new AABB(pos).expandTowards(0, 1, 0))
                            .isEmpty()) {
                return pos;
            }
        }
        return null;
    }

    /** Spawns a companion next to the owner, or calls an existing companion over on foot. */
    public CompanionEntity summon(ServerPlayer owner) {
        ServerLevel level = (ServerLevel) owner.level();
        Optional<CompanionEntity> existing = find(owner.getUUID());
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
        CompanionEntity companion = FriendaiEntities.COMPANION.create(level, EntitySpawnReason.COMMAND);
        companion.setOwner(owner.getUUID());
        // The legacy summon keeps the owner's one companion: a world that already has one (retired by a dismiss, or
        // loaded under an older build) reuses that identity, and a brand-new world starts a fresh one.
        companion.bindCompanionId(roster().roster().primaryId(owner.getUUID()).orElseGet(CompanionId::create));
        companion.applyName(runtime().companionName(owner.getUUID()));
        BlockPos spot = spawnSpot(level, owner);
        companion.snapTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, owner.getYRot() + 180.0F, 0.0F);
        if (!level.addFreshEntity(companion)) {
            // Do not index or consume the pending carry: a later summon retries with the state intact.
            return companion;
        }
        register(companion);
        // Auto-respawn may be off, or the server restarted between the death and this summon. A summon that built
        // the body's identity is the replacement the sessions must rebind to as well.
        runtime().sessions().onEntityReplaced(owner.getUUID());
        if (CompanionCarryData.get(level.getServer())
                .carry(companion.companionId().orElseThrow())
                .isPresent()) {
            restoreCarry(companion, owner.getUUID());
        }
        return companion;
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
            BlockPos below = pos.below();
            if (level.getBlockState(pos).isAir()
                    && level.getBlockState(pos.above()).isAir()
                    && level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)
                    && level.getEntities(owner, new AABB(pos).expandTowards(0, 1, 0))
                            .isEmpty()) {
                return pos;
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
        companion.applyName(runtime().companionName(companion.ownerUuid()));
    }

    /** Removes the owner's primary companion, dropping what it carries. Returns false if there was none. */
    public boolean dismiss(ServerPlayer owner) {
        return primaryId(owner.getUUID()).map(id -> dismiss(owner, id)).orElse(false);
    }

    /**
     * Removes one loaded companion and retires its roster slot once, dropping what its body carries. A body that is
     * not loaded keeps its inventory in the world and is not dismissed here; false says nothing was removed.
     */
    public boolean dismiss(ServerPlayer owner, CompanionId id) {
        Optional<CompanionEntity> existing = findById(id);
        if (existing.isEmpty()) {
            return false;
        }
        CompanionEntity companion = existing.get();
        companion.dropInventory();
        companion.discard();
        unregister(companion);
        roster().retire(id);
        CompanionCarryData.get(server).clearCarry(id);
        transientCarry.remove(id);
        return true;
    }
}
