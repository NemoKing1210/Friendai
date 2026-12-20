package dev.friendai.infrastructure.persistence;

import dev.friendai.features.animals.PetBondBook;
import dev.friendai.features.animals.PetBondFile;
import dev.friendai.foundation.persistence.StoreCodec;
import dev.friendai.foundation.persistence.StoreWriteStatus;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

/**
 * Per-owner companion pet bond books with lazy loading, a five-second debounce and atomic replacement. A missing
 * file yields an empty book without touching disk; unsupported, corrupt and oversized files keep the store's
 * standard protection. The format and validation live in {@link PetBondFile}.
 */
public final class PetBondStore implements AutoCloseable {
    private final OwnerFileStore<PetBondBook> store;

    /** Production store borrowing the runtime's shared writer; closing never closes that writer. */
    public PetBondStore(Path dir, OwnerStoreWriter writer) {
        this.store = OwnerFileStore.Factory.borrowing(writer).create(dir, new Codec(), new Policy());
    }

    /** Standalone store that owns its writer thread, for tests and tools without a server runtime. */
    public PetBondStore(Path dir) {
        this.store = OwnerFileStore.withWriterThread(dir, new Codec(), new Policy());
    }

    public PetBondBook book(UUID owner) {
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

    /** A newer file stays in place read-only; the service sees an empty book instead. */
    private static final class Policy implements OwnerFilePolicy<PetBondBook> {
        @Override
        public boolean emptyOnUnsupportedVersion() {
            return true;
        }
    }

    private static final class Codec implements StoreCodec<PetBondBook> {
        @Override
        public PetBondBook load(String json) {
            if (json == null) return new PetBondBook();
            return new PetBondBook(PetBondFile.decode(json));
        }

        @Override
        public String save(PetBondBook book) {
            return PetBondFile.encode(book.bonds()).toJson();
        }

        @Override
        public StoreCodec.Encoder capture(PetBondBook book) {
            PetBondFile snapshot = PetBondFile.encode(book.bonds());
            return new StoreCodec.Encoder(snapshot.estimatedEncodedBytes(), snapshot::toJson);
        }

        @Override
        public long revision(PetBondBook book) {
            return book.revision();
        }

        @Override
        public long maxBytes() {
            return PetBondFile.MAX_BYTES;
        }
    }
}
