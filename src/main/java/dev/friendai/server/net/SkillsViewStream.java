package dev.friendai.server.net;

import dev.friendai.features.instructions.*;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.instructions.SkillProtocolViewCodec;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Server-scoped subscriptions; disconnect/server disposal cannot retain another world's viewers. */
public final class SkillsViewStream {
    private record Query(int page, String selected) {}

    /** What the viewer's last delivered view showed, so an idle tab builds and sends nothing. */
    private record Sent(long revision, int page, String selected, CompanionId target, boolean enabled) {}

    private static final Map<MinecraftServer, Map<UUID, Query>> QUERIES = new WeakHashMap<>();
    private static final Map<MinecraftServer, Map<UUID, Sent>> SENT = new WeakHashMap<>();

    private SkillsViewStream() {}

    private static Map<UUID, Query> queries(MinecraftServer server) {
        return QUERIES.computeIfAbsent(server, s -> new HashMap<>());
    }

    private static Map<UUID, Sent> sent(MinecraftServer server) {
        return SENT.computeIfAbsent(server, s -> new HashMap<>());
    }

    public static boolean isOpen(ServerPlayer p) {
        return queries(p.level().getServer()).containsKey(p.getUUID());
    }

    public static void subscribe(ServerPlayer p, int page, String selected) {
        queries(p.level().getServer()).put(p.getUUID(), new Query(page, selected));
        // A fresh open always gets a fresh view, even if the previous subscription already sent the same data.
        sent(p.level().getServer()).remove(p.getUUID());
    }

    /** Changes only the catalogue page; the current selection and its detail stay valid. */
    public static void page(ServerPlayer p, int page) {
        Map<UUID, Query> map = queries(p.level().getServer());
        Query current = map.get(p.getUUID());
        if (current != null) map.put(p.getUUID(), new Query(page, current.selected()));
    }

    /** Changes only the selection; the current page is retained. */
    public static void select(ServerPlayer p, String selected) {
        Map<UUID, Query> map = queries(p.level().getServer());
        Query current = map.get(p.getUUID());
        if (current != null) map.put(p.getUUID(), new Query(current.page(), selected));
    }

    public static void open(ServerRuntime runtime, ServerPlayer p, int page, String selected) {
        subscribe(p, page, selected);
        sendNow(runtime, p, null);
    }

    public static void close(ServerPlayer p) {
        queries(p.level().getServer()).remove(p.getUUID());
        sent(p.level().getServer()).remove(p.getUUID());
    }

    /** Current catalogue page of an open subscription; zero when the player has none. */
    public static int pageOf(ServerPlayer p) {
        Query query = queries(p.level().getServer()).get(p.getUUID());
        return query == null ? 0 : query.page();
    }

    /** Current selected skill id of an open subscription; empty when the player has none selected. */
    public static String selectionOf(ServerPlayer p) {
        Query query = queries(p.level().getServer()).get(p.getUUID());
        return query == null ? "" : query.selected();
    }

    /**
     * Answers a rate-limited request with the smallest typed refusal the instructions protocol already carries. It
     * reads no catalogue, profile or detail state, so a burst of rejected mutations cannot turn into repeated full
     * view builds; the connected client keeps its current view because an unsuccessful view carries no page data,
     * while the next scheduled tick still refreshes an open subscription authoritatively.
     */
    public static void sendRefusal(ServerRuntime runtime, ServerPlayer p, String statusKey, long requestId) {
        if (!isOpen(p)) return;
        var view = new SkillView(
                        false,
                        0,
                        0,
                        0,
                        List.of(),
                        null,
                        dev.friendai.features.memory.CompanionDescription.EMPTY,
                        dev.friendai.features.memory.OwnerProfile.EMPTY,
                        statusKey,
                        false,
                        "")
                .withResponseId(requestId);
        runtime.protocolConnections()
                .sendView(p, ProtocolFamily.INSTRUCTIONS, SkillProtocolViewCodec.encode(view, requestId));
    }

    public static void sendNow(ServerRuntime runtime, ServerPlayer p, SkillActionResult result) {
        sendNow(runtime, p, result, 0);
    }

    public static void sendNow(ServerRuntime runtime, ServerPlayer p, SkillActionResult result, long requestId) {
        var server = runtime.server();
        var query = queries(server).get(p.getUUID());
        if (!isOpen(p) || query == null) return;
        if (result != null && result.skill().isPresent()) {
            query = new Query(query.page(), result.skill().get().id());
            queries(server).put(p.getUUID(), query);
        }
        try {
            var service = runtime.skills();
            var local = service.store().book(p.getUUID());
            var profile = runtime.profiles().profile(p.getUUID());
            var target = SnapshotBuilder.selectedCompanion(runtime, p.getUUID()).orElse(null);
            long revision = local.revision()
                    + service.store().global().revision()
                    + runtime.profiles().revision(p.getUUID())
                    + runtime.profiles().descriptionRevision(target, p.getUUID());
            var view = SkillViewBuilder.build(
                    runtime.config().skills.enabled,
                    revision,
                    service.listed(p.getUUID()),
                    local.disabledIds(),
                    query.page(),
                    query.selected(),
                    runtime.profiles().description(target, p.getUUID()),
                    profile.ownerProfile(),
                    result);
            boolean delivered = runtime.protocolConnections()
                    .sendView(
                            p,
                            ProtocolFamily.INSTRUCTIONS,
                            SkillProtocolViewCodec.encode(view.withResponseId(requestId), requestId));
            if (delivered) {
                sent(server)
                        .put(
                                p.getUUID(),
                                new Sent(
                                        revision,
                                        query.page(),
                                        query.selected(),
                                        target,
                                        runtime.config().skills.enabled));
            }
        } catch (RuntimeException e) {
            var view = new SkillView(
                    false,
                    0,
                    0,
                    0,
                    List.of(),
                    null,
                    dev.friendai.features.memory.CompanionDescription.EMPTY,
                    dev.friendai.features.memory.OwnerProfile.EMPTY,
                    "friendai.menu.skills.invalid",
                    false,
                    "");
            runtime.protocolConnections()
                    .sendView(
                            p,
                            ProtocolFamily.INSTRUCTIONS,
                            SkillProtocolViewCodec.encode(view.withResponseId(requestId), requestId));
        }
    }

    public static void tick(ServerRuntime runtime) {
        MinecraftServer server = runtime.server();
        if (server.getTickCount() % 10 != 0) return;
        Map<UUID, Query> queries = queries(server);
        Map<UUID, Sent> sent = sent(server);
        for (UUID id : List.copyOf(queries.keySet())) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p == null) {
                queries.remove(id);
                sent.remove(id);
                continue;
            }
            Query query = queries.get(id);
            try {
                if (!fingerprint(runtime, id, query).equals(sent.get(id))) {
                    sendNow(runtime, p, null, 0);
                }
            } catch (RuntimeException failure) {
                // A broken view still reaches the existing error-frame path through sendNow.
                sendNow(runtime, p, null, 0);
            }
        }
    }

    /** Everything a periodic view shows: the data revisions, the selected body, the query and the enabled switch. */
    private static Sent fingerprint(ServerRuntime runtime, UUID owner, Query query) {
        var service = runtime.skills();
        var local = service.store().book(owner);
        var target = SnapshotBuilder.selectedCompanion(runtime, owner).orElse(null);
        long revision = local.revision()
                + service.store().global().revision()
                + runtime.profiles().revision(owner)
                + runtime.profiles().descriptionRevision(target, owner);
        return new Sent(revision, query.page(), query.selected(), target, runtime.config().skills.enabled);
    }

    public static void onDisconnect(ServerPlayer p) {
        close(p);
    }
}
