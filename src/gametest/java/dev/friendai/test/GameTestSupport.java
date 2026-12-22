package dev.friendai.test;

import com.mojang.authlib.GameProfile;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.knowledge.ResourceObservation;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.perception.resource.ResourceSight;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

final class GameTestSupport {
    private GameTestSupport() {}

    /**
     * A player that is online with a live connection: in the player list, so {@code getPlayer(uuid)} finds it, and with
     * a channel that records what the server sends it.
     *
     * <p>Anything that asks whether an owner is present needs one: a companion whose owner is offline is suspended,
     * restored work waits for its owner to log in, and creative or trading authority is checked against the live
     * player. Mock players are disconnected at once in 26.3, so they are only a place to stand.
     */
    record OnlinePlayer(ServerPlayer player, EmbeddedChannel channel) {
        UUID id() {
            return player.getUUID();
        }

        /** The system chat lines sent to the player since the last call. */
        List<Component> drainSystemMessages() {
            List<Component> messages = new ArrayList<>();
            Object packet;
            while ((packet = channel.outboundMessages().poll()) != null) {
                if (packet instanceof ClientboundSystemChatPacket chat) {
                    messages.add(chat.content());
                }
            }
            return messages;
        }
    }

    /** An online player with a unique name, because the stock helper names every player "test-mock-player". */
    static OnlinePlayer onlinePlayer(GameTestHelper h, String name, double x, double y, double z) {
        return onlinePlayer(h, new GameProfile(UUID.randomUUID(), name), x, y, z);
    }

    /**
     * An online player with an explicit profile, so a test can log the same owner out and back in. The UUID is what a
     * companion follows, so the second login must reuse the first player's profile rather than mint a new one.
     */
    @SuppressWarnings("removal")
    static OnlinePlayer onlinePlayer(GameTestHelper h, GameProfile profile, double x, double y, double z) {
        var server = h.getLevel().getServer();
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
        ServerPlayer player = new ServerPlayer(server, h.getLevel(), profile, cookie.clientInformation());
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        EmbeddedChannel channel = new EmbeddedChannel(connection);
        server.getPlayerList().placeNewPlayer(connection, player, cookie);
        var pos = h.absoluteVec(new Vec3(x, y, z));
        player.teleportTo(pos.x, pos.y, pos.z);
        return new OnlinePlayer(player, channel);
    }

    /** An online player named {@code <prefix>-<random>}, so tests that run side by side never share a name. */
    static OnlinePlayer onlinePlayer(GameTestHelper h, String prefix, double x, double y, double z, boolean unique) {
        String name = unique ? prefix + "-" + UUID.randomUUID().toString().substring(0, 8) : prefix;
        return onlinePlayer(h, name, x, y, z);
    }

    static void closeRuntime(MinecraftServer server) {
        ServerRuntimeRegistry.removeAndClose(server);
    }

    static ServerRuntime runtime(MinecraftServer server) {
        return ServerRuntimeRegistry.getOrCreate(server);
    }

    static ServerRuntime runtime(GameTestHelper h) {
        return runtime(h.getLevel().getServer());
    }

    /** A mock owner standing at the given test-relative position. */
    @SuppressWarnings("removal")
    static net.minecraft.server.level.ServerPlayer mockPlayerAt(GameTestHelper h, double x, double y, double z) {
        var player = h.makeMockServerPlayerInLevel();
        var pos = h.absoluteVec(new net.minecraft.world.phys.Vec3(x, y, z));
        player.teleportTo(pos.x, pos.y, pos.z);
        return player;
    }

    /**
     * A live player that is not logged in: what an item thrower must be.
     *
     * <p>{@link GameTestHelper#makeMockServerPlayerInLevel()} disconnects its fake connection at once in 26.3, so
     * that player is already removed and {@code ItemEntity.getOwner()} resolves it through the entity lookup, which
     * never returns players. A thrower made this way stays a direct reference, so the owner comparison works.
     */
    @SuppressWarnings("removal")
    static net.minecraft.server.level.ServerPlayer liveMockPlayer(GameTestHelper h) {
        return (net.minecraft.server.level.ServerPlayer) h.makeMockServerPlayer(GameType.CREATIVE);
    }

    /**
     * Loads and force-loads the chunks over a test-relative box so the entities in it tick.
     *
     * <p>Some tests exercise positions beyond the chunks the runner loads for the template. An entity that moves
     * into an unloaded chunk stops ticking mid-step. Load the fixture's full movement range before spawning entities.
     */
    static void keepLoaded(GameTestHelper h, int minX, int minZ, int maxX, int maxZ) {
        ServerLevel level = h.getLevel();
        BlockPos first = h.absolutePos(new BlockPos(minX, 0, minZ));
        BlockPos last = h.absolutePos(new BlockPos(maxX, 0, maxZ));
        int minChunkX = Math.floorDiv(Math.min(first.getX(), last.getX()), 16);
        int minChunkZ = Math.floorDiv(Math.min(first.getZ(), last.getZ()), 16);
        int maxChunkX = Math.floorDiv(Math.max(first.getX(), last.getX()), 16);
        int maxChunkZ = Math.floorDiv(Math.max(first.getZ(), last.getZ()), 16);
        for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
            for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
                level.setChunkForced(chunkX, chunkZ, true);
                // Load it now: an entity spawned in the same tick must land in a chunk that already ticks.
                level.getChunk(chunkX, chunkZ);
            }
        }
    }

    /** A stone wall ring {@code height} blocks tall on the edges of a platform built at {@code y}. */
    static void enclose(GameTestHelper h, int y, int size, int height) {
        requireArena(h, size, size);
        for (int level = y + 1; level <= y + height; level++) {
            for (int x = 0; x < size; x++) {
                for (int z = 0; z < size; z++) {
                    if (x == 0 || z == 0 || x == size - 1 || z == size - 1) {
                        h.setBlock(x, level, z, Blocks.STONE);
                    }
                }
            }
        }
    }

    /**
     * A stone floor at y=1 with clear air above it, {@code size} blocks on each side. The clear band reaches y=8
     * because the GameTest framework caps the default arena with a barrier layer there; a tree that grows through it
     * would otherwise climb into a wall.
     */
    static void platform(GameTestHelper h, int size) {
        requireArena(h, size, size);
        keepLoaded(h, -4, -4, size + 4, size + 4);
        for (int x = 0; x < size; x++) {
            for (int z = 0; z < size; z++) {
                h.setBlock(x, 1, z, Blocks.STONE);
                for (int y = 2; y <= 8; y++) {
                    h.setBlock(x, y, z, Blocks.AIR);
                }
            }
        }
    }

    /**
     * Opens the shared control limiter for the calling test. The interval the runtime had before is kept here and put
     * back by the next test that opens a seam, so a parallel test never inherits a throttle; GameTestHelper has no
     * end-of-test hook to restore it from.
     */
    static void openControlLimit(ServerRuntime runtime) {
        restoreProtocolSeams(runtime);
        var connections = runtime.protocolConnections();
        ORIGINAL_CONTROL = connections.controlLimiterForTest();
        connections.setControlLimiterForTest(
                new dev.friendai.foundation.limits.RateLimiter(0, System::currentTimeMillis));
    }

    /** Opens the skin limiter for the calling test; the original interval is restored before the next seam opens. */
    static void openSkinLimit(ServerRuntime runtime) {
        var connections = runtime.protocolConnections();
        if (ORIGINAL_SKIN == null) {
            ORIGINAL_SKIN = connections.skinLimiterForTest();
        }
        connections.setSkinLimiterForTest(new dev.friendai.foundation.limits.RateLimiter(0, System::currentTimeMillis));
    }

    /** Puts every shared protocol seam back to the value the runtime had before a test opened it. */
    static void restoreProtocolSeams(ServerRuntime runtime) {
        if (runtime == null) return;
        var connections = runtime.protocolConnections();
        if (ORIGINAL_CONTROL != null) {
            connections.setControlLimiterForTest(ORIGINAL_CONTROL);
            ORIGINAL_CONTROL = null;
        }
        if (ORIGINAL_SKIN != null) {
            connections.setSkinLimiterForTest(ORIGINAL_SKIN);
            ORIGINAL_SKIN = null;
        }
    }

    private static dev.friendai.foundation.limits.RateLimiter ORIGINAL_CONTROL;
    private static dev.friendai.foundation.limits.RateLimiter ORIGINAL_SKIN;

    /** Seeds a test fixture with evidence only when the real sight ray reaches the requested block. */
    static boolean observeVisible(GameTestHelper h, CompanionEntity companion, BlockPos target) {
        // Task fixtures need an owner so a sighting survives the current-tick view window.
        if (companion.ownerUuid() == null) companion.setOwner(java.util.UUID.randomUUID());
        var level = h.getLevel();
        double[] offsets = {0.2, 0.5, 0.8};
        for (double x : offsets) {
            for (double y : offsets) {
                for (double z : offsets) {
                    Vec3 endpoint = new Vec3(target.getX() + x, target.getY() + y, target.getZ() + z);
                    var sight = ResourceSight.rayTo(level, companion.getEyePosition(), endpoint, target);
                    ResourceSight.Outcome outcome;
                    do {
                        outcome = sight.step(128);
                    } while (outcome == ResourceSight.Outcome.PENDING);
                    if (outcome != ResourceSight.Outcome.VISIBLE || sight.hitBlock() == null) continue;
                    BlockPos hit = sight.hitBlock();
                    BlockPos viewpoint = companion.blockPosition();
                    String id = BuiltInRegistries.BLOCK
                            .getKey(level.getBlockState(hit).getBlock())
                            .toString();
                    GameTestSupport.runtime(level.getServer())
                            .resourceCandidates()
                            .observe(
                                    companion,
                                    new ResourceObservation(
                                            id,
                                            new ResourceObservation.Location(
                                                    level.dimension()
                                                            .identifier()
                                                            .toString(),
                                                    new Pos(hit.getX(), hit.getY(), hit.getZ())),
                                            new Pos(viewpoint.getX(), viewpoint.getY(), viewpoint.getZ()),
                                            level.getServer().overworld().getGameTime()));
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * A narrow stone walkway along x that force-loads every chunk it crosses.
     */
    static void corridor(GameTestHelper h, int y, int length, int width) {
        requireArena(h, length, width);
        keepLoaded(h, -2, -2, length + 2, width + 2);
        for (int x = 0; x < length; x++) {
            for (int z = 0; z < width; z++) {
                h.setBlock(x, y, z, Blocks.STONE);
                for (int level = y + 1; level <= y + 6; level++) {
                    h.setBlock(x, level, z, Blocks.AIR);
                }
            }
        }
    }

    /** A stone floor at {@code y} with clear air above it, for tests that need a world band of their own. */
    static void platformAt(GameTestHelper h, int y, int size) {
        requireArena(h, size, size);
        keepLoaded(h, -4, -4, size + 4, size + 4);
        for (int x = 0; x < size; x++) {
            for (int z = 0; z < size; z++) {
                h.setBlock(x, y, z, Blocks.STONE);
                for (int level = y + 1; level <= y + 6; level++) {
                    h.setBlock(x, level, z, Blocks.AIR);
                }
            }
        }
    }

    /** Fail before a shared fixture writes outside the footprint reserved by its structure template. */
    static void requireArena(GameTestHelper h, int width, int depth) {
        var bounds = h.getRelativeBounds();
        if (width > bounds.getXsize() || depth > bounds.getZsize()) {
            h.fail("Fixture needs a " + width + "x" + depth + " arena, template reserves " + (int) bounds.getXsize()
                    + "x" + (int) bounds.getZsize());
        }
    }
}
