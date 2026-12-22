package dev.friendai.agent.turn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.provider.ContextWindows;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RequestBudgetTest {

    private static final Set<String> ESSENTIAL = Set.of("stop", "request_tools");

    private static RequestBudget.Fit fit(
            String system, List<Message> history, List<ToolSpec> tools, int context, int output) {
        return RequestBudget.fit(system, history, tools, context, output, ESSENTIAL::contains);
    }

    private static ToolSpec spec(String name, int descriptionChars) {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        return new ToolSpec(name, "d".repeat(descriptionChars), schema);
    }

    @Test
    void theEstimateIsConservativeForEveryScript() {
        assertEquals(0, RequestBudget.estimateTokens(""));
        assertEquals(1, RequestBudget.estimateTokens("abcd"));
        assertEquals(2, RequestBudget.estimateTokens("abcdefgh"));
        assertEquals(3, RequestBudget.estimateTokens("привет"), "six Cyrillic characters are three tokens");
        assertEquals(4, RequestBudget.estimateTokens("你好世界"), "wide code points are one token each");
        assertTrue(
                RequestBudget.estimateTokens("{{{{") > RequestBudget.estimateTokens("aaaa"),
                "JSON punctuation is denser than prose");
        assertTrue(
                RequestBudget.estimateTokens("\"\\\n") > RequestBudget.estimateTokens("abc"),
                "escaped JSON characters cost extra");
    }

    @Test
    void messageAndToolFramingOverheadIsCharged() {
        ToolCall call = new ToolCall("call_1234", "mine_blocks", new JsonObject(), "{\"count\":3}", null);
        Message result = Message.toolResult("call_1234", "mine_blocks", "ok");
        assertTrue(RequestBudget.estimateTokens(Message.user("")) >= RequestBudget.MESSAGE_OVERHEAD_TOKENS);
        assertTrue(
                RequestBudget.estimateTokens(Message.assistant("", List.of(call)))
                        > RequestBudget.estimateTokens(call.rawArguments()) + RequestBudget.TOOL_CALL_OVERHEAD_TOKENS,
                "the call id and name are in the estimate too");
        assertTrue(
                RequestBudget.estimateTokens(result)
                        > RequestBudget.estimateTokens("ok") + RequestBudget.MESSAGE_OVERHEAD_TOKENS,
                "tool result ids and names are charged");
    }

    @Test
    void aNearBudgetJsonHeavyRequestIsRefusedBeforeSending() {
        String entry =
                "{\"items\":[\"minecraft:oak_log\",\"minecraft:oak_planks\"],\"nested\":{\"a\":\"b\",\"c\":\"d\"}}";
        String args = entry.repeat(34);
        ToolCall call = new ToolCall("call_1", "queue_add", new JsonObject(), args, null);
        List<Message> history = List.of(
                Message.user("gather wood"),
                Message.assistant("", List.of(call)),
                Message.toolResult("call_1", "queue_add", args));

        RequestBudget.Fit fit = fit("system prompt", history, List.of(), 2_000, 500);

        assertInstanceOf(RequestBudget.Refusal.class, fit, "the JSON-heavy request is refused locally: " + fit);
    }

    @Test
    void aRequestThatFitsIsSentUnchanged() {
        List<Message> history = List.of(Message.user("hi"), Message.assistant("hello", List.of()));
        List<ToolSpec> tools = List.of(spec("stop", 10), spec("mine_blocks", 10));

        RequestBudget.Fitted fitted = assertInstanceOf(
                RequestBudget.Fitted.class, fit("system", history, tools, ContextWindows.FALLBACK_TOKENS, 2_000));

        assertEquals(history, fitted.history());
        assertEquals(tools, fitted.tools());
        assertTrue(fitted.tokens() <= fitted.budget());
    }

    @Test
    void aMissingProviderLimitUsesTheConservativeBudget() {
        RequestBudget.Fitted fitted =
                assertInstanceOf(RequestBudget.Fitted.class, fit("system", List.of(), List.of(), 0, 0));

        assertEquals(ContextWindows.FALLBACK_TOKENS - ContextWindows.FALLBACK_OUTPUT_TOKENS, fitted.budget());
    }

    @Test
    void optionalSchemasAreDroppedFirstAndCoreOnesStay() {
        List<ToolSpec> tools = List.of(
                spec("stop", 20), spec("request_tools", 20), spec("mine_blocks", 4_000), spec("build_house", 4_000));
        // Room for the system prompt and two small schemas only.
        RequestBudget.Fitted fitted =
                assertInstanceOf(RequestBudget.Fitted.class, fit("system", List.of(), tools, 900, 100));

        assertEquals(
                List.of("stop", "request_tools"),
                fitted.tools().stream().map(ToolSpec::name).toList());
    }

    @Test
    void wholeExchangesAreDroppedFromTheOldestAndTheLastOneStays() {
        List<Message> history = new ArrayList<>();
        for (int turn = 1; turn <= 4; turn++) {
            String callId = "c" + turn;
            history.add(Message.user("request " + turn + " " + "u".repeat(4_000)));
            history.add(
                    Message.assistant("", List.of(new ToolCall(callId, "mine_blocks", new JsonObject(), "{}", null))));
            history.add(Message.toolResult(callId, "mine_blocks", "r".repeat(4_000)));
        }
        // Room for roughly the last exchange and the closing user line.
        RequestBudget.Fitted fitted =
                assertInstanceOf(RequestBudget.Fitted.class, fit("", history, List.of(), 6_000, 1_000));

        assertTrue(fitted.history().size() < history.size(), "something was dropped");
        assertEquals(Role.USER, fitted.history().getFirst().role(), "history still starts a whole exchange");
        assertEquals(history.getLast(), fitted.history().getLast(), "the current exchange is untouched");
        for (Message message : fitted.history()) {
            if (message.role() == Role.TOOL) {
                assertTrue(
                        fitted.history().stream()
                                .anyMatch(candidate -> candidate.toolCalls().stream()
                                        .anyMatch(call -> call.id().equals(message.toolCallId()))),
                        "a tool result never loses its call: " + message.toolCallId());
            }
        }
    }

    @Test
    void anInjectedInternalUserLineDoesNotSplitAnExchange() {
        List<Message> history = List.of(
                Message.user("first request " + "u".repeat(4_000)),
                Message.assistant("", List.of(new ToolCall("c1", "mine_blocks", new JsonObject(), "{}", null))),
                Message.toolResult("c1", "mine_blocks", "r".repeat(4_000)),
                Message.internalUser("outcome " + "o".repeat(4_000)),
                Message.user("second request " + "s".repeat(4_000)),
                Message.assistant("done", List.of()));

        List<Message> compacted = RequestBudget.compactWholeExchanges(history, 3_000);

        assertEquals(Role.USER, compacted.getFirst().role());
        assertTrue(
                compacted.getFirst().text().startsWith("second request"),
                compacted.getFirst().text());
        assertTrue(
                compacted.stream().noneMatch(Message::internal),
                "the injected note left with the exchange it belonged to");
    }

    @Test
    void theRollingSummaryStaysWhileOldExchangesAreDropped() {
        Message summary = ConversationSummary.message("- Player: first order");
        List<Message> history = new ArrayList<>();
        history.add(summary);
        for (int i = 0; i < 4; i++) {
            history.add(Message.user("request " + i + " " + "x".repeat(4_000)));
            history.add(Message.assistant("ok " + i, List.of()));
        }

        List<Message> compacted = RequestBudget.compactWholeExchanges(history, 3_000);

        assertTrue(compacted.size() < history.size(), "old exchanges were dropped");
        assertEquals(summary, compacted.getFirst(), "the summary stays at the head of the request");
        assertEquals(history.getLast(), compacted.getLast(), "the current exchange is untouched");
    }

    @Test
    void aSingleOversizedMessageIsRefusedInsteadOfSent() {
        List<Message> history = List.of(Message.user("x".repeat(40_000)));

        RequestBudget.Refusal refusal =
                assertInstanceOf(RequestBudget.Refusal.class, fit("system", history, List.of(), 2_000, 500));

        assertTrue(refusal.tokens() > refusal.budget());
    }

    @Test
    void eventOnlyExchangesAreCompactedWhenTheBudgetIsShort() {
        List<Message> history = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            history.add(Message.eventTurn("[event] turn " + i + " " + "x".repeat(300)));
            history.add(Message.assistant("ok " + i, List.of()));
        }

        List<Message> compacted =
                RequestBudget.compactWholeExchanges(history, RequestBudget.estimateHistoryTokens(history) / 3);

        assertTrue(
                compacted.size() < history.size(),
                "event-only exchanges must be compactable, kept " + compacted.size() + " of " + history.size());
        assertTrue(compacted.getFirst().opensEventTurn(), "the kept history starts with a whole exchange");
    }
}
