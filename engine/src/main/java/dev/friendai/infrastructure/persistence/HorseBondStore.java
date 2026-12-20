package dev.friendai.infrastructure.persistence;

import dev.friendai.features.animals.HorseBondBook;
import dev.friendai.features.animals.HorseBondFile;
import dev.friendai.foundation.persistence.StoreCodec;
import dev.friendai.foundation.persistence.StoreWriteStatus;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

/**
 * Per-owner companion horse bond books with lazy loading, a five-second debounce and atomic replacement. One horse
 * bond is kept per owner; the format and validation live in {@link HorseBondFile}.
 */
public final class HorseBondStore implements AutoCloseable {
    private final OwnerFileStore<HorseBondBook> store;

    /** Production store borrowing the runtime's shared writer; closing never closes that writer. */
    public HorseBondStore(Path dir, OwnerStoreWriter writer) {
        this.store = OwnerFileStore.Factory.borrowing(writer).create(dir, new Codec(), new Policy());
    }

    /** Standalone store that owns its writer thread, for tests and tools without a server runtime. */
    public HorseBondStore(Path dir) {
        this.store = OwnerFileStore.withWriterThread(dir, new Codec(), new Policy());
    }

    public HorseBondBook book(UUID owner) {
        return store.book(owner);
    }

    public Map<UUID, StoreWriteStatus> statuses() {
        return store.statuses();
    }

    public void flushIfDue() {
        store.flushIfDue();
    }

    public void flushIfDue(long nowMillis) {
        store.flushIfDue(nowMillis);
    }

    public void flushAll() {
        store.flushAll();
    }

    public boolean dirty(UUID owner) {
        return store.dirty(owner);
    }

    @Override
    public void close() {
        store.close();
    }

    private static final class Policy implements OwnerFilePolicy<HorseBondBook> {
        @Override
        public boolean emptyOnUnsupportedVersion() {
            return true;
        }
    }

    private static final class Codec implements StoreCodec<HorseBondBook> {
        @Override
        public HorseBondBook load(String json) {
            if (json == null) return new HorseBondBook();
            return new HorseBondBook(HorseBondFile.decode(json));
        }

        @Override
        public String save(HorseBondBook book) {
            return HorseBondFile.encode(book.bonds()).toJson();
        }

        @Override
        public StoreCodec.Encoder capture(HorseBondBook book) {
            HorseBondFile snapshot = HorseBondFile.encode(book.bonds());
            return new StoreCodec.Encoder(snapshot.estimatedEncodedBytes(), snapshot::toJson);
        }

        @Override
        public long revision(HorseBondBook book) {
            return book.revision();
        }

        @Override
        public long maxBytes() {
            return HorseBondFile.MAX_BYTES;
        }
    }
}
