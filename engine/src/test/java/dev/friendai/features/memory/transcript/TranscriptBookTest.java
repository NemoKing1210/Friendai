package dev.friendai.features.memory.transcript;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.conversation.Audience;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TranscriptBookTest {
    private static final TranscriptLimits LIMITS = new TranscriptLimits(10, 40, 10_000, 64 * 1024);
    private static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID GUS = UUID.fromString("00000000-0000-0000-0000-0000000000a2");

    @Test
    void idsAreMonotonicAndTextIsNormalized() {
        TranscriptBook book = new TranscriptBook(LIMITS);
        TranscriptEntry first = book.add(ALEX, "Alex", Speaker.PLAYER, "  hello \n  there ", 1_000);
        TranscriptEntry second = book.add(ALEX, "Alex", Speaker.COMPANION, "hi", 2_000);
        assertEquals(1, first.id());
        assertEquals(2, second.id());
        assertEquals("hello there", first.text());
        assertEquals("Alex", first.playerName());
        assertNull(book.add(ALEX, "Alex", Speaker.PLAYER, "   ", 3_000));
    }

    @Test
    void countCapEvictsTheOldest() {
        TranscriptBook book = new TranscriptBook(new TranscriptLimits(2, 40, 10_000, 64 * 1024));
        book.add(ALEX, "Alex", Speaker.PLAYER, "one", 1_000);
        book.add(ALEX, "Alex", Speaker.PLAYER, "two", 2_000);
        book.add(ALEX, "Alex", Speaker.PLAYER, "three", 3_000);
        assertEquals(
                List.of(2L, 3L),
                book.snapshot().stream().map(TranscriptEntry::id).toList());
    }

    @Test
    void ageCapEvictsOldLines() {
        TranscriptBook book = new TranscriptBook(new TranscriptLimits(10, 40, 1_000, 64 * 1024));
        book.add(ALEX, "Alex", Speaker.PLAYER, "old", 10_000);
        book.add(ALEX, "Alex", Speaker.PLAYER, "new", 12_000);
        assertEquals(
                List.of("new"),
                book.snapshot().stream().map(TranscriptEntry::text).toList());
    }

    @Test
    void queryFiltersByPlayerWindowAndOrder() {
        TranscriptBook book = new TranscriptBook(LIMITS);
        book.add(ALEX, "Alex", Speaker.PLAYER, "a1", 1_000);
        book.add(ALEX, "Alex", Speaker.COMPANION, "a2", 2_000);
        book.add(GUS, "Gus", Speaker.PLAYER, "g1", 3_000);
        book.add(ALEX, "Alex", Speaker.PLAYER, "a3", 4_000);

        assertEquals(List.of("a1", "a2", "a3"), texts(book.query(ALEX, 0, 0, 10, false)));
        assertEquals(List.of("a3", "a2"), texts(book.query(ALEX, 0, 0, 2, true)));
        assertEquals(List.of("g1"), texts(book.query(GUS, 0, 0, 10, false)));
        assertEquals(List.of("a3"), texts(book.query(ALEX, 3_000, 0, 10, false)));
        assertEquals(List.of("a1"), texts(book.query(ALEX, 0, 2, 10, false)));
    }

    @Test
    void beforeIdPagesBackwardsWithoutRepeating() {
        TranscriptBook book = new TranscriptBook(LIMITS);
        for (int i = 1; i <= 4; i++) {
            book.add(ALEX, "Alex", Speaker.PLAYER, "m" + i, i * 1_000L);
        }
        assertEquals(List.of("m4", "m3"), texts(book.query(ALEX, 0, 0, 2, true)));
        assertEquals(List.of("m2", "m1"), texts(book.query(ALEX, 0, 3, 2, true)));
    }

    @Test
    void clearPlayerKeepsOtherConversations() {
        TranscriptBook book = new TranscriptBook(LIMITS);
        book.add(ALEX, "Alex", Speaker.PLAYER, "a", 1_000);
        book.add(GUS, "Gus", Speaker.PLAYER, "g", 2_000);
        assertEquals(1, book.clearPlayer(ALEX));
        assertEquals(
                List.of("g"),
                book.snapshot().stream().map(TranscriptEntry::text).toList());
        assertEquals(1, book.clearAll());
        assertTrue(book.snapshot().isEmpty());
    }

    @Test
    void summariesRoundTripInTheCurrentFormatAndClearWithTheTranscript() {
        TranscriptBook book = new TranscriptBook(LIMITS);
        book.add(ALEX, "Alex", Speaker.PLAYER, "hi", 1_000);
        book.setSummary(ALEX, Audience.PUBLIC, null, "Player: mine stone\nCompanion: on it", 1_000);
        assertEquals(
                Optional.of("Player: mine stone Companion: on it"),
                book.summary(ALEX, Audience.PUBLIC, null),
                "text is whitespace-normalized like lines");
        String json = TranscriptFile.encode(book).toJson();
        assertTrue(json.contains("\"summaries\""), json);

        TranscriptBook loaded = TranscriptFile.decode(json, LIMITS, 2_000);
        assertEquals(Optional.of("Player: mine stone Companion: on it"), loaded.summary(ALEX, Audience.PUBLIC, null));

        loaded.clearAll();
        assertTrue(loaded.summary(ALEX, Audience.PUBLIC, null).isEmpty());
        assertTrue(loaded.snapshot().isEmpty());
    }

    @Test
    void privateRowsDoNotStarveThePublicAudienceQuery() {
        TranscriptBook book = new TranscriptBook(new TranscriptLimits(20, 40, 10_000, 64 * 1024));
        book.add(ALEX, "Alex", Speaker.PLAYER, "public line", 1_000, Audience.PUBLIC);
        for (int i = 0; i < 6; i++) {
            book.add(ALEX, "Alex", Speaker.PLAYER, "private " + i, 2_000 + i, Audience.PRIVATE);
        }
        List<TranscriptEntry> publicRows = book.query(ALEX, 0, 0, 1, true, null, false);
        assertEquals(1, publicRows.size(), "the public row is found despite newer private rows");
        assertEquals("public line", publicRows.getFirst().text());
        List<TranscriptEntry> allRows = book.query(ALEX, 0, 0, 1, true, null, true);
        assertEquals("private 5", allRows.getFirst().text());
    }

    @Test
    void clearingOnePrincipalDropsOnlyItsSummary() {
        TranscriptBook book = new TranscriptBook(LIMITS);
        book.setSummary(ALEX, Audience.PUBLIC, null, "alex summary", 1_000);
        book.setSummary(GUS, Audience.PUBLIC, null, "gus summary", 1_000);
        book.clearPlayer(ALEX);
        assertTrue(book.summary(ALEX, Audience.PUBLIC, null).isEmpty());
        assertEquals(Optional.of("gus summary"), book.summary(GUS, Audience.PUBLIC, null));
    }

    @Test
    void oversizedTextIsCutAtTheLimit() {
        TranscriptBook book = new TranscriptBook(new TranscriptLimits(10, 5, 10_000, 64 * 1024));
        TranscriptEntry entry = book.add(ALEX, "Alex", Speaker.PLAYER, "abcdefgh", 1_000);
        assertEquals("abcd…", entry.text());
    }

    @Test
    void roundTripKeepsIdsAndNextId() {
        TranscriptBook book = new TranscriptBook(LIMITS);
        book.add(ALEX, "Alex", Speaker.PLAYER, "hello", 1_000);
        book.add(ALEX, "Alex", Speaker.COMPANION, "hi", 2_000);
        String json = TranscriptFile.encode(book).toJson();

        TranscriptBook loaded = TranscriptFile.decode(json, LIMITS, 3_000);
        assertEquals(2, loaded.snapshot().size());
        assertEquals(3, loaded.nextId());
        assertEquals("hi", loaded.snapshot().get(1).text());
        assertEquals(Speaker.COMPANION, loaded.snapshot().get(1).speaker());
        assertEquals(3, loaded.add(ALEX, "Alex", Speaker.PLAYER, "again", 3_000).id());
    }

    @Test
    void aBookAtTheValidatedMaximaEncodesWithinTheFileCap() {
        TranscriptLimits limits = TranscriptLimits.fromConfig(2_000, 2_000, 90);
        TranscriptBook book = new TranscriptBook(limits);
        String worst = "\u0001".repeat(2_000);
        for (int i = 0; i < 2_000; i++) {
            book.add(ALEX, "Alex", Speaker.PLAYER, worst, i + 1L);
        }
        String json = TranscriptFile.encode(book).toJson();
        long bytes = json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;

        assertTrue(bytes <= limits.maxFileBytes(), "encoded " + bytes + " exceeds cap " + limits.maxFileBytes());
        assertFalse(json.contains("\n"), "the transcript file is compact JSON");
    }

    @Test
    void aFutureFileVersionIsUnsupportedAndAnInvalidOneIsCorrupt() {
        String future = "{\"version\":99,\"nextId\":1,\"entries\":[]}";
        String invalid = "{\"version\":0,\"nextId\":1,\"entries\":[]}";
        assertThrows(
                dev.friendai.foundation.persistence.UnsupportedStoreVersionException.class,
                () -> TranscriptFile.decode(future, LIMITS));
        assertThrows(IllegalArgumentException.class, () -> TranscriptFile.decode(invalid, LIMITS));
    }

    @Test
    void malformedEntriesAreDroppedAndNextIdIsRepaired() {
        String json = "{\"version\":1,\"nextId\":1,\"entries\":["
                + "{\"id\":1,\"atMillis\":1000,\"playerUuid\":\"00000000-0000-0000-0000-0000000000a1\","
                + "\"playerName\":\"Alex\",\"speaker\":\"PLAYER\",\"text\":\"kept\"},"
                + "{\"id\":1,\"atMillis\":1000,\"playerUuid\":\"00000000-0000-0000-0000-0000000000a1\","
                + "\"playerName\":\"Alex\",\"speaker\":\"PLAYER\",\"text\":\"duplicate id\"},"
                + "{\"id\":2,\"atMillis\":1000,\"playerUuid\":\"not-a-uuid\",\"speaker\":\"PLAYER\",\"text\":\"bad\"},"
                + "{\"id\":3,\"atMillis\":1000,\"playerUuid\":\"00000000-0000-0000-0000-0000000000a1\","
                + "\"playerName\":\"Alex\",\"speaker\":\"GHOST\",\"text\":\"bad speaker\"},"
                + "{\"id\":4,\"atMillis\":1000,\"playerUuid\":\"00000000-0000-0000-0000-0000000000a1\","
                + "\"playerName\":\"Alex\",\"speaker\":\"PLAYER\",\"text\":\"also kept\"}]}";
        TranscriptBook book = TranscriptFile.decode(json, LIMITS, 2_000);
        assertEquals(
                List.of("kept", "also kept"),
                book.snapshot().stream().map(TranscriptEntry::text).toList());
        assertEquals(5, book.nextId());
    }

    @Test
    void decodeKeepsTheNewestEntiesUnderTheCountCap() {
        String json = "{\"version\":1,\"nextId\":4,\"entries\":["
                + "{\"id\":1,\"atMillis\":1000,\"playerUuid\":\"00000000-0000-0000-0000-0000000000a1\","
                + "\"playerName\":\"Alex\",\"speaker\":\"PLAYER\",\"text\":\"one\"},"
                + "{\"id\":2,\"atMillis\":2000,\"playerUuid\":\"00000000-0000-0000-0000-0000000000a1\","
                + "\"playerName\":\"Alex\",\"speaker\":\"PLAYER\",\"text\":\"two\"},"
                + "{\"id\":3,\"atMillis\":3000,\"playerUuid\":\"00000000-0000-0000-0000-0000000000a1\","
                + "\"playerName\":\"Alex\",\"speaker\":\"PLAYER\",\"text\":\"three\"}]}";
        TranscriptBook book = TranscriptFile.decode(json, new TranscriptLimits(2, 40, 10_000, 64 * 1024), 4_000);
        assertEquals(
                List.of("two", "three"),
                book.snapshot().stream().map(TranscriptEntry::text).toList());
    }

    @Test
    void aReadAppliesTheAgeWindowWithoutWaitingForAPrune() {
        TranscriptBook book = new TranscriptBook(new TranscriptLimits(10, 40, 1_000, 64 * 1024));
        book.add(ALEX, "Alex", Speaker.PLAYER, "old", 10_000);
        book.add(ALEX, "Alex", Speaker.COMPANION, "new", 10_800);

        assertEquals(List.of("new", "old"), texts(book.all(10, 10_800)), "both are inside the window");
        assertEquals(List.of("new"), texts(book.all(10, 11_100)), "the old line aged out at 11_100");
        assertEquals(2, book.snapshot().size(), "a read does not mutate the stored book");
        assertEquals(List.of("new"), texts(book.all(1, 10_800)), "the count cap applies after the age window");
    }

    @Test
    void anAgeOutOfTheStoredFileIsDroppedAtLoadAndNextIdStaysMonotonic() {
        String json = "{\"version\":1,\"nextId\":1,\"entries\":["
                + "{\"id\":1,\"atMillis\":1000,\"playerUuid\":\"00000000-0000-0000-0000-0000000000a1\","
                + "\"playerName\":\"Alex\",\"speaker\":\"PLAYER\",\"text\":\"old\"},"
                + "{\"id\":2,\"atMillis\":2000,\"playerUuid\":\"00000000-0000-0000-0000-0000000000a1\","
                + "\"playerName\":\"Alex\",\"speaker\":\"PLAYER\",\"text\":\"new\"}]}";

        TranscriptBook book = TranscriptFile.decode(json, new TranscriptLimits(10, 40, 1_000, 64 * 1024), 2_500);

        assertEquals(List.of("new"), texts(book.snapshot()), "a line older than the window never loads");
        assertEquals(3, book.nextId(), "ids stay monotonic for pagination");
    }

    @Test
    void dirtyStartsFalseAndRevisionsGrow() {
        TranscriptBook book = new TranscriptBook(LIMITS);
        assertTrue(!book.isDirty());
        long before = book.revision();
        book.add(ALEX, "Alex", Speaker.PLAYER, "x", 1_000);
        assertTrue(book.isDirty());
        assertTrue(book.revision() > before);
        book.markClean();
        assertTrue(!book.isDirty());
    }

    @Test
    void applyingLowerLimitsRewritesTheLiveBookInPlace() {
        TranscriptBook book = new TranscriptBook(LIMITS);
        book.add(ALEX, "Alex", Speaker.PLAYER, "one", 1_000);
        book.add(ALEX, "Alex", Speaker.PLAYER, "abcdefghij", 2_000);
        book.add(ALEX, "Alex", Speaker.PLAYER, "three", 3_000);
        book.markClean();
        long revision = book.revision();

        book.applyLimits(new TranscriptLimits(2, 5, 10_000, 64 * 1024), 3_500);

        assertEquals(
                List.of(2L, 3L),
                book.snapshot().stream().map(TranscriptEntry::id).toList());
        assertEquals("abcd…", book.snapshot().getFirst().text(), "stored text is capped by the new limit");
        assertEquals("three", book.snapshot().getLast().text());
        assertTrue(book.revision() > revision);
        assertTrue(book.isDirty());
        assertEquals(4, book.add(ALEX, "Alex", Speaker.PLAYER, "four", 4_000).id(), "ids stay monotonic");
    }

    @Test
    void applyingTheSameLimitsWithoutADataChangeBumpsNothing() {
        TranscriptBook book = new TranscriptBook(LIMITS);
        book.add(ALEX, "Alex", Speaker.PLAYER, "one", 1_000);
        book.markClean();
        long revision = book.revision();

        book.applyLimits(LIMITS, 1_500);

        assertEquals(revision, book.revision());
        assertFalse(book.isDirty());
        assertEquals("one", book.snapshot().getFirst().text());
    }

    @Test
    void applyingAnAgeLimitDropsOldLinesFromTheLiveBook() {
        TranscriptBook book = new TranscriptBook(LIMITS);
        book.add(ALEX, "Alex", Speaker.PLAYER, "old", 1_000);
        book.add(ALEX, "Alex", Speaker.PLAYER, "new", 9_000);

        book.applyLimits(new TranscriptLimits(10, 40, 1_000, 64 * 1024), 9_500);

        assertEquals(List.of("new"), texts(book.snapshot()));
        assertEquals(3, book.nextId());
    }

    private static List<String> texts(List<TranscriptEntry> entries) {
        return entries.stream().map(TranscriptEntry::text).toList();
    }

    @Test
    void anAudienceSurvivesTheFileAndANewOlderFileIsReadAsPrivate() {
        TranscriptBook book = new TranscriptBook(LIMITS);
        book.add(ALEX, "Alex", Speaker.PLAYER, "meet me at the vault", 1_000, Audience.PRIVATE);
        book.add(ALEX, "Alex", Speaker.PLAYER, "hello", 2_000, Audience.PUBLIC);

        TranscriptBook loaded =
                TranscriptFile.decode(TranscriptFile.encode(book).toJson(), LIMITS, 2_500);
        List<TranscriptEntry> rows = loaded.snapshot();
        assertEquals(Audience.PRIVATE, rows.get(0).audience());
        assertEquals(Audience.PUBLIC, rows.get(1).audience());

        String legacy = "{\"version\":1,\"nextId\":2,\"entries\":[{\"id\":1,\"atMillis\":1000,"
                + "\"playerUuid\":\"" + ALEX + "\",\"playerName\":\"Alex\",\"speaker\":\"PLAYER\","
                + "\"text\":\"an old line\"}]}";
        TranscriptBook old = TranscriptFile.decode(legacy, LIMITS, 2_500);
        assertEquals(
                Audience.PRIVATE,
                old.snapshot().getFirst().audience(),
                "text whose audience was never recorded must not re-enter a public request");
    }

    @Test
    void aCompanionsConversationIsNeverRestoredIntoItsSibling() {
        TranscriptBook book = new TranscriptBook(LIMITS);
        CompanionId first = CompanionId.create();
        CompanionId second = CompanionId.create();
        book.add(ALEX, "Alex", Speaker.PLAYER, "for the first", 1_000, Audience.PUBLIC, first);
        book.add(ALEX, "Alex", Speaker.PLAYER, "for the second", 2_000, Audience.PUBLIC, second);
        book.add(ALEX, "Alex", Speaker.PLAYER, "before either existed", 3_000);

        assertEquals(
                List.of("for the first", "before either existed"), texts(book.query(ALEX, 0, 0, 10, false, first)));
        assertEquals(
                List.of("for the second", "before either existed"), texts(book.query(ALEX, 0, 0, 10, false, second)));
        assertEquals(
                List.of("for the first", "for the second", "before either existed"),
                texts(book.query(ALEX, 0, 0, 10, false, null)),
                "an overview reads every companion's rows");
    }

    @Test
    void aCompanionTagSurvivesTheFileAndAnUntaggedOlderLineStaysShared() {
        TranscriptBook book = new TranscriptBook(LIMITS);
        CompanionId first = CompanionId.create();
        book.add(ALEX, "Alex", Speaker.PLAYER, "mine", 1_000, Audience.PUBLIC, first);
        book.add(ALEX, "Alex", Speaker.PLAYER, "ours", 2_000);

        TranscriptBook loaded =
                TranscriptFile.decode(TranscriptFile.encode(book).toJson(), LIMITS, 2_500);
        assertEquals(first, loaded.snapshot().get(0).companion());
        assertNull(loaded.snapshot().get(1).companion(), "a line from before per-companion transcripts is shared");

        String versionTwo = "{\"version\":2,\"nextId\":2,\"entries\":[{\"id\":1,\"atMillis\":1000,"
                + "\"playerUuid\":\"" + ALEX + "\",\"playerName\":\"Alex\",\"speaker\":\"PLAYER\","
                + "\"text\":\"an old line\",\"audience\":\"PUBLIC\"}]}";
        TranscriptBook old = TranscriptFile.decode(versionTwo, LIMITS, 2_500);
        assertNull(old.snapshot().getFirst().companion(), "a version-2 line belongs to every companion");
    }
}
