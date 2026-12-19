package dev.friendai.foundation.persistence;

import java.io.IOException;
import java.io.Reader;

/** JSON format for one owner's value. */
public interface StoreCodec<T> {
    /**
     * Decodes one owner's file.
     *
     * @param json persisted text, or {@code null} when the owner has no readable file yet;
     *             in that case a fresh empty value must be returned
     */
    T load(String json);

    /** Bounded text decoding; streaming codecs may override this without buffering the whole document. */
    default T load(Reader reader) throws IOException {
        StringBuilder json = new StringBuilder();
        char[] buffer = new char[4096];
        int count;
        while ((count = reader.read(buffer)) != -1) {
            if ((long) json.length() + count > maxBytes()) throw new IOException("Store input exceeds limit.");
            json.append(buffer, 0, count);
        }
        return load(json.toString());
    }

    /** Encodes an immutable snapshot of {@code value}. */
    String save(T value);

    /**
     * Captures an immutable snapshot detached from the mutable value so its JSON encoding can run on the writer
     * thread instead of the owning server tick. Returns null by default: the store then encodes through
     * {@link #save(Object)} on the owning thread. A non-null capture must not reference live value state because the
     * encoder runs after the caller may mutate it.
     */
    default Encoder capture(T value) {
        return null;
    }

    /** One detached snapshot whose text encoding may run on the writer thread; the hint only budgets one flush. */
    final class Encoder {
        private final long estimatedBytes;
        private final java.util.function.Supplier<String> encode;

        public Encoder(long estimatedBytes, java.util.function.Supplier<String> encode) {
            this.estimatedBytes = Math.max(0L, estimatedBytes);
            this.encode = java.util.Objects.requireNonNull(encode, "encode");
        }

        /** Cheap byte estimate for the per-flush capture budget; zero when unknown. */
        public long estimatedBytes() {
            return estimatedBytes;
        }

        /** Produces the encoded JSON text; safe to call off the owning thread. */
        public String encode() {
            return encode.get();
        }
    }

    /** Monotonic revision; revisions already on disk are not written again. */
    long revision(T value);

    /**
     * Whether a value just loaded from disk already differs from the file (for example a book that pruned expired
     * rows at decode time) and should be rewritten by the next flush even without a new mutation.
     */
    default boolean rewriteAfterLoad(T value) {
        return false;
    }

    /** Largest file size in bytes accepted before decoding. */
    long maxBytes();
}
