package dev.friendai.server.net;

import dev.friendai.features.survival.OwnerDeathView;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.places.OwnerDeathProtocolViewCodec;
import dev.friendai.server.agent.social.OwnerDeathStore;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Pushes the owner-only recovery view to that owner's connection while the recovery tab is open. Every row is read
 * from the authenticated player's own UUID in {@link OwnerDeathStore}; no other player's entries or server-only
 * fields are ever sent, and a disconnected viewer is dropped on the next refresh.
 */
public final class RecoveryViewStream {
    private static final int INTERVAL_TICKS = 10;
    private int counter;

    public RecoveryViewStream() {}

    public void open(ServerRuntime runtime, ServerPlayer player, long requestId) {
        runtime.recoveryViewers().open(player.getUUID());
        send(runtime, player, requestId);
    }

    public void close(ServerRuntime runtime, ServerPlayer player) {
        runtime.recoveryViewers().close(player.getUUID());
    }

    public void sendNow(ServerRuntime runtime, ServerPlayer player, long requestId) {
        if (runtime.recoveryViewers().isOpen(player.getUUID())) send(runtime, player, requestId);
    }

    public void tick(ServerRuntime runtime) {
        if (++counter % INTERVAL_TICKS != 0) return;
        MinecraftServer server = runtime.server();
        OwnerDeathStore store = OwnerDeathStore.get(server);
        var viewers = runtime.recoveryViewers();
        for (UUID uuid : viewers.viewers()) {
            ServerPlayer player = server.getPlayerList().getPlayer(uuid);
            if (player == null) {
                viewers.close(uuid);
                continue;
            }
            long revision = store.revision() + entryFingerprint(store, uuid);
            if (viewers.needsUpdate(uuid, revision)) send(runtime, player, 0);
        }
    }

    public void onDisconnect(ServerRuntime runtime, ServerPlayer player) {
        runtime.recoveryViewers().close(player.getUUID());
    }

    private void send(ServerRuntime runtime, ServerPlayer player, long requestId) {
        UUID uuid = player.getUUID();
        OwnerDeathStore store = OwnerDeathStore.get(runtime.server());
        OwnerDeathView view = OwnerDeathView.from(store.entries(uuid));
        boolean sent = runtime.protocolConnections()
                .sendView(player, ProtocolFamily.PLACES, OwnerDeathProtocolViewCodec.encode(view, requestId));
        if (sent) {
            runtime.recoveryViewers().markSent(uuid, store.revision() + entryFingerprint(store, uuid));
        }
    }

    /** The store revision covers writes; the fingerprint also catches a reloaded store in the same runtime. */
    private static long entryFingerprint(OwnerDeathStore store, UUID owner) {
        return store.entries(owner).hashCode();
    }
}
