package dev.friendai.task;

import com.mojang.authlib.GameProfile;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.mixin.EnderDragonFightAccessor;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.dimension.end.EnderDragonFight;
import org.jetbrains.annotations.Nullable;

/**
 * A bounded, owner-approved End expedition presence: a synthetic participant kept only while a real End boss task
 * holds its lease. Vanilla's dragon fight gates its tick on players in the boss event, so with zero real players in
 * the End the fight would otherwise pause forever; the lease adds this companion's synthetic player to that event
 * without making it a world entity, a listed server player, or a source of damage or loot.
 *
 * <p>The lease is revoked on release (task stop, death, owner cancellation) and cleared for a whole server on shutdown;
 * it never outlives the task that acquired it. The dragon's real progression, exit portal, egg and committed victory
 * receipt stay vanilla and companion-attributed.
 */
public final class EndPresence {
    private static final Map<ServerLevel, Map<UUID, Lease>> LEASES = new IdentityHashMap<>();

    private EndPresence() {}

    /** Holds this companion as an approved End fight participant until {@link Lease#release()}. */
    public static @Nullable Lease acquire(ServerLevel level, CompanionEntity companion) {
        if (level == null
                || companion == null
                || !level.dimension().equals(Level.END)
                || companion.ownerUuid() == null
                || !companion.isAlive()
                || companion.isRemoved()
                || companion.level() != level
                || level.getServer() == null
                || level.getServer().getPlayerList().getPlayer(companion.ownerUuid()) == null) {
            return null;
        }
        Map<UUID, Lease> leases = LEASES.computeIfAbsent(level, ignored -> new IdentityHashMap<>());
        Lease existing = leases.get(companion.getUUID());
        if (existing != null && existing.isActive()) {
            return existing;
        }
        UUID participantId = UUID.nameUUIDFromBytes(
                ("friendai-end-presence:" + companion.getUUID()).getBytes(StandardCharsets.UTF_8));
        ServerPlayer participant = FakePlayer.get(level, new GameProfile(participantId, "Friendai"));
        participant.snapTo(
                companion.getX(), companion.getY(), companion.getZ(), companion.getYRot(), companion.getXRot());
        participant.setNoGravity(true);
        participant.setHealth(participant.getMaxHealth());
        Lease lease = new Lease(level, companion.getUUID(), companion.ownerUuid(), participant);
        leases.put(companion.getUUID(), lease);
        return lease;
    }

    /** The synthetic participants the dragon fight should keep in its boss event for {@code level}. */
    public static List<ServerPlayer> participants(ServerLevel level) {
        Map<UUID, Lease> leases = LEASES.get(level);
        if (leases == null || leases.isEmpty()) {
            return List.of();
        }
        List<ServerPlayer> result = new ArrayList<>(leases.size());
        Iterator<Lease> iterator = leases.values().iterator();
        while (iterator.hasNext()) {
            Lease lease = iterator.next();
            if (!lease.isActive()) {
                iterator.remove();
                continue;
            }
            result.add(lease.participant);
        }
        return result;
    }

    /** Drops every lease owned by {@code owner} on any loaded level of {@code server}. */
    public static void releaseOwner(MinecraftServer server, UUID owner) {
        if (server == null || owner == null) return;
        List<Lease> matches = new ArrayList<>();
        for (Map.Entry<ServerLevel, Map<UUID, Lease>> entry : LEASES.entrySet()) {
            if (entry.getKey().getServer() != server) continue;
            for (Lease lease : entry.getValue().values()) {
                if (owner.equals(lease.owner)) matches.add(lease);
            }
        }
        matches.forEach(Lease::release);
    }

    /** Clears every lease on a stopping server so no participant survives a world shutdown or restart. */
    public static void releaseAll(MinecraftServer server) {
        if (server == null) {
            LEASES.clear();
            return;
        }
        List<Lease> matches = new ArrayList<>();
        for (Map.Entry<ServerLevel, Map<UUID, Lease>> entry : LEASES.entrySet()) {
            if (entry.getKey().getServer() != server) continue;
            matches.addAll(entry.getValue().values());
        }
        matches.forEach(Lease::release);
    }

    /** The active vanilla exit portal block near the fight podium, or null when the fight has not opened it. */
    public static @Nullable BlockPos activeExitPortal(ServerLevel level) {
        if (level == null) return null;
        EnderDragonFight fight = level.getDragonFight();
        if (fight == null) return null;
        BlockPos center = ((EnderDragonFightAccessor) fight).friendai$exitPortalLocation();
        if (center == null || !level.hasChunkAt(center)) return null;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                for (int dy = -1; dy <= 1; dy++) {
                    BlockPos pos = center.offset(dx, dy, dz);
                    if (level.getBlockState(pos).is(Blocks.END_PORTAL)) return pos;
                }
            }
        }
        return null;
    }

    /** A live lease for one companion in one End level. */
    public static final class Lease implements AutoCloseable {
        private final ServerLevel level;
        private final UUID companionId;
        private final UUID owner;
        private final ServerPlayer participant;
        private boolean released;

        private Lease(ServerLevel level, UUID companionId, UUID owner, ServerPlayer participant) {
            this.level = level;
            this.companionId = companionId;
            this.owner = owner;
            this.participant = participant;
        }

        public boolean isActive() {
            if (released) return false;
            if (level.getServer() == null || level.getServer().getPlayerList().getPlayer(owner) == null) {
                return false;
            }
            CompanionEntity companion = companion();
            return companion != null
                    && companion.isAlive()
                    && !companion.isRemoved()
                    && companion.level() == level
                    && companion.level().dimension().equals(Level.END)
                    && owner.equals(companion.ownerUuid())
                    && participant.isAlive();
        }

        public boolean isReleased() {
            return released;
        }

        public ServerPlayer participant() {
            return participant;
        }

        private @Nullable CompanionEntity companion() {
            if (level.getServer() == null) return null;
            return dev.friendai.entity.CompanionManager.get(level.getServer()).loadedForOwner(owner).stream()
                    .filter(candidate -> candidate.getUUID().equals(companionId) && candidate.level() == level)
                    .findFirst()
                    .orElse(null);
        }

        public void release() {
            if (released) return;
            released = true;
            Map<UUID, Lease> leases = LEASES.get(level);
            if (leases != null) {
                leases.remove(companionId, this);
                if (leases.isEmpty()) LEASES.remove(level);
            }
        }

        @Override
        public void close() {
            release();
        }
    }
}
