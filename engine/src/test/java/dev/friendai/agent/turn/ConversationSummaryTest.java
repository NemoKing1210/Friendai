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
}
