package dev.friendai.server.net;

import dev.friendai.features.memory.CompanionDescription;
import dev.friendai.features.memory.CompanionProfile;
import dev.friendai.features.memory.MemoryBook;
import dev.friendai.features.memory.MemoryView;
import dev.friendai.features.memory.MemoryViewBuilder;
import dev.friendai.features.memory.MenuStatus;
import dev.friendai.features.memory.PendingFact;
import dev.friendai.features.memory.PlayerRef;
import dev.friendai.features.memory.transcript.Speaker;
import dev.friendai.features.memory.transcript.TranscriptEntry;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.memory.MemoryProtocolViewCodec;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Pushes the memory view to players who have the tab open: on demand with a status, and on changes. */
public final class MemoryViewStream {
    private static final int INTERVAL_TICKS = 10;
    private static final int TRANSCRIPT_ROWS = 20;
    private int counter;
    private int viewEpoch;
    private List<UUID> lastOnline = List.of();
    private int lastConfig;

    public MemoryViewStream() {}

    /** Registers the viewer and sends the current view immediately. */
    public void open(ServerRuntime runtime, ServerPlayer player) {
        open(runtime, player, 0);
    }

    public void open(ServerRuntime runtime, ServerPlayer player, long requestId) {
        runtime.memoryViewers().open(player.getUUID());
        sendNow(runtime, player, Optional.empty(), requestId);
    }

    public void close(ServerRuntime runtime, ServerPlayer player) {
        runtime.memoryViewers().close(player.getUUID());
    }

    /** Sends a fresh view carrying the result of a request, if the player has the tab open. */
    public void sendNow(ServerRuntime runtime, ServerPlayer player, Optional<MenuStatus> status) {
        sendNow(runtime, player, status, 0);
    }

    public void sendNow(ServerRuntime runtime, ServerPlayer player, Optional<MenuStatus> status, long requestId) {
        if (runtime.memoryViewers().isOpen(player.getUUID())) {
            send(runtime, player, status, requestId);
        }
    }

    /** Every {@link #INTERVAL_TICKS} ticks, sends a status-free view to viewers whose book changed. */
    public void tick(ServerRuntime runtime) {
        MinecraftServer server = runtime.server();
        if (++counter % INTERVAL_TICKS != 0) {
            return;
        }
        var viewers = runtime.memoryViewers();
        int epoch = currentEpoch(runtime, server);
        for (UUID uuid : viewers.viewers()) {
            ServerPlayer player = server.getPlayerList().getPlayer(uuid);
            if (player == null) {
                viewers.close(uuid);
                continue;
            }
            if (viewers.needsUpdate(uuid, revisionOf(runtime, uuid), epoch)) {
                send(runtime, player, Optional.empty(), 0);
            }
        }
    }

    /**
     * Bumps the view epoch when something the view shows but the book does not record changed: who is
     * online (names and the online flag, and guests that stop being listed) or the memory config.
     */
    private int currentEpoch(ServerRuntime runtime, MinecraftServer server) {
        List<UUID> online = new ArrayList<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            online.add(player.getUUID());
        }
        online.sort(null);
        int config = Objects.hash(
                runtime.config().memory.enabled,
                runtime.config().memory.limits().maxFactChars(),
                runtime.config().memory.limits().maxFactsPerPlayer(),
                runtime.config().memory.limits().maxWorldFacts());
        if (!online.equals(lastOnline) || config != lastConfig) {
            lastOnline = List.copyOf(online);
            lastConfig = config;
            viewEpoch++;
        }
        return viewEpoch;
    }

    public void onDisconnect(ServerRuntime runtime, ServerPlayer player) {
        runtime.memoryViewers().close(player.getUUID());
    }

    private void send(ServerRuntime runtime, ServerPlayer player, Optional<MenuStatus> status, long requestId) {
        UUID uuid = player.getUUID();
        MemoryBook book = runtime.memory().book(uuid);
        List<PlayerRef> online = new ArrayList<>();
        for (ServerPlayer other : player.level().getServer().getPlayerList().getPlayers()) {
            online.add(new PlayerRef(other.getUUID(), other.getName().getString()));
        }
        CompanionId target = SnapshotBuilder.selectedCompanion(runtime, uuid).orElse(null);
        CompanionProfile ownerProfile = runtime.profiles().profile(uuid);
        CompanionDescription description = runtime.profiles().description(target, uuid);
        MemoryView view = MemoryViewBuilder.build(
                book,
                uuid,
                player.getName().getString(),
                online,
                runtime.config().memory.enabled,
                runtime.config().memory.limits(),
                status,
                new CompanionProfile(ownerProfile.name(), description, ownerProfile.ownerProfile()),
                runtime.config().companion.description,
                transcriptRows(runtime, uuid),
                pendingRows(runtime, uuid, book),
                runtime.sessions().redactor());
        boolean sent = runtime.protocolConnections()
                .sendView(player, ProtocolFamily.MEMORY, MemoryProtocolViewCodec.encodeFitting(view, requestId));
        if (sent) runtime.memoryViewers().markSent(uuid, revisionOf(runtime, uuid), viewEpoch);
    }

    /** Everything the view shows that changes independently: facts, profile, selected companion and transcript. */
    private static long revisionOf(ServerRuntime runtime, UUID uuid) {
        CompanionId target = SnapshotBuilder.selectedCompanion(runtime, uuid).orElse(null);
        long revision = runtime.memory().book(uuid).revision()
                + runtime.profiles().revision(uuid)
                + runtime.profiles().descriptionRevision(target, uuid)
                + runtime.transcripts().book(uuid).revision();
        // The selection itself changes which description is shown even when both revisions are zero.
        long selection = target == null
                ? 0
                : target.value().getMostSignificantBits()
                        ^ Long.rotateLeft(target.value().getLeastSignificantBits(), 32);
        return revision * 31 + selection;
    }

    /**
     * The newest transcript lines of the viewer's own conversations, inside the configured retention window; the
     * codec caps them again on the wire. An entry that aged out while the panel was open disappears on the next
     * revision push even when nobody wrote anything.
     */
    /**
     * Bounded pending inferred proposals for review. Source links survive only while the public owner transcript
     * lines they name are still retained; a proposal whose named sources are gone is omitted instead of shown with a
     * dead or private link.
     */
    private static List<MemoryView.PendingRow> pendingRows(ServerRuntime runtime, UUID owner, MemoryBook book) {
        if (!runtime.config().memory.enabled) return List.of();
        List<PendingFact> pending = book.pendingFacts();
        if (pending.isEmpty()) return List.of();
        UnaryOperator<String> redact = runtime.sessions().redactor();
        long now = System.currentTimeMillis();
        Map<Long, TranscriptEntry> eligible = new HashMap<>();
        for (TranscriptEntry entry : runtime.transcripts().book(owner).all(500, now)) {
            if (entry.playerUuid().equals(owner)
                    && entry.speaker() == Speaker.PLAYER
                    && entry.audience().broadcast()) {
                eligible.put(entry.id(), entry);
            }
        }
        List<MemoryView.PendingRow> rows = new ArrayList<>();
        for (PendingFact proposal : pending) {
            if (rows.size() >= MemoryBook.MAX_PENDING_FACTS) break;
            List<Long> links = new ArrayList<>();
            for (Long id : proposal.sourceEntryIds()) {
                if (eligible.containsKey(id)) links.add(id);
            }
            if (!proposal.sourceEntryIds().isEmpty() && links.isEmpty()) continue;
            rows.add(new MemoryView.PendingRow(
                    proposal.id(), proposal.category(), redact.apply(proposal.text()), links));
        }
        return List.copyOf(rows);
    }

    private static List<MemoryView.TranscriptRow> transcriptRows(ServerRuntime runtime, UUID owner) {
        UnaryOperator<String> redact = runtime.sessions().redactor();
        List<MemoryView.TranscriptRow> rows = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (TranscriptEntry entry : runtime.transcripts().book(owner).all(TRANSCRIPT_ROWS, now)) {
            rows.add(new MemoryView.TranscriptRow(
                    entry.id(),
                    entry.playerUuid().toString(),
                    entry.playerName(),
                    entry.speaker() == Speaker.COMPANION,
                    redact.apply(entry.text()),
                    entry.atMillis()));
        }
        return rows;
    }
}
