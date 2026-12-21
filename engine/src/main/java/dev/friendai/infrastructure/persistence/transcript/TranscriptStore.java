package dev.friendai.infrastructure.persistence.transcript;

import dev.friendai.features.memory.transcript.TranscriptBook;
import dev.friendai.features.memory.transcript.TranscriptFile;
import dev.friendai.features.memory.transcript.TranscriptLimits;
import dev.friendai.foundation.persistence.StoreCodec;
import dev.friendai.foundation.persistence.StoreWriteStatus;
import dev.friendai.infrastructure.persistence.OwnerFilePolicy;
import dev.friendai.infrastructure.persistence.OwnerFileStore;
import dev.friendai.infrastructure.persistence.OwnerStoreWriter;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Per-owner conversation transcripts with lazy loading, a five-second debounce and atomic file replacement. The
 * behavior lives in {@link OwnerFileStore}: a missing file yields an empty book without touching disk, a corrupt
 * file recovers only after a successful backup, and unsupported, oversized and unreadable files stay read-only.
 * The limits are read from a supplier on every decode, so a lowered config cap applies to files already on disk.
 */
public final class TranscriptStore implements AutoCloseable {
    public static final long FLUSH_INTERVAL_MS = OwnerFileStore.FLUSH_INTERVAL_MS;
    /** How often retention is swept across the loaded books; expiry is coarse, so once a second is plenty. */
    public static final long MAINTAIN_INTERVAL_MILLIS = 1_000L;

    private final OwnerFileStore<TranscriptBook> store;
    private final Supplier<TranscriptLimits> limits;
    private final LongSupplier clock;
    /** The next wall-clock time the loaded set may be swept again. */
    private long nextMaintainMillis = Long.MIN_VALUE;

    public TranscriptStore(Path dir, TranscriptLimits limits) {
        this(dir, () -> limits, System::currentTimeMillis);
    }

    public TranscriptStore(Path dir, Supplier<TranscriptLimits> limits) {
        this(dir, limits, System::currentTimeMillis);
    }

    public TranscriptStore(Path dir, Supplier<TranscriptLimits> limits, LongSupplier clock) {
        this(dir, limits, clock, new OwnerStoreWriter(), OwnerFileStore.WriterOwnership.OWNED);
    }

    /** Production stores borrow the runtime writer; closing this store never closes it. */
    public TranscriptStore(Path dir, Supplier<TranscriptLimits> limits, OwnerStoreWriter writer) {
        this(dir, limits, System::currentTimeMillis, writer);
    }

    public TranscriptStore(Path dir, Supplier<TranscriptLimits> limits, LongSupplier clock, OwnerStoreWriter writer) {
        this(dir, limits, clock, writer, OwnerFileStore.WriterOwnership.BORROWED);
    }

    private TranscriptStore(
            Path dir,
            Supplier<TranscriptLimits> limits,
            LongSupplier clock,
            OwnerStoreWriter writer,
            OwnerFileStore.WriterOwnership ownership) {
        this.limits = limits;
        this.clock = clock;
        this.store = new OwnerFileStore<>(dir, new Codec(limits, clock), writer, ownership, new Policy());
    }

    /** Loads lazily; a missing file creates an empty in-memory book without touching disk. */
    public TranscriptBook book(UUID owner) {
        return store.book(owner);
    }

    public StoreWriteStatus status(UUID owner) {
        return store.status(owner);
    }

    /** One status per loaded owner, for the runtime health view. */
    public java.util.Map<UUID, StoreWriteStatus> statuses() {
        return store.statuses();
    }

    /**
     * Applies the currently configured bounds to every book this store already loaded, in place, so a lowered cap
     * reaches a live transcript instead of waiting for a restart. Call on the owning server thread; nothing is
     * written and a protected original stays read-only.
     */
    /** The store's clock: the one time source reads, load and maintenance share. */
    public long now() {
        return clock.getAsLong();
    }

    /** Keeps one owner's loaded transcript resident while a live session's observer holds it. */
    public void pinOwner(UUID owner) {
        store.pin(owner);
    }

    /** Releases the resident pin when the last session of the owner goes away. */
    public void unpinOwner(UUID owner) {
        store.unpin(owner);
    }

    /**
     * Expires aged-out lines in every book this store already loaded, bounded by the loaded set and each book's
     * head entry. A real removal bumps the book revision, so an open panel refreshes and the next flush rewrites
     * the file; an idle session therefore cannot keep expired lines alive without a write or a config reload.
     */
    public void maintain(long nowMillis) {
        // Retention is measured in seconds and the bounds are coarse: scanning every loaded book once a second is
        // enough, and an idle tick does not walk the whole loaded set.
        if (nowMillis < nextMaintainMillis) return;
        nextMaintainMillis = nowMillis + MAINTAIN_INTERVAL_MILLIS;
        store.forEachLoaded((owner, book) -> book.prune(nowMillis));
    }

    public void applyLimits(long nowMillis) {
        TranscriptLimits current = limits.get();
        if (current == null) {
            return;
        }
        store.forEachLoaded((owner, book) -> book.applyLimits(current, nowMillis));
    }

    public void flushIfDue(long nowMillis) {
        store.flushIfDue(nowMillis);
    }

    public void flushIfDue() {
        store.flushIfDue();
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

    /**
     * A transcript is not worth refusing a conversation for: a file written by a newer mod is left untouched and
     * read-only while the owner talks to an empty in-memory book.
     */
    private static final class Policy implements OwnerFilePolicy<TranscriptBook> {
        @Override
        public boolean emptyOnUnsupportedVersion() {
            return true;
        }
    }

    private static final class Codec implements StoreCodec<TranscriptBook> {
        private final Supplier<TranscriptLimits> limits;
        private final LongSupplier clock;

        Codec(Supplier<TranscriptLimits> limits, LongSupplier clock) {
            this.limits = limits;
            this.clock = clock;
        }

        @Override
        public TranscriptBook load(String json) {
            return json == null
                    ? new TranscriptBook(limits.get())
                    : TranscriptFile.decode(json, limits.get(), clock.getAsLong());
        }

        @Override
        public String save(TranscriptBook book) {
            return TranscriptFile.encode(book).toJson();
        }

        @Override
        public StoreCodec.Encoder capture(TranscriptBook book) {
            TranscriptFile snapshot = TranscriptFile.encode(book);
            return new StoreCodec.Encoder(snapshot.estimatedEncodedBytes(), snapshot::toJson);
        }

        @Override
        public long revision(TranscriptBook book) {
            return book.revision();
        }

        @Override
        public boolean rewriteAfterLoad(TranscriptBook book) {
            return book.isDirty();
        }

        @Override
        public long maxBytes() {
            return limits.get().maxFileBytes();
        }
    }
}
