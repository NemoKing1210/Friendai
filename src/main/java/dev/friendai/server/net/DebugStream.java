package dev.friendai.server.net;

import dev.friendai.FriendaiMod;
import dev.friendai.debug.DebugService;
import dev.friendai.features.cartography.TerrainGrid;
import dev.friendai.features.cartography.view.TerrainMapView;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.diagnostics.LogEntry;
import dev.friendai.presentation.companion.CompanionSnapshot;
import dev.friendai.protocol.ProtocolCapabilities;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.control.CompanionSnapshotProtocolCodec;
import dev.friendai.protocol.control.CompanionSnapshotView;
import dev.friendai.protocol.control.MenuNoticeProtocolCodec;
import dev.friendai.protocol.control.MenuNoticeView;
import dev.friendai.protocol.control.TerrainMapProtocolCodec;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.transport.protocol.CompanionSnapshotProtocolAdapter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Pushes snapshots to players who have the companion menu open, and holds their companion while it is open.
 *
 * <p>Every viewer is refreshed in rotation, at most one per server tick: several operators looking at their menus do
 * not rebuild every snapshot in the same tick, and one viewer keeps its ten-tick cadence. The terrain projection is
 * cached per viewer and rebuilt only when its grid generation or dimension changes, or the cache is a hundred ticks
 * old because its freshness flags age with the game time.
 */
public final class DebugStream {
    private static final int INTERVAL_TICKS = 10;
    /** A cached projection is refreshed this often at most, because its freshness flags age with the game time. */
    private static final int MAP_REBUILD_TICKS = 100;

    private long tick;
    private int rotation;
    private final Map<UUID, Long> lastPush = new HashMap<>();
    private final Map<UUID, MapCache> maps = new HashMap<>();
    private final Map<UUID, InitialSnapshot> deferred = new HashMap<>();
    /** The companion each open menu is showing; absent means the owner's primary, which is every legacy client. */
    private final Map<UUID, Selection> viewed = new HashMap<>();

    /** One viewer's projection and the facts it was built from. */
    private record MapCache(String dimension, long generation, long builtTick, TerrainMapView view) {}

    private record Selection(CompanionId target, long requestId) {}

    private record InitialSnapshot(ServerPlayer player, long requestId) {}

    /** Encodes one menu snapshot; the production value is the protocol codec, tests replace it. */
    public interface SnapshotEncoder {
        byte[] encode(CompanionSnapshotView snapshot, boolean operator, long requestId);
    }

    private final SnapshotEncoder encoder;

    public DebugStream() {
        this(CompanionSnapshotProtocolCodec::encodeForRecipient);
    }

    public DebugStream(SnapshotEncoder encoder) {
        this.encoder = encoder;
    }

    public void tick(ServerRuntime runtime) {
        MinecraftServer server = runtime.server();
        tick++;
        DebugService debug = runtime.sessions().debug();
        if (!debug.hasSubscribers()) {
            if (!lastPush.isEmpty()) {
                lastPush.clear();
                maps.clear();
                deferred.clear();
                viewed.clear();
            }
            return;
        }
        java.util.Set<UUID> subscribers = debug.subscribers();
        lastPush.keySet().retainAll(subscribers);
        maps.keySet().retainAll(subscribers);
        deferred.keySet().retainAll(subscribers);
        viewed.keySet().retainAll(subscribers);
        List<UUID> ordered = new ArrayList<>(subscribers);
        for (int offset = 0; offset < ordered.size(); offset++) {
            int index = Math.floorMod(rotation + offset, ordered.size());
            UUID owner = ordered.get(index);
            Long last = lastPush.get(owner);
            if (last != null && tick - last < INTERVAL_TICKS) {
                continue;
            }
            ServerPlayer player = server.getPlayerList().getPlayer(owner);
            InitialSnapshot initial = deferred.remove(owner);
            if (player == null || (initial != null && initial.player() != player)) {
                closeMenu(runtime, owner);
                continue;
            }
            sendOnTick(runtime, player, initial == null ? 0 : initial.requestId());
            rotation = index + 1;
            // One snapshot per tick bounds the menu work; the rotation serves the other viewers next.
            return;
        }
    }

    /** A client opened the companion menu: subscribe it and send the first snapshot. */
    public void openMenu(ServerRuntime runtime, ServerPlayer player, long requestId) {
        openMenu(runtime, player, requestId, true);
    }

    /** Registers the menu even when its initial snapshot must use the next available tick. */
    public void openMenu(ServerRuntime runtime, ServerPlayer player, long requestId, boolean buildNow) {
        runtime.sessions().debug().subscribe(player.getUUID());
        if (!buildNow) {
            deferred.put(player.getUUID(), new InitialSnapshot(player, requestId));
            return;
        }
        try {
            sendNow(runtime, player, requestId);
        } catch (RuntimeException | Error failure) {
            closeMenu(runtime, player.getUUID());
            throw failure;
        }
    }

    /**
     * The menu closed — by the client, a disconnect or a lost player. Safe to call for a viewer that was never
     * subscribed.
     */
    public void closeMenu(ServerRuntime runtime, UUID viewer) {
        deferred.remove(viewer);
        viewed.remove(viewer);
        runtime.sessions().debug().unsubscribe(viewer);
    }

    /**
     * Sends one answer to the menu action the owner just took, addressed to the row it concerns, such as why a Retry
     * changed nothing. It is not menu state and is never replayed: a viewer without an open menu or a peer without the
     * notice capability simply gets nothing.
     */
    public void notice(ServerRuntime runtime, ServerPlayer player, MenuNoticeView view) {
        UUID viewer = player.getUUID();
        if (view == null || !runtime.sessions().debug().subscribers().contains(viewer)) return;
        if (!runtime.protocolConnections().supports(player, ProtocolCapabilities.MENU_NOTICE)) return;
        runtime.protocolConnections().sendView(player, ProtocolFamily.CONTROL, MenuNoticeProtocolCodec.encode(view));
    }

    /**
     * The identity this viewer selected. A snapshot can fall back to the primary once this target has retired;
     * mutations continue to resolve the exact selection until the client switches tabs.
     */
    public Optional<CompanionId> viewedCompanion(UUID viewer) {
        return Optional.ofNullable(viewed.get(viewer)).map(Selection::target);
    }

    /** Points this viewer's menu at one companion; the caller has already validated the target for the owner. */
    public void selectCompanion(ServerRuntime runtime, UUID viewer, CompanionId target) {
        selectCompanion(runtime, viewer, target, 0);
    }

    public void selectCompanion(ServerRuntime runtime, UUID viewer, CompanionId target, long requestId) {
        if (target == null || !runtime.sessions().debug().subscribers().contains(viewer)) {
            // Selecting before the menu opened (or after it closed) would outlive the subscription it belongs to.
            return;
        }
        viewed.put(viewer, new Selection(target, requestId));
    }

    /** Drops a viewer's selection when its target stops resolving; the next snapshot falls back to the primary. */
    public void forgetSelection(UUID viewer) {
        viewed.remove(viewer);
    }

    /** Sends a snapshot now, if the player has the menu open. */
    public void sendNow(ServerRuntime runtime, ServerPlayer player, long requestId) {
        DebugService debug = runtime.sessions().debug();
        if (debug.subscribers().contains(player.getUUID())) {
            deferred.remove(player.getUUID());
            send(runtime, player, requestId);
        }
    }

    public void onDisconnect(ServerRuntime runtime, ServerPlayer player) {
        closeMenu(runtime, player.getUUID());
    }

    private void sendOnTick(ServerRuntime runtime, ServerPlayer player, long requestId) {
        try {
            send(runtime, player, requestId);
        } catch (RuntimeException failure) {
            // A snapshot that cannot be encoded is a bug in one frame, not a reason to stop the
            // server tick: close that viewer's menu and keep the rest of the world running.
            FriendaiMod.LOGGER.warn("companion snapshot failed for {}", player.getUUID(), failure);
            closeMenu(runtime, player.getUUID());
        }
    }

    private void send(ServerRuntime runtime, ServerPlayer player, long requestId) {
        DebugService debug = runtime.sessions().debug();
        UUID owner = player.getUUID();
        Selection selected = viewed.get(owner);
        CompanionId target = SnapshotBuilder.menuTarget(runtime, owner, selected == null ? null : selected.target())
                .orElse(null);
        CompanionSnapshot snapshot = SnapshotBuilder.buildForTarget(runtime, player, target, debug.lastSent(owner));
        CompanionSnapshotView.Target shown =
                runtime.protocolConnections().supports(player, ProtocolCapabilities.SNAPSHOT_TARGET)
                        ? new CompanionSnapshotView.Target(
                                target == null ? null : target.value(), selected == null ? 0 : selected.requestId())
                        : null;
        List<LogEntry> log = snapshot.newLog();
        boolean snapshotSent = runtime.protocolConnections()
                .sendView(
                        player,
                        ProtocolFamily.CONTROL,
                        encoder.encode(
                                CompanionSnapshotProtocolAdapter.toProtocol(snapshot, shown),
                                Operators.isOperator(player),
                                requestId));
        boolean mapSent = runtime.protocolConnections()
                .sendView(
                        player,
                        ProtocolFamily.CONTROL,
                        TerrainMapProtocolCodec.encode(terrainMap(runtime, player, owner), requestId));
        if (snapshotSent && mapSent && !log.isEmpty()) {
            // A refused frame did not deliver those lines, so the viewer must receive them on the next one.
            debug.markSent(owner, log.get(log.size() - 1).id());
        }
        lastPush.put(owner, tick);
    }

    /**
     * The viewer's projection. Its cells and marks only change when the owner's grid does, and its freshness flags age
     * slowly, so a push reuses the last build until the grid generation, the dimension or the freshness bucket moves.
     */
    private TerrainMapView terrainMap(ServerRuntime runtime, ServerPlayer player, UUID owner) {
        String dimension = player.level().dimension().identifier().toString();
        long now = player.level().getGameTime();
        TerrainGrid grid = runtime.terrainSampler().grid(owner);
        MapCache cached = maps.get(owner);
        if (cached != null
                && cached.dimension().equals(dimension)
                && cached.generation() == grid.generation()
                && now - cached.builtTick() < MAP_REBUILD_TICKS) {
            return cached.view();
        }
        TerrainMapView view = TerrainMapView.from(
                grid,
                dimension,
                owner.getMostSignificantBits() ^ grid.generation(),
                now,
                20L * 60L * 5L,
                TerrainMapView.MAX_CELLS);
        maps.put(owner, new MapCache(dimension, grid.generation(), now, view));
        return view;
    }
}
