package dev.friendai.features.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.memory.transcript.Speaker;
import java.util.List;
import org.junit.jupiter.api.Test;

class ConversationExtractionTest {
    @Test
    void journalDuesAtTheCadenceAndOnSessionStartAndAcknowledgesOnlyWhenCleared() {
        ConversationExtraction.Journal journal = new ConversationExtraction.Journal();
        for (int i = 0; i < ConversationExtraction.PLAYER_LINE_CADENCE - 1; i++) {
            journal.record(Speaker.PLAYER, "line " + i);
            assertFalse(journal.due());
        }
        journal.record(Speaker.COMPANION, "reply");
        assertFalse(journal.due());
        journal.record(Speaker.PLAYER, "the twelfth player line");
        assertTrue(journal.due());
        assertEquals(ConversationExtraction.PLAYER_LINE_CADENCE + 1, journal.pendingLines());
        journal.acknowledge();
        assertFalse(journal.due());
        assertEquals(0, journal.pendingLines());
        journal.record(Speaker.PLAYER, "next");
        assertFalse(journal.due());
        journal.markSessionStart();
        assertTrue(journal.due(), "a session start makes the next pending line due");
        assertFalse(new ConversationExtraction.Journal().due());
    }

    @Test
    void journalIsBoundedAndMasksSecrets() {
        ConversationExtraction.Journal journal = new ConversationExtraction.Journal();
        for (int i = 0; i < ConversationExtraction.MAX_PENDING_LINES + 20; i++) {
            journal.record(Speaker.PLAYER, "x".repeat(ConversationExtraction.MAX_LINE_CHARS + 50));
        }
        assertEquals(ConversationExtraction.MAX_PENDING_LINES, journal.pendingLines());
        assertEquals(
                ConversationExtraction.MAX_LINE_CHARS,
                journal.snapshot().getFirst().text().length());
        assertEquals("my key is ***", ConversationExtraction.maskSensitive("my key is sk-abcdefgh12345678"));
    }

    @Test
    void strictJsonAcceptsValidFactsAndRejectsUnsafeOrMalformedOnes() {
        List<ConversationExtraction.FactProposal> facts = ConversationExtraction.parse(
                "{\"facts\":[{\"category\":\"PREFERENCE\",\"text\":\"The owner likes spruce wood.\"},"
                        + "{\"category\":\"PROMISE\",\"text\":\"Bring her flowers next visit.\"}]}",
                ConversationExtraction.MAX_FACTS,
                512);
        assertEquals(2, facts.size());
        assertEquals(Category.PREFERENCE, facts.getFirst().category());
        assertEquals("The owner likes spruce wood.", facts.getFirst().text());

        for (String bad : List.of(
                "",
                "not json",
                "[]",
                "{\"facts\":{}}",
                "{\"facts\":[],\"extra\":1}",
                "{\"facts\":[{\"category\":\"UNKNOWN\",\"text\":\"x\"}]}",
                "{\"facts\":[{\"category\":\"NOTE\",\"text\":\"x\",\"extra\":1}]}",
                "{\"facts\":[{\"category\":\"NOTE\",\"text\":\"see https://example.com\"}]}",
                "{\"facts\":[{\"category\":\"NOTE\",\"text\":\"at 12, 64, -8\"}]}",
                "{\"facts\":[{\"category\":\"NOTE\",\"text\":\"x=120 y=64 z=-3\"}]}",
                "{\"facts\":[{\"category\":\"NOTE\",\"text\":\"key sk-abcdefgh12345678\"}]}",
                "{\"facts\":[{\"category\":\"NOTE\",\"text\":\"bad\\u0000text\"}]}")) {
            assertThrows(IllegalArgumentException.class, () -> ConversationExtraction.parse(bad, 8, 512), bad);
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> ConversationExtraction.parse(
                        "{\"facts\":[{\"category\":\"NOTE\",\"text\":\"one\"},{\"category\":\"NOTE\",\"text\":\"two\"}]}",
                        1,
                        512));
        assertThrows(
                IllegalArgumentException.class,
                () -> ConversationExtraction.parse(
                        "{\"facts\":[{\"category\":\"NOTE\",\"text\":\"too long\"}]}", 8, 4));
        assertTrue(ConversationExtraction.unsafe("Bearer secret"));
        assertTrue(ConversationExtraction.unsafe("www.example.com"));
        assertFalse(ConversationExtraction.unsafe("The owner enjoys quiet mornings."));
    }

    @Test
    void updateParsingAcceptsBoundedTraitStepsAndTopicsAndRejectsMalformedOnes() {
        ConversationExtraction.Update update = ConversationExtraction.parseUpdate(
                "{\"facts\":[{\"category\":\"NOTE\",\"text\":\"The owner likes quiet evenings.\"}],"
                        + "\"traits\":{\"humour\":2,\"warmth\":-1},"
                        + "\"topics\":[\"Would you like to sit by the fire?\"]}",
                8,
                512);
        assertEquals(1, update.facts().size());
        assertEquals(2, update.traits().size());
        assertEquals(
                dev.friendai.foundation.social.Traits.Kind.HUMOUR,
                update.traits().getFirst().kind());
        assertEquals(-1, update.traits().get(1).step());
        assertEquals(1, update.topics().size());

        for (String bad : List.of(
                "{\"facts\":[],\"traits\":{\"humour\":3}}",
                "{\"facts\":[],\"traits\":{\"humour\":1.5}}",
                "{\"facts\":[],\"traits\":{\"unknown\":1}}",
                "{\"facts\":[],\"traits\":\"loud\"}",
                "{\"facts\":[],\"topics\":[\"see https://example.com?\"]}",
                "{\"facts\":[],\"topics\":\"not an array\"}",
                "{\"facts\":[],\"topics\":[\"one?\"],\"extra\":1}")) {
            assertThrows(IllegalArgumentException.class, () -> ConversationExtraction.parseUpdate(bad, 8, 512), bad);
        }
    }

    @Test
    void conversationFactsJoinTheOrdinaryBookWithDedupeAndCanBeForgottenSeparately() {
        MemoryBook book = new MemoryBook();
        java.util.UUID owner = java.util.UUID.randomUUID();
        book.ensurePlayer(owner, "Owner");
        MemoryActions actions = new MemoryActions(
                book,
                owner,
                new dev.friendai.execution.tool.Caller(owner, "Owner", dev.friendai.execution.tool.AccessLevel.OWNER),
                MemoryLimits.DEFAULTS,
                100L,
                name -> java.util.Optional.empty());
        actions.remember("world", "NOTE", "Owner-written fact");

        actions.rememberFromConversation(Category.PREFERENCE, "Likes spruce.");
        actions.rememberFromConversation(Category.PREFERENCE, "Likes   spruce.");

        List<Fact> facts = book.facts(Subject.player(owner));
        assertEquals(1, facts.size(), "duplicate conversation facts replace in place");
        assertEquals("conversation", facts.getFirst().authorName());
        assertEquals(
                0,
                book.facts(Subject.WORLD).stream()
                        .filter(f -> f.authorName().equals("conversation"))
                        .count());
        assertEquals(1, actions.forgetConversationFacts());
        assertTrue(book.facts(Subject.player(owner)).isEmpty());
        assertEquals(1, book.facts(Subject.WORLD).size(), "owner-written facts are not touched");
    }
}
