package dev.friendai.infrastructure.persistence.goals;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.friendai.agent.goal.GoalBoard;
import dev.friendai.agent.goal.GoalRepository;
import dev.friendai.agent.goal.GoalSave;
import dev.friendai.foundation.persistence.StoreCodec;
import dev.friendai.foundation.persistence.StoreWriteStatus;
import dev.friendai.foundation.persistence.UnsupportedStoreVersionException;
import dev.friendai.infrastructure.persistence.OwnerFilePolicy;
import dev.friendai.infrastructure.persistence.OwnerFileStore;
import dev.friendai.infrastructure.persistence.OwnerStoreWriter;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

/** Independently versioned owner goal boards. */
public final class GoalStore implements GoalRepository, AutoCloseable {
    public static final int FORMAT_VERSION = 1;
    private static final long MAX_BYTES = 64 * 1024;
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();
    private final OwnerFileStore<State> store;
    /**
     * Decoded boards per owner, bounded like the owner store's own book cache. Dropping an entry is safe: the payload
     * it was decoded from lives in {@link OwnerFileStore}, so the next read decodes the current record again.
     */
    private final Map<UUID, GoalBoard> boards = new java.util.LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, GoalBoard> eldest) {
            return size() > MAX_CACHED_BOARDS;
        }
    };

    /** The most decoded goal boards kept resident; matches the shared owner-book bound. */
    private static final int MAX_CACHED_BOARDS = 64;

    public GoalStore(Path directory, OwnerStoreWriter writer) {
        this(OwnerFileStore.Factory.borrowing(writer), directory);
    }

    public GoalStore(OwnerFileStore.Factory stores, Path directory) {
        store = stores.create(directory, new Codec(), new Policy());
    }

    @Override
    public GoalBoard board(UUID owner, int maxBackground, int maxReplans) {
        GoalBoard board = boards.computeIfAbsent(
                owner,
                id -> GoalSave.decode(store.book(id).payload, maxBackground, maxReplans)
                        .orElseGet(() -> new GoalBoard(maxBackground, maxReplans)));
        // A changed config limit applies to an already-loaded board instead of waiting for a restart.
        board.applyLimits(maxBackground, maxReplans);
        return board;
    }

    @Override
    public void save(UUID owner, GoalBoard board) {
        State state = store.book(owner);
        // Finished and retained state is part of the board too: nulling the payload when only active goals are gone
        // would lose the evidence `goal_met` reads.
        boolean nothing = board.all().isEmpty()
                && board.finished().isEmpty()
                && board.retainedGoalIds().isEmpty()
                && board.committedEvents().isEmpty();
        state.payload = nothing ? null : GoalSave.encode(board);
        state.revision++;
    }

    public StoreWriteStatus status(UUID owner) {
        return store.status(owner);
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

    /** A newer file stays untouched and read-only; the server tick reads an empty board instead of throwing. */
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
            if (file == null) throw new IllegalArgumentException("Empty goal file.");
            if (file.formatVersion() != FORMAT_VERSION) throw new UnsupportedStoreVersionException();
            if (file.payload() != null
                    && GoalSave.decode(file.payload(), Integer.MAX_VALUE, Integer.MAX_VALUE)
                            .isEmpty()) throw new IllegalArgumentException("Invalid goal payload.");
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

    /** Write status per loaded owner, for the runtime store-health view. */
    public java.util.Map<java.util.UUID, dev.friendai.foundation.persistence.StoreWriteStatus> statuses() {
        return store.statuses();
    }
}
