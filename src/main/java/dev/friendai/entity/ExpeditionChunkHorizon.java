package dev.friendai.entity;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;

/** One runtime-only, nonblocking chunk ticket for the next leg of each authorized expedition. */
public final class ExpeditionChunkHorizon {
    private static final long TIMEOUT_TICKS = 200;
    private static final TicketType TICKET =
            new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING | TicketType.FLAG_KEEP_DIMENSION_ACTIVE);
    private final MinecraftServer server;
    private final BooleanSupplier enabled;
    /** One lease per owner and holding companion; siblings never close each other's route ticket. */
    private record Holder(UUID owner, String companion) {}

    private final Map<Holder, Lease> owners = new HashMap<>();
    private final Map<Key, Integer> references = new HashMap<>();

    public ExpeditionChunkHorizon(MinecraftServer server, BooleanSupplier enabled) {
        this.server = server;
        this.enabled = enabled;
    }

    public synchronized Lease request(UUID owner, ServerLevel level, ChunkPos nextLegChunk) {
        return request(owner, "", level, nextLegChunk);
    }

    /**
     * Requests the next-leg ticket for one companion holder under the owner's expedition budget. Only that holder's
     * previous ticket is replaced, so a sibling journey keeps its own ticket.
     */
    public synchronized Lease request(UUID owner, String companion, ServerLevel level, ChunkPos nextLegChunk) {
        if (owner == null || level == null || nextLegChunk == null)
            throw new IllegalArgumentException("owner, level and chunk are required");
        Holder holder = new Holder(owner, companion == null ? "" : companion);
        closeHolder(holder);
        if (!enabled.getAsBoolean()) return Lease.disabled(this, holder, level, nextLegChunk);
        Key key = new Key(level.dimension().identifier().toString(), nextLegChunk.pack());
        int refs = references.merge(key, 1, Integer::sum);
        if (refs == 1) level.getChunkSource().addTicketWithRadius(TICKET, nextLegChunk, 2);
        Lease lease = new Lease(
                this, holder, level, nextLegChunk, key, server.overworld().getGameTime() + TIMEOUT_TICKS);
        owners.put(holder, lease);
        return lease;
    }

    public synchronized void tick() {
        if (!enabled.getAsBoolean()) {
            owners.keySet().stream().toList().forEach(this::closeHolder);
            return;
        }
        long now = server.overworld().getGameTime();
        owners.entrySet().stream()
                .filter(entry -> now >= entry.getValue().deadline)
                .map(java.util.Map.Entry::getKey)
                .toList()
                .forEach(this::closeHolder);
    }

    public synchronized void release(UUID owner) {
        closeOwner(owner);
    }

    /** Releases all outstanding runtime-only chunk tickets during server shutdown. */
    public synchronized void closeAll() {
        owners.keySet().stream().toList().forEach(this::closeHolder);
    }

    public synchronized int activeLeases() {
        return owners.size();
    }

    /**
     * Whether this owner holds a lease right now. A global count cannot answer that: the next leg of another owner
     * keeps a lease of its own at the same time.
     */
    public synchronized boolean holdsLease(UUID owner) {
        return owners.containsKey(owner);
    }

    public synchronized int ticketKeys() {
        return references.size();
    }

    private void closeOwner(UUID owner) {
        owners.entrySet().stream()
                .filter(entry -> entry.getKey().owner().equals(owner))
                .map(java.util.Map.Entry::getKey)
                .toList()
                .forEach(this::closeHolder);
    }

    private void closeHolder(Holder holder) {
        Lease lease = owners.remove(holder);
        if (lease != null) release(lease);
    }

    private synchronized void release(Lease lease) {
        if (lease.key == null || lease.closed) return;
        lease.closed = true;
        Integer refs = references.get(lease.key);
        if (refs == null || refs <= 1) {
            references.remove(lease.key);
            ServerLevel level = null;
            for (ServerLevel candidate : server.getAllLevels()) {
                if (candidate.dimension().identifier().toString().equals(lease.key.dimension())) {
                    level = candidate;
                    break;
                }
            }
            if (level != null)
                level.getChunkSource().removeTicketWithRadius(TICKET, ChunkPos.unpack(lease.key.chunk()), 2);
        } else references.put(lease.key, refs - 1);
    }

    private record Key(String dimension, long chunk) {}

    public static final class Lease implements AutoCloseable {
        private final ExpeditionChunkHorizon horizon;
        private final Holder owner;
        private final ServerLevel level;
        private final ChunkPos chunk;
        private final Key key;
        private final long deadline;
        private boolean closed;

        private Lease(
                ExpeditionChunkHorizon horizon,
                Holder owner,
                ServerLevel level,
                ChunkPos chunk,
                Key key,
                long deadline) {
            this.horizon = horizon;
            this.owner = owner;
            this.level = level;
            this.chunk = chunk;
            this.key = key;
            this.deadline = deadline;
        }

        private static Lease disabled(ExpeditionChunkHorizon horizon, Holder owner, ServerLevel level, ChunkPos chunk) {
            return new Lease(horizon, owner, level, chunk, null, 0);
        }

        public boolean ready() {
            return !closed && key != null && level.getChunkSource().getChunkNow(chunk.x(), chunk.z()) != null;
        }

        public boolean expired() {
            return closed || key == null || horizon.server.overworld().getGameTime() >= deadline;
        }

        public ChunkPos chunk() {
            return chunk;
        }

        @Override
        public void close() {
            if (key == null) {
                closed = true;
                return;
            }
            horizon.release(this);
            synchronized (horizon) {
                horizon.owners.remove(owner, this);
            }
        }
    }
}
