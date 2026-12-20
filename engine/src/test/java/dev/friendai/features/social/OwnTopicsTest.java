package dev.friendai.features.social;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.memory.MemoryActions;
import dev.friendai.features.memory.MemoryBook;
import dev.friendai.features.memory.MemoryLimits;
import dev.friendai.features.memory.Subject;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OwnTopicsTest {
    @Test
    void keepsOnlySafeBoundedQuestionTopicsAndDeduplicates() {
        TopicRing ring = TopicRing.of(List.of());
        List<String> allowed = OwnTopics.allowed(
                List.of(
                        "Would you like to build a small cabin?",
                        "would you like to build a small cabin?",
                        "Tell me about your plans.",
                        "",
                        "What is your api key?",
                        "Meet me at 10, 64, 20?",
                        "Is that a secret?",
                        "x".repeat(OwnTopics.MAX_LENGTH + 1) + "?"),
                ring,
                "en");

        assertEquals(List.of("Would you like to build a small cabin?"), allowed);
        List<TopicCandidate> candidates = OwnTopics.candidates(allowed);
        assertEquals(1, candidates.size());
        assertEquals(
                "own:would you like to build a small cabin?",
                candidates.getFirst().id());
    }

    @Test
    void aRaisedOwnTopicStaysOutOfTheRotationUntilItsRingEntryLeaves() {
        TopicRing ring = TopicRing.of(List.of("own:would you like to build a small cabin?"));
        List<String> allowed = OwnTopics.allowed(
                List.of(
                        "Would you like to build a small cabin?",
                        "Should we plant a garden by the river?",
                        "Is that a secret?"),
                ring,
                "en");
        assertEquals(List.of("Should we plant a garden by the river?"), allowed);
    }

    @Test
    void ownTopicsCanBeStoredListedAndForgottenWithoutTouchingOrdinaryFacts() {
        UUID owner = UUID.randomUUID();
        MemoryBook book = new MemoryBook();
        book.ensurePlayer(owner, "Owner");
        MemoryActions actions = new MemoryActions(
                book,
                owner,
                new Caller(owner, "Owner", AccessLevel.OWNER),
                MemoryLimits.DEFAULTS,
                1L,
                name -> java.util.Optional.empty());
        actions.remember("world", "NOTE", "ordinary fact");

        actions.rememberOwnTopic("Should we plant a garden by the river?");

        assertEquals(
                List.of("Should we plant a garden by the river?"),
                OwnTopics.fromFacts(book.facts(Subject.player(owner))));
        assertEquals(1, actions.forgetOwnTopics());
        assertTrue(book.facts(Subject.player(owner)).isEmpty());
        assertEquals(1, book.facts(Subject.WORLD).size());
    }
}
