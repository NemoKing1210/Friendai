package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.companion.CompanionId;
import org.junit.jupiter.api.Test;

class TeammateConversationsTest {
    private static final CompanionId A = CompanionId.create();
    private static final CompanionId B = CompanionId.create();
    private static final CompanionId C = CompanionId.create();

    @Test
    void questionClarificationAndFinalReplyKeepBoundedContextForThePairOnly() {
        TeammateConversations conversations = new TeammateConversations();
        var question = conversations.send(A, B, "Kite", "Could you bring the wood?", true, 10);
        assertTrue(question.allowed());
        assertTrue(question.expectsReply());
        assertFalse(question.inExchange());
        assertTrue(question.priorLines().isEmpty());

        var clarification = conversations.send(B, A, "Glenhollow", "How many should I bring?", true, 20);
        assertTrue(clarification.allowed());
        assertTrue(clarification.expectsReply(), "one clarification back is allowed");
        assertTrue(clarification.inExchange());
        assertEquals(java.util.List.of("Kite: Could you bring the wood?"), clarification.priorLines());

        var finalReply = conversations.send(A, B, "Kite", "Bring eight, thanks.", false, 30);
        assertTrue(finalReply.allowed());
        assertFalse(finalReply.expectsReply());
        assertEquals(
                java.util.List.of("Kite: Could you bring the wood?", "Glenhollow: How many should I bring?"),
                finalReply.priorLines());
        assertEquals(0, conversations.activeExchanges(), "a closing reply ends the exchange");

        var unrelated = conversations.send(A, C, "Kite", "Hello there.", true, 40);
        assertTrue(unrelated.priorLines().isEmpty(), "another teammate never receives this history");
    }

    @Test
    void onlyTheAddressedTeammateAnswersAndBudgetStopsEndlessQuestions() {
        TeammateConversations conversations = new TeammateConversations();
        assertTrue(conversations.send(A, B, "Kite", "Question one?", true, 0).allowed());
        var supplement = conversations.send(A, B, "Kite", "Also, no rush.", false, 1);
        assertTrue(supplement.allowed(), "the asker may add one statement while the answer is pending");

        // Six total lines are the whole exchange; earlier questions may be answered and asked back.
        boolean expects = true;
        CompanionId from = B;
        CompanionId to = A;
        for (int i = 3; i <= TeammateConversations.MAX_MESSAGES; i++) {
            var step = conversations.send(from, to, from.equals(B) ? "Glenhollow" : "Kite", "line " + i, expects, i);
            assertTrue(step.allowed(), "line " + i + ": " + step.error());
            if (i == TeammateConversations.MAX_MESSAGES) {
                assertFalse(step.expectsReply(), "the last allowed line cannot open an unanswerable request");
            }
            CompanionId swap = from;
            from = to;
            to = swap;
        }
        assertEquals(0, conversations.activeExchanges(), "the final allowed line closes the exchange");
        assertTrue(
                conversations
                        .send(A, B, "Kite", "unexpected after close", true, 20)
                        .allowed(),
                "a later exchange may start fresh after closure");
    }

    @Test
    void silenceAndOwnerInterruptionCloseTheExchange() {
        TeammateConversations conversations = new TeammateConversations();
        conversations.send(A, B, "Kite", "First question?", true, 0);
        assertEquals(1, conversations.activeExchanges());
        conversations.close(A);
        assertEquals(0, conversations.activeExchanges(), "the owner interruption ends the exchange");
        assertTrue(
                conversations
                        .send(A, B, "Kite", "Are you there?", true, 30)
                        .priorLines()
                        .isEmpty(),
                "the interrupted history does not leak into a new exchange");

        conversations.clear();
        conversations.send(A, B, "Kite", "Long ago?", true, 100);
        var later = conversations.send(B, A, "Glenhollow", "Much later answer.", false, 100 + 1_500);
        assertTrue(later.priorLines().isEmpty(), "a stale exchange expires");
    }
}
