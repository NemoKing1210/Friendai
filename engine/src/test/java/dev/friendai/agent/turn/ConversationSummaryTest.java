package dev.friendai.agent.turn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.agent.llm.model.ToolCall;
import java.util.List;
import org.junit.jupiter.api.Test;

class ConversationSummaryTest {
    @Test
    void onlyDeliveredTextEntersTheSummary() {
        ToolCall call = new ToolCall("c1", "mine_blocks", new JsonObject(), "{\"block\":\"stone\"}", null);
        List<Message> evicted = List.of(
                Message.user("mine 3 stone"),
                Message.assistant("", List.of(call)),
                Message.toolResult("c1", "mine_blocks", "mined 3 stone"),
                Message.assistant("I brought 3 stone.", List.of()));

        String summary = ConversationSummary.merge("", evicted);

        assertTrue(summary.contains("Player: mine 3 stone"), summary);
        assertTrue(summary.contains("Companion: I brought 3 stone."), summary);
        assertFalse(summary.contains("mine_blocks"), summary);
        assertFalse(summary.contains("mined 3 stone"), summary);
        assertFalse(summary.contains("c1"), summary);
    }

    @Test
    void theRestoredMessageIsContextOnlyAndCarriesNoToolCalls() {
        String summary = ConversationSummary.merge("", List.of(Message.user("bring torches")));
        Message message = ConversationSummary.message(summary);

        assertTrue(ConversationSummary.isSummaryMessage(message));
        assertEquals(Role.USER, message.role());
        assertTrue(message.toolCalls().isEmpty());
        assertTrue(message.text().contains("context only"), message.text());
        assertTrue(message.text().contains("bring torches"), message.text());
        assertFalse(ConversationSummary.isSummaryMessage(Message.user("ordinary line")));
    }

    @Test
    void theSummaryStaysBoundedAndKeepsTheNewestLines() {
        StringBuilder existing = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            existing.append("- Player: old order ").append(i).append('\n');
        }
        String merged = ConversationSummary.merge(existing.toString(), List.of(Message.user("latest order")));

        assertTrue(merged.length() <= ConversationSummary.MAX_CHARS, "summary stays bounded: " + merged.length());
        assertTrue(merged.contains("latest order"), merged);
        assertFalse(merged.contains("old order 0"), merged);
    }

    @Test
    void aDecisionSurvivesNewerSmallTalkThatOutgrowsTheRecencyCap() {
        java.util.List<dev.friendai.agent.llm.model.Message> evicted = new java.util.ArrayList<>();
        evicted.add(dev.friendai.agent.llm.model.Message.user("we'll go with oak for the floor"));
        // Far more chit-chat than fits, so plain recency would drop the decision line first.
        for (int i = 0; i < 40; i++) {
            evicted.add(dev.friendai.agent.llm.model.Message.user("just a chatty line number " + i + " about nothing"));
        }

        String summary = ConversationSummary.merge("", evicted);

        assertTrue(summary.contains("[decision]"), summary);
        assertTrue(summary.contains("oak for the floor"), "the decision survives trimming: " + summary);
        assertTrue(
                summary.length() <= ConversationSummary.MAX_CHARS,
                "the whole summary stays bounded: " + summary.length());
    }

    @Test
    void aThreadSurvivesRepeatedMergesAfterItsLineLeftRecency() {
        String summary = ConversationSummary.merge("", List.of(Message.user("let's go with oak for the floor")));
        for (int i = 0; i < 15; i++) {
            summary = ConversationSummary.merge(summary, List.of(Message.user("chatty line " + i + " about nothing")));
        }

        assertTrue(summary.contains("[decision]"), summary);
        assertTrue(summary.contains("oak for the floor"), "the decision survives repeated merges: " + summary);
    }

    @Test
    void internalEventLinesAndWordlessTurnsDoNotEnterTheSummary() {
        String summary = ConversationSummary.merge(
                "",
                List.of(
                        Message.internalUser("[event] A zombie is beside you."),
                        Message.assistant(ReplyGuard.SILENT, List.of()),
                        Message.user("kill it")));

        assertFalse(summary.contains("zombie"), summary);
        assertFalse(summary.contains("[silent]"), summary);
        assertTrue(summary.contains("kill it"), summary);
    }

    @Test
    void anOpenQuestionAndACommitmentAreKept() {
        String summary = ConversationSummary.merge(
                "",
                java.util.List.of(
                        dev.friendai.agent.llm.model.Message.user("oak or birch?"),
                        dev.friendai.agent.llm.model.Message.user("I'll bring the iron by night")));

        assertTrue(summary.contains("[open_question]"), summary);
        assertTrue(summary.contains("[commitment]"), summary);
    }
}
