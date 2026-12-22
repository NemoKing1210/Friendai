package dev.friendai.agent.turn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.agent.llm.model.ToolCall;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ConversationMemoryTest {
    private static ToolCall call(String id) {
        return new ToolCall(id, "tool", new JsonObject(), "{}", null);
    }

    @Test
    void keepsWithinLimit() {
        ConversationMemory memory = new ConversationMemory(30);
        for (int i = 0; i < 20; i++) {
            memory.add(Message.user("u" + i));
            memory.add(Message.assistant("a" + i, List.of()));
        }
        List<Message> snap = memory.snapshot();
        assertTrue(snap.size() <= 30);
        assertEquals("a19", snap.get(snap.size() - 1).text());
    }

    @Test
    void trimNeverStartsWithToolResultOrDanglingCall() {
        for (int limit = 1; limit <= 14; limit++) {
            ConversationMemory memory = new ConversationMemory(limit);
            List<Message> script = new ArrayList<>();
            for (int round = 0; round < 4; round++) {
                script.add(Message.user("u" + round));
                script.add(Message.assistant("", List.of(call("a" + round), call("b" + round))));
                script.add(Message.toolResult("a" + round, "tool", "ok"));
                script.add(Message.toolResult("b" + round, "tool", "ok"));
                script.add(Message.assistant("done" + round, List.of()));
            }
            for (Message m : script) {
                memory.add(m);
                assertWellFormed(memory.snapshot(), limit);
            }
        }
    }

    private static void assertWellFormed(List<Message> snap, int limit) {
        if (snap.isEmpty()) {
            return;
        }
        assertEquals(Role.USER, snap.get(0).role(), "limit " + limit + ": history must start with USER");
        for (int i = 0; i < snap.size(); i++) {
            Message m = snap.get(i);
            if (m.role() == Role.ASSISTANT
                    && !m.toolCalls().isEmpty()
                    && i + m.toolCalls().size() < snap.size() + 1) {
                Set<String> expected = new HashSet<>();
                m.toolCalls().forEach(c -> expected.add(c.id()));
                Set<String> found = new HashSet<>();
                for (int j = i + 1; j < snap.size() && snap.get(j).role() == Role.TOOL; j++) {
                    found.add(snap.get(j).toolCallId());
                }
                // A call group at the very tail may still be waiting for results; anything earlier must be complete.
                boolean atTail = i + 1 + found.size() == snap.size();
                assertTrue(
                        atTail || found.equals(expected), "limit " + limit + ": call group at " + i + " lost results");
            }
        }
    }

    @Test
    void longTurnNeverLosesItsOwnUserMessage() {
        ConversationMemory memory = new ConversationMemory(6);
        memory.add(Message.user("mine everything"));
        for (int i = 0; i < 5; i++) {
            memory.add(Message.assistant("", List.of(call("c" + i))));
            memory.add(Message.toolResult("c" + i, "tool", "ok"));
        }
        List<Message> snap = memory.snapshot();
        assertEquals(11, snap.size());
        assertEquals(Role.USER, snap.get(0).role());
        assertEquals("mine everything", snap.get(0).text());
    }

    @Test
    void anInjectedInternalUserLineIsNotATurnBoundary() {
        ConversationMemory memory = new ConversationMemory(4);
        memory.add(Message.user("mine everything"));
        memory.add(Message.assistant("", List.of(call("c1"))));
        memory.add(Message.toolResult("c1", "tool", "ok"));
        memory.add(Message.assistant("", List.of(call("c2"))));
        memory.add(Message.internalUser("failure outcome"));
        memory.add(Message.toolResult("c2", "tool", "ok"));

        List<Message> snap = memory.snapshot();
        assertEquals("mine everything", snap.getFirst().text(), "the active order and its tool history stay");
        assertTrue(snap.stream().anyMatch(m -> m.internal() && m.text().equals("failure outcome")));
    }

    @Test
    void anEventOnlyTurnIsTrimmedAsAWholeSoTheHistoryStaysBounded() {
        // A companion that hears nothing but automatic events used to accumulate every event turn: no message was
        // ever a turn boundary, so the cap was never enforced.
        ConversationMemory memory = new ConversationMemory(6);
        for (int i = 0; i < 20; i++) {
            memory.add(Message.eventTurn("[event] something happened: " + i));
            memory.add(Message.assistant("Noted.", List.of()));
        }

        List<Message> snap = memory.snapshot();
        assertTrue(snap.size() <= 6, "the message cap bounds event-only history, got " + snap.size());
        assertEquals(Role.USER, snap.getFirst().role(), "the kept history still starts with a turn, not a reply");
        assertTrue(snap.getFirst().internal(), "the kept opening line is the event turn it really was");
    }

    @Test
    void aMidTurnNoteIsStillNotATurnBoundary() {
        ConversationMemory memory = new ConversationMemory(30);
        memory.add(Message.eventTurn("[event] the plan finished"));
        memory.add(Message.assistant("", List.of(call("c1"))));
        memory.add(Message.internalUser("outcome: ok"));
        memory.add(Message.toolResult("c1", "tool", "ok"));

        List<Message> snap = memory.snapshot();
        assertEquals(4, snap.size(), "the in-progress exchange is kept intact");
        assertEquals("outcome: ok", snap.get(2).text());
        assertFalse(snap.get(2).opensEventTurn(), "a mid-turn note never opens an exchange");
    }

    @Test
    void amendingKeepsTheCallEnvelopeAndThePosition() {
        ConversationMemory memory = new ConversationMemory(10);
        memory.add(Message.user("mine"));
        Message assistant = Message.assistant("I am on it.", List.of(call("c1")));
        memory.add(assistant);
        memory.add(Message.toolResult("c1", "tool", "no pickaxe here"));

        memory.amendText(assistant, ReplyGuard.SILENT);

        List<Message> snap = memory.snapshot();
        assertEquals(3, snap.size());
        assertEquals(ReplyGuard.SILENT, snap.get(1).text(), "the withheld prose is replaced in place");
        assertEquals(
                List.of("c1"),
                snap.get(1).toolCalls().stream().map(ToolCall::id).toList());
        assertEquals("c1", snap.get(2).toolCallId(), "the result keeps following its call");
        assertEquals("I am on it.", assistant.text(), "the caller's copy is not mutated");
        assertEquals("no pickaxe here", snap.get(2).text());
    }

    @Test
    void aTokenBudgetTrimsOldExchangesAndRecordsThemForTheSummary() {
        ConversationMemory memory = new ConversationMemory(100, 100);
        memory.add(Message.user("u".repeat(200)));
        memory.add(Message.assistant("a".repeat(200), List.of()));
        memory.add(Message.user("new order"));
        memory.add(Message.assistant("new reply", List.of()));

        List<Message> snap = memory.snapshot();
        assertEquals(Role.USER, snap.getFirst().role());
        assertEquals("new order", snap.getFirst().text(), "the old exchange was trimmed by the token budget");
        List<Message> evicted = memory.drainEvicted();
        assertTrue(evicted.stream().anyMatch(m -> m.text().equals("u".repeat(200))), "evicted user line recorded");
        assertTrue(evicted.stream().anyMatch(m -> m.text().equals("a".repeat(200))), "evicted reply recorded");
        assertTrue(memory.drainEvicted().isEmpty(), "draining clears the record");
    }

    @Test
    void loweredLimitsShrinkExistingHistoryAtOnce() {
        ConversationMemory memory = new ConversationMemory(10);
        for (int i = 0; i < 4; i++) {
            memory.add(Message.user("u" + i));
            memory.add(Message.assistant("a" + i, List.of()));
        }
        memory.setLimits(4, 0);
        List<Message> snap = memory.snapshot();
        assertEquals(4, snap.size());
        assertEquals("u2", snap.getFirst().text());
        assertTrue(memory.drainEvicted().stream().anyMatch(m -> m.text().equals("u0")));
    }

    @Test
    void clearEmptiesMemory() {
        ConversationMemory memory = new ConversationMemory(10);
        memory.add(Message.user("hi"));
        memory.clear();
        assertTrue(memory.snapshot().isEmpty());
    }
}
