package dev.friendai.infrastructure.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.memory.CompanionDescription;
import dev.friendai.features.memory.CompanionProfile;
import dev.friendai.features.memory.OwnerProfile;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.infrastructure.persistence.OwnerStoreWriter;
import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CompanionProfileStoreTest {
    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    private static final UUID C = UUID.fromString("00000000-0000-0000-0000-00000000000c");

    @TempDir
    Path dir;

    @Test
    void missingOwnerDefaultsDoNotWriteAndOwnersRoundTripIndependently() throws Exception {
        byte[] otherOwnerBefore;
        try (var writer = new OwnerStoreWriter();
                var store = new CompanionProfileStore(dir, writer)) {
            assertEquals(CompanionProfile.EMPTY, store.profile(A));
            assertFalse(Files.exists(dir.resolve(A + ".json")));
            store.save(A, profile("Mira", "Patient guide", "ru", "Alex"));
            store.save(B, profile("Pip", "Builder", "auto", ""));
            assertEquals(1, store.revision(A));
            assertEquals(1, store.revision(B));
        }
        otherOwnerBefore = Files.readAllBytes(dir.resolve(B + ".json"));
        try (var writer = new OwnerStoreWriter();
                var store = new CompanionProfileStore(dir, writer)) {
            store.save(A, profile("Mira II", "Patient guide", "ru", "Alex"));
        }
        assertTrue(
                java.util.Arrays.equals(otherOwnerBefore, Files.readAllBytes(dir.resolve(B + ".json"))),
                "saving A must leave B's record untouched");
        try (var writer = new OwnerStoreWriter();
                var reopened = new CompanionProfileStore(dir, writer)) {
            assertEquals(profile("Mira II", "Patient guide", "ru", "Alex"), reopened.profile(A));
            assertEquals(profile("Pip", "Builder", "auto", ""), reopened.profile(B));
        }
    }

    @Test
    void corruptAndUnsupportedRecordsRemainSafe() throws Exception {
        Path corrupt = dir.resolve(A + ".json");
        Files.createDirectories(dir);
        Files.writeString(corrupt, "{broken");
        try (var writer = new OwnerStoreWriter();
                var store = new CompanionProfileStore(dir, writer)) {
            assertEquals(CompanionProfile.EMPTY, store.profile(A));
            assertTrue(Files.exists(corrupt.resolveSibling(corrupt.getFileName() + ".bak")));
        }
        Path future = dir.resolve(B + ".json");
        String original = "{\"formatVersion\":99,\"revision\":4}";
        Files.writeString(future, original);
        try (var writer = new OwnerStoreWriter();
                var store = new CompanionProfileStore(dir, writer)) {
            // A newer file is read-only and serves an empty profile: the server tick asks for it every second.
            assertEquals(CompanionProfile.EMPTY, store.profile(B));
            assertEquals(original, Files.readString(future));
        }
        Path unwritten = dir.resolve(C + ".json");
        String zeroVersion = "{\"formatVersion\":0,\"revision\":1,\"name\":\"Old\"}";
        Files.writeString(unwritten, zeroVersion);
        try (var writer = new OwnerStoreWriter();
                var store = new CompanionProfileStore(dir, writer)) {
            // A missing/zero version is a corrupt file: it is backed up and replaced by an empty profile.
            assertEquals(CompanionProfile.EMPTY, store.profile(C));
            assertTrue(Files.exists(unwritten.resolveSibling(unwritten.getFileName() + ".bak")));
        }
    }

    @Test
    void semanticallyInvalidProfileIsBackedUpAndCannotBeOverwritten() throws Exception {
        Files.createDirectories(dir);
        Path original = dir.resolve(A + ".json");
        String invalid = "{\"formatVersion\":1,\"revision\":3,\"name\":null,\"summary\":\""
                + "x".repeat(2_049)
                + "\",\"details\":\"\",\"language\":\"auto\",\"address\":\"\"}";
        byte[] originalBytes = invalid.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(original, originalBytes);

        try (var writer = new OwnerStoreWriter();
                var store = new CompanionProfileStore(dir, writer)) {
            assertEquals(CompanionProfile.EMPTY, store.profile(A));
            assertEquals(
                    dev.friendai.foundation.persistence.StoreReadOnlyReason.CORRUPT,
                    store.status(A).readOnlyReason());
            assertTrue(Files.exists(original.resolveSibling(original.getFileName() + ".bak")));
            assertTrue(java.util.Arrays.equals(
                    originalBytes, Files.readAllBytes(original.resolveSibling(original.getFileName() + ".bak"))));

            store.save(A, profile("Mira", "Valid", "auto", ""));
            store.flushAll();
        }

        assertTrue(java.util.Arrays.equals(originalBytes, Files.readAllBytes(original)));
    }

    @Test
    void companionDescriptionsRoundTripAndFallBackToTheOwnerProfile() throws Exception {
        CompanionId companion = CompanionId.create();
        CompanionId other = CompanionId.create();
        try (var writer = new OwnerStoreWriter();
                var store = new CompanionProfileStore(dir, writer)) {
            store.save(A, profile("Mira", "Legacy owner personality", "ru", "Alex"));
            assertEquals(
                    new CompanionDescription("Legacy owner personality", "details"), store.description(companion, A));
            assertEquals(new CompanionDescription("Legacy owner personality", "details"), store.description(null, A));
            assertEquals(0, store.descriptionRevision(companion, A));

            store.saveDescription(companion, A, new CompanionDescription("Warm and curious", "Wears a red scarf"));
            assertEquals(
                    new CompanionDescription("Warm and curious", "Wears a red scarf"), store.description(companion, A));
            assertEquals(1, store.descriptionRevision(companion, A));
            assertEquals(
                    new CompanionDescription("Legacy owner personality", "details"),
                    store.description(other, A),
                    "a sibling without its own record keeps the legacy fallback");
            assertEquals(
                    "Legacy owner personality",
                    store.profile(A).description().summary(),
                    "saving a companion description leaves the owner profile alone");
            store.flushAll();
        }
        assertTrue(Files.exists(dir.resolve("companions").resolve(companion.value() + ".json")));
        try (var writer = new OwnerStoreWriter();
                var reopened = new CompanionProfileStore(dir, writer)) {
            assertEquals(
                    new CompanionDescription("Warm and curious", "Wears a red scarf"),
                    reopened.description(companion, A));
            assertEquals(1, reopened.descriptionRevision(companion, A));
            assertEquals(
                    new CompanionDescription("Legacy owner personality", "details"), reopened.description(other, A));
        }
    }

    @Test
    void explicitBlankCompanionDescriptionStaysBlankAfterReopen() throws Exception {
        CompanionId companion = CompanionId.create();
        try (var writer = new OwnerStoreWriter();
                var store = new CompanionProfileStore(dir, writer)) {
            store.save(A, profile("Mira", "Legacy owner personality", "ru", "Alex"));
            store.saveDescription(companion, A, new CompanionDescription("Temporary", ""));
            store.saveDescription(companion, A, CompanionDescription.EMPTY);
            assertEquals(CompanionDescription.EMPTY, store.description(companion, A));
            assertEquals(2, store.descriptionRevision(companion, A));
            store.flushAll();
        }
        assertTrue(Files.exists(dir.resolve("companions").resolve(companion.value() + ".json")));
        try (var writer = new OwnerStoreWriter();
                var reopened = new CompanionProfileStore(dir, writer)) {
            assertEquals(
                    CompanionDescription.EMPTY,
                    reopened.description(companion, A),
                    "an explicit clear must not resurrect the legacy description");
        }
    }

    @Test
    void companionDescriptionsAreIsolatedByOwner() throws Exception {
        CompanionId companion = CompanionId.create();
        try (var writer = new OwnerStoreWriter();
                var store = new CompanionProfileStore(dir, writer)) {
            store.saveDescription(companion, A, new CompanionDescription("A's companion", ""));
            store.save(B, profile("Pip", "B's legacy", "auto", ""));
            assertEquals(new CompanionDescription("A's companion", ""), store.description(companion, A));
            assertEquals(
                    new CompanionDescription("B's legacy", "details"),
                    store.description(companion, B),
                    "another owner never reads A's record");
            assertEquals(0, store.descriptionRevision(companion, B));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> store.saveDescription(companion, B, new CompanionDescription("Hijacked", "")));
            assertEquals(new CompanionDescription("A's companion", ""), store.description(companion, A));
        }
    }

    @Test
    void corruptAndFutureCompanionDescriptionFilesStaySafe() throws Exception {
        CompanionId corruptId = CompanionId.create();
        CompanionId futureId = CompanionId.create();
        Path companions = Files.createDirectories(dir.resolve("companions"));
        Path corrupt = companions.resolve(corruptId.value() + ".json");
        Files.writeString(corrupt, "{broken");
        Path future = companions.resolve(futureId.value() + ".json");
        String futureJson = "{\"formatVersion\":99,\"revision\":4}";
        Files.writeString(future, futureJson);
        try (var writer = new OwnerStoreWriter();
                var store = new CompanionProfileStore(dir, writer)) {
            store.save(A, profile("Mira", "Legacy fallback", "auto", ""));
            assertEquals(new CompanionDescription("Legacy fallback", "details"), store.description(corruptId, A));
            assertTrue(Files.exists(corrupt.resolveSibling(corrupt.getFileName() + ".bak")));
            // The future description falls back to the owner's own legacy description instead of throwing.
            assertEquals(new CompanionDescription("Legacy fallback", "details"), store.description(futureId, A));
            assertEquals(futureJson, Files.readString(future));
        }
    }

    private static CompanionProfile profile(String name, String summary, String language, String address) {
        return new CompanionProfile(
                name, new CompanionDescription(summary, "details"), new OwnerProfile(language, address));
    }

    @RepeatedTest(32)
    void profileWriterStopsBeforeItsDirectoryIsReleased() throws Exception {
        Path records = Files.createDirectory(dir.resolve("profiles"));
        var ownerFile = records.resolve(A + ".json");
        var writer = new OwnerStoreWriter();
        var thread = new AtomicReference<Thread>();
        var store = new CompanionProfileStore(records, writer);
        try (writer;
                store) {
            store.save(A, profile("Mira", "Patient guide", "ru", "Alex"));
            store.flushAll();
            assertTrue(
                    writer.trySubmit(() -> thread.set(Thread.currentThread())), "writer accepted the shutdown probe");
        }

        Thread worker = thread.get();
        assertTrue(worker != null, "the writer drained its queued work");
        worker.join(1_000);
        assertFalse(worker.isAlive(), "writer stopped before the directory was released");
        assertFalse(store.status(A).dirty(), "no outstanding profile write");
        try {
            Files.delete(ownerFile);
            deleteReleasedDirectory(records);
        } catch (IOException failure) {
            String files;
            try (var paths = Files.list(records)) {
                files = paths.map(Path::getFileName).toList().toString();
            } catch (IOException listingFailure) {
                failure.addSuppressed(listingFailure);
                files = "unavailable";
            }
            throw new AssertionError(
                    "Profile teardown failed; writer=" + worker.getState() + ", store=" + store.status(A)
                            + ", remaining files=" + files,
                    failure);
        }
        assertFalse(writer.trySubmit(() -> {
            throw new AssertionError("a closed writer cannot publish a new file");
        }));
        assertFalse(Files.exists(records), "the closed writer did not recreate the directory");
    }

    private static void deleteReleasedDirectory(Path directory) throws IOException, InterruptedException {
        for (int attempt = 0; ; attempt++) {
            try {
                Files.delete(directory);
                return;
            } catch (DirectoryNotEmptyException failure) {
                // Windows sometimes reports an empty directory as non-empty immediately after deletion.
                // A visible file is still a fixture failure. Only retry after joining the writer.
                if (attempt == 9 || !System.getProperty("os.name", "").startsWith("Windows")) throw failure;
                try (var remaining = Files.list(directory)) {
                    if (remaining.findAny().isPresent()) throw failure;
                }
                Thread.sleep(20);
            }
        }
    }
}
