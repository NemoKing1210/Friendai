package dev.friendai.infrastructure.persistence.memory;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.friendai.features.memory.CompanionDescription;
import dev.friendai.features.memory.CompanionProfile;
import dev.friendai.features.memory.CompanionProfileRepository;
import dev.friendai.features.memory.OwnerProfile;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.companion.CompanionName;
import dev.friendai.foundation.persistence.StoreCodec;
import dev.friendai.foundation.persistence.StoreWriteStatus;
import dev.friendai.foundation.persistence.UnsupportedStoreVersionException;
import dev.friendai.infrastructure.persistence.OwnerFilePolicy;
import dev.friendai.infrastructure.persistence.OwnerFileStore;
import dev.friendai.infrastructure.persistence.OwnerStoreWriter;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Independent owner profile files and per-companion description files.
 *
 * <p>The owner profile keeps the companion name, language and address, and its description is the fallback for a
 * companion that has no record of its own yet. A companion description lives in
 * {@code <directory>/companions/<companion-id>.json}; saving one, including an explicit blank that resets the
 * personality, creates a record so the legacy owner description cannot reappear.
 */
public final class CompanionProfileStore implements CompanionProfileRepository, AutoCloseable {
    public static final int FORMAT_VERSION = 1;
    private static final long MAX_FILE_BYTES = 64 * 1024;
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();
    private final OwnerFileStore<ProfileState> store;
    private final OwnerFileStore<DescriptionState> descriptions;

    public CompanionProfileStore(Path directory, OwnerStoreWriter writer) {
        this(OwnerFileStore.Factory.borrowing(writer), directory);
    }

    public CompanionProfileStore(OwnerFileStore.Factory stores, Path directory) {
        store = stores.create(directory, new Codec(), new Policy<ProfileState>());
        descriptions =
                stores.create(directory.resolve("companions"), new DescriptionCodec(), new Policy<DescriptionState>());
    }

    /**
     * A newer file stays untouched and read-only and the profile reads empty instead of throwing: the server tick
     * asks for it every second through the menu streams, and a newer record must not take the tick down.
     */
    private static final class Policy<T> implements OwnerFilePolicy<T> {
        @Override
        public boolean emptyOnUnsupportedVersion() {
            return true;
        }
    }

    @Override
    public CompanionProfile profile(UUID owner) {
        ProfileFile file = store.book(owner).record;
        String name =
                file.name() == null ? null : CompanionName.parse(file.name()).orElseThrow();
        return new CompanionProfile(
                name,
                new CompanionDescription(file.summary(), file.details()),
                new OwnerProfile(file.language(), file.address()));
    }

    @Override
    public void save(UUID owner, CompanionProfile profile) {
        ProfileState state = store.book(owner);
        ProfileFile previous = state.record;
        ProfileFile updated = new ProfileFile(
                FORMAT_VERSION,
                previous.revision() + 1,
                profile.name(),
                profile.description().summary(),
                profile.description().details(),
                profile.ownerProfile().language(),
                profile.ownerProfile().address());
        validate(updated);
        state.record = updated;
    }

    @Override
    public long revision(UUID owner) {
        return store.book(owner).record.revision();
    }

    @Override
    public CompanionDescription description(CompanionId companion, UUID owner) {
        if (companion == null) {
            return profile(owner).description();
        }
        DescriptionFile file = descriptions.book(companion.value()).record;
        if (file == null || !file.owner().equals(owner)) {
            return profile(owner).description();
        }
        return new CompanionDescription(file.summary(), file.details());
    }

    @Override
    public void saveDescription(CompanionId companion, UUID owner, CompanionDescription description) {
        if (description == null) {
            throw new IllegalArgumentException("Companion description must not be null.");
        }
        if (companion == null) {
            CompanionProfile profile = profile(owner);
            save(owner, new CompanionProfile(profile.name(), description, profile.ownerProfile()));
            return;
        }
        DescriptionState state = descriptions.book(companion.value());
        DescriptionFile previous = state.record;
        if (previous != null && !previous.owner().equals(owner)) {
            throw new IllegalArgumentException("Companion description belongs to another owner.");
        }
        DescriptionFile updated = new DescriptionFile(
                FORMAT_VERSION,
                (previous == null ? 0 : previous.revision()) + 1,
                owner,
                description.summary(),
                description.details());
        validate(updated);
        state.record = updated;
    }

    @Override
    public long descriptionRevision(CompanionId companion, UUID owner) {
        if (companion == null) {
            return revision(owner);
        }
        DescriptionFile file = descriptions.book(companion.value()).record;
        if (file == null || !file.owner().equals(owner)) {
            return 0;
        }
        return file.revision();
    }

    public StoreWriteStatus status(UUID owner) {
        return store.status(owner);
    }

    public void flushIfDue() {
        store.flushIfDue();
        descriptions.flushIfDue();
    }

    public void flushAll() {
        store.flushAll();
        descriptions.flushAll();
    }

    @Override
    public void close() {
        descriptions.close();
        store.close();
    }

    private record ProfileFile(
            int formatVersion,
            long revision,
            String name,
            String summary,
            String details,
            String language,
            String address) {
        static ProfileFile empty() {
            return new ProfileFile(FORMAT_VERSION, 0, null, "", "", "auto", "");
        }
    }

    private static final class ProfileState {
        private ProfileFile record = ProfileFile.empty();
    }

    private record DescriptionFile(int formatVersion, long revision, UUID owner, String summary, String details) {}

    /** An absent record stays null so an empty description differs from a saved blank one. */
    private static final class DescriptionState {
        private DescriptionFile record;
    }

    private static long length(String value) {
        return value == null ? 0L : value.length();
    }

    private static void validate(ProfileFile file) {
        if (file.revision() < 0) throw new IllegalArgumentException("Invalid profile revision.");
        if (file.name() != null && CompanionName.parse(file.name()).isEmpty())
            throw new IllegalArgumentException("Invalid companion name.");
        if (file.summary() == null || file.details() == null || file.language() == null || file.address() == null)
            throw new IllegalArgumentException("Profile fields must not be null.");
        new CompanionDescription(file.summary(), file.details());
        new OwnerProfile(file.language(), file.address());
    }

    private static void validate(DescriptionFile file) {
        if (file.owner() == null) throw new IllegalArgumentException("Invalid companion description owner.");
        if (file.revision() < 0) throw new IllegalArgumentException("Invalid companion description revision.");
        if (file.summary() == null || file.details() == null)
            throw new IllegalArgumentException("Companion description fields must not be null.");
        new CompanionDescription(file.summary(), file.details());
    }

    private static final class Codec implements StoreCodec<ProfileState> {
        @Override
        public ProfileState load(String json) {
            ProfileState state = new ProfileState();
            if (json == null) return state;
            ProfileFile file = GSON.fromJson(json, ProfileFile.class);
            if (file == null) throw new IllegalArgumentException("Empty profile file.");
            if (file.formatVersion() > FORMAT_VERSION) throw new UnsupportedStoreVersionException();
            if (file.formatVersion() != FORMAT_VERSION) {
                // A missing or zero version is a truncated or hand-written file: that is corruption, so the store
                // backs it up before starting clean.
                throw new IllegalArgumentException("Unsupported profile format version " + file.formatVersion());
            }
            validate(file);
            state.record = file;
            return state;
        }

        @Override
        public String save(ProfileState value) {
            return GSON.toJson(value.record);
        }

        @Override
        public StoreCodec.Encoder capture(ProfileState value) {
            ProfileFile snapshot = value.record;
            long estimate = 128L
                    + length(snapshot.name())
                    + length(snapshot.summary())
                    + length(snapshot.details())
                    + length(snapshot.language())
                    + length(snapshot.address());
            return new StoreCodec.Encoder(estimate, () -> GSON.toJson(snapshot));
        }

        @Override
        public long revision(ProfileState value) {
            return value.record.revision();
        }

        @Override
        public long maxBytes() {
            return MAX_FILE_BYTES;
        }
    }

    private static final class DescriptionCodec implements StoreCodec<DescriptionState> {
        @Override
        public DescriptionState load(String json) {
            DescriptionState state = new DescriptionState();
            if (json == null) return state;
            DescriptionFile file = GSON.fromJson(json, DescriptionFile.class);
            if (file == null) throw new IllegalArgumentException("Empty companion description file.");
            if (file.formatVersion() > FORMAT_VERSION) throw new UnsupportedStoreVersionException();
            if (file.formatVersion() != FORMAT_VERSION) {
                // A missing or zero version is a truncated or hand-written file: that is corruption, so the store
                // backs it up before starting clean.
                throw new IllegalArgumentException("Unsupported profile format version " + file.formatVersion());
            }
            validate(file);
            state.record = file;
            return state;
        }

        @Override
        public String save(DescriptionState value) {
            if (value.record == null) throw new IllegalArgumentException("No companion description to save.");
            return GSON.toJson(value.record);
        }

        @Override
        public StoreCodec.Encoder capture(DescriptionState value) {
            DescriptionFile snapshot = value.record;
            if (snapshot == null) throw new IllegalArgumentException("No companion description to save.");
            long estimate = 128L + length(snapshot.summary()) + length(snapshot.details());
            return new StoreCodec.Encoder(estimate, () -> GSON.toJson(snapshot));
        }

        @Override
        public long revision(DescriptionState value) {
            return value.record == null ? 0 : value.record.revision();
        }

        @Override
        public long maxBytes() {
            return MAX_FILE_BYTES;
        }
    }

    /** Write status per loaded owner and companion, for the runtime store-health view. */
    public Map<UUID, StoreWriteStatus> statuses() {
        Map<UUID, StoreWriteStatus> out = new LinkedHashMap<>(store.statuses());
        descriptions.statuses().forEach(out::putIfAbsent);
        return out;
    }
}
