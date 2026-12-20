package dev.friendai.features.interaction.minecraft;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The player {@code /sit} seat: an invisible vanilla interaction anchor on the solid block underfoot. Sneaking,
 * moving away, the second command, damage, water or removing the block release it cleanly.
 */
public final class PlayerSeatService {
    private record Seat(Entity vehicle, BlockPos support) {}

    private final Map<UUID, Seat> seats = new HashMap<>();

    /** Toggles one player onto or off the block underfoot; true when the state changed. */
    public boolean toggle(ServerPlayer player) {
        if (player == null) return false;
        if (seats.containsKey(player.getUUID())) {
            release(player);
            return true;
        }
        if (player.isSpectator() || player.isSleeping() || player.isPassenger() || !player.onGround()) {
            return false;
        }
        if (!(player.level() instanceof ServerLevel level)) return false;
        BlockPos support = player.blockPosition().below();
        BlockState state = level.getBlockState(support);
        if (state.getCollisionShape(level, support).isEmpty()) return false;
        Entity vehicle = EntityTypes.INTERACTION.create(level, EntitySpawnReason.COMMAND);
        if (vehicle == null) return false;
        if (vehicle instanceof net.minecraft.world.entity.Interaction interaction) {
            interaction.setWidth(0.0f);
            interaction.setHeight(0.0f);
        }
        double x = support.getX() + 0.5;
        double y = support.getY() + 1.0;
        double z = support.getZ() + 0.5;
        vehicle.snapTo(x, y, z, player.getYRot(), 0.0f);
        if (!level.addFreshEntity(vehicle)) {
            vehicle.discard();
            return false;
        }
        if (!player.startRiding(vehicle, true, true)) {
            vehicle.discard();
            return false;
        }
        seats.put(player.getUUID(), new Seat(vehicle, support.immutable()));
        return true;
    }

    public boolean sitting(ServerPlayer player) {
        return player != null && seats.containsKey(player.getUUID());
    }

    /** Releases one player's seat if it is still the one this service owns. */
    public void release(ServerPlayer player) {
        if (player == null) {
            return;
        }
        Seat seat = seats.remove(player.getUUID());
        if (seat == null) return;
        if (player.getVehicle() == seat.vehicle()) {
            player.stopRiding();
        }
        if (seat.vehicle() != null && !seat.vehicle().isRemoved()) {
            seat.vehicle().discard();
        }
    }

    /** Releases every seat of one player id, including after a disconnect or world unload. */
    public void release(UUID playerId, MinecraftServer server) {
        if (playerId == null) return;
        Seat seat = seats.remove(playerId);
        if (seat == null) return;
        if (server != null) {
            ServerPlayer player = server.getPlayerList().getPlayer(playerId);
            if (player != null && player.getVehicle() == seat.vehicle()) {
                player.stopRiding();
            }
        }
        if (seat.vehicle() != null && !seat.vehicle().isRemoved()) {
            seat.vehicle().discard();
        }
    }

    /** Checks every seated player's live state and releases seats that no longer hold. */
    public void tick(MinecraftServer server) {
        if (seats.isEmpty() || server == null) return;
        for (UUID playerId : java.util.List.copyOf(seats.keySet())) {
            Seat seat = seats.get(playerId);
            if (seat == null) continue;
            ServerPlayer player = server.getPlayerList().getPlayer(playerId);
            if (player == null) {
                release(playerId, server);
                continue;
            }
            if (!player.isAlive()
                    || player.isRemoved()
                    || player.isShiftKeyDown()
                    || player.isCrouching()
                    || player.isSleeping()
                    || player.isInWater()
                    || player.hurtTime > 0
                    || !player.isPassenger()
                    || player.getVehicle() != seat.vehicle()
                    || player.getVehicle() == null
                    || player.getVehicle().isRemoved()
                    || player.position().distanceToSqr(seat.vehicle().position()) > 4.0
                    || !stillSupported(player, seat.support())) {
                release(player);
            }
        }
    }

    public void releaseAll(MinecraftServer server) {
        for (UUID playerId : java.util.List.copyOf(seats.keySet())) {
            release(playerId, server);
        }
        seats.clear();
    }

    private static boolean stillSupported(ServerPlayer player, BlockPos support) {
        if (!(player.level() instanceof ServerLevel level) || !level.isLoaded(support)) return false;
        BlockState state = level.getBlockState(support);
        return !state.getCollisionShape(level, support).isEmpty();
    }
}
