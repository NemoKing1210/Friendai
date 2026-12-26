package dev.friendai.infrastructure.persistence.coordination;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.friendai.agent.coordination.ObjectiveSave;
import dev.friendai.foundation.persistence.StoreCodec;
import dev.friendai.foundation.persistence.StoreWriteStatus;
import dev.friendai.foundation.persistence.UnsupportedStoreVersionException;
import dev.friendai.infrastructure.persistence.OwnerFilePolicy;
import dev.friendai.infrastructure.persistence.OwnerFileStore;
import dev.friendai.infrastructure.persistence.OwnerStoreWriter;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Independently versioned owner shared-objective state, restored after a server restart. */
public final class ObjectiveStore implements AutoCloseable {
    public static final int FORMAT_VERSION = 1;
    private static final long MAX_BYTES = 128 * 1024;
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();
    private final OwnerFileStore<State> store;

    public ObjectiveStore(Path directory, OwnerStoreWriter writer) {
        this(OwnerFileStore.Factory.borrowing(writer), directory);
    }

    public ObjectiveStore(OwnerFileStore.Factory stores, Path directory) {
        store = stores.create(directory, new Codec(), new Policy());
    }

    public Optional<ObjectiveSave.Objective> load(UUID owner) {
        if (owner == null) return Optional.empty();
        String payload = store.book(owner).payload;
        return payload == null ? Optional.empty() : ObjectiveSave.decode(payload);
    }

    public void save(UUID owner, ObjectiveSave.Objective objective) {
        if (owner == null || objective == null) return;
        State state = store.book(owner);
        state.payload = ObjectiveSave.encode(objective);
        state.revision++;
    }

    public void clear(UUID owner) {
        if (owner == null) return;
        State state = store.book(owner);
        if (state.payload == null) return;
        state.payload = null;
        state.revision++;
    }

    public StoreWriteStatus status(UUID owner) {
        return store.status(owner);
    }

    public Map<UUID, StoreWriteStatus> statuses() {
        return store.statuses();
    }

    public void flushIfDue() {
        store.flushIfDue();
    }

    public void flushAll() {
        store.flushAll();
    }

    @Override
    public void close() {
        store.close();
    }

    private record File(int formatVersion, long revision, String payload) {}

    /** A newer file stays untouched and read-only; the tick reads no active objective instead of throwing. */
    private static final class Policy implements OwnerFilePolicy<State> {
        @Override
        public boolean emptyOnUnsupportedVersion() {
            return true;
        }
    }

    private static final class State {
        private long revision;
        private String payload;

        private File snapshot() {
            return new File(FORMAT_VERSION, revision, payload);
        }
    }

    private static final class Codec implements StoreCodec<State> {
        @Override
        public State load(String json) {
            State state = new State();
            if (json == null) return state;
            File file = GSON.fromJson(json, File.class);
            if (file == null) throw new IllegalArgumentException("Empty objective file.");
            if (file.formatVersion() != FORMAT_VERSION) throw new UnsupportedStoreVersionException();
            if (file.payload() != null && ObjectiveSave.decode(file.payload()).isEmpty()) {
                throw new IllegalArgumentException("Invalid objective payload.");
            }
            state.revision = Math.max(0, file.revision());
            state.payload = file.payload();
            return state;
        }

        @Override
        public String save(State value) {
            return GSON.toJson(value.snapshot());
        }

        @Override
        public StoreCodec.Encoder capture(State value) {
            File snapshot = value.snapshot();
            long estimate = snapshot.payload() == null ? 0L : snapshot.payload().length() + 64L;
            return new StoreCodec.Encoder(estimate, () -> GSON.toJson(snapshot));
        }

        @Override
        public long revision(State value) {
            return value.revision;
        }

        @Override
        public long maxBytes() {
            return MAX_BYTES;
        }
    }
}
