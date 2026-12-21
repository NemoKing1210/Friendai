package dev.friendai.agent.llm.stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import java.util.List;
import org.junit.jupiter.api.Test;

class StreamAccumulatorTest {
    @Test
    void textToolFragmentsAndUsageAreAssembledInOrder() {
        StreamAccumulator accumulator = new StreamAccumulator();
        accumulator.accept(new StreamDelta.Text("Hel"));
        accumulator.accept(new StreamDelta.Text("lo"));
        accumulator.accept(new StreamDelta.ToolCall(1, "t2", "second", "{}"));
        accumulator.accept(new StreamDelta.ToolCall(0, "c1", "mine", "{\"block\""));
        accumulator.accept(new StreamDelta.ToolCall(0, "", "", ":\"stone\"}"));
        accumulator.accept(new StreamDelta.Usage(5, 2));
        accumulator.accept(new StreamDelta.Done());
        accumulator.accept(new StreamDelta.Text(" ignored"));

        assertEquals("Hello", accumulator.text());
        List<ToolCall> calls = accumulator.toolCalls();
        assertEquals(2, calls.size());
        assertEquals("c1", calls.getFirst().id());
        assertEquals("mine", calls.getFirst().name());
        assertEquals("stone", calls.getFirst().arguments().get("block").getAsString());
        assertEquals("second", calls.get(1).name());
        LlmResponse response = accumulator.response(StopReason.END);
        assertEquals(StopReason.TOOL_USE, response.stopReason());
        assertEquals(5, response.usage().inputTokens());
        assertEquals(2, response.usage().outputTokens());
    }

    @Test
    void malformedArgumentsKeepTheRawTextAndNoObject() {
        StreamAccumulator accumulator = new StreamAccumulator();
        accumulator.accept(new StreamDelta.ToolCall(0, "c", "mine", "{not json"));
        ToolCall call = accumulator.toolCalls().getFirst();
        assertNull(call.arguments());
        assertEquals("{not json", call.rawArguments());
    }

    @Test
    void stopDropsLateIncrements() {
        StreamAccumulator accumulator = new StreamAccumulator();
        accumulator.accept(new StreamDelta.Text("Before."));
        accumulator.stop();
        accumulator.accept(new StreamDelta.Text("After."));
        accumulator.accept(new StreamDelta.ToolCall(0, "c", "mine", "{}"));
        assertEquals("Before.", accumulator.text());
        assertFalse(accumulator.toolCalls().size() > 0);
    }

    @Test
    void anUnnamedCallAndBlankArgumentsMatchTheNonStreamAssembly() {
        StreamAccumulator accumulator = new StreamAccumulator();
        accumulator.accept(new StreamDelta.ToolCall(3, "", "", ""));
        accumulator.accept(new StreamDelta.Usage(5, 2, 11, 3));

        ToolCall call = accumulator.toolCalls().getFirst();
        assertEquals(ToolCall.UNNAMED, call.name(), "a nameless call is kept, not silently dropped");
        assertEquals(dev.friendai.agent.llm.protocol.ProtocolSupport.unmatchedCallId(3), call.id());
        assertNotNull(call.arguments());
        assertTrue(call.arguments().isEmpty(), "blank arguments are an empty object, not a missing one");

        LlmResponse response = accumulator.response(StopReason.TOOL_USE);
        assertEquals(11, response.usage().cacheReadTokens());
        assertEquals(3, response.usage().cacheWriteTokens());
    }

    @Test
    void aResponseWithoutUsageKeepsUsageNull() {
        StreamAccumulator accumulator = new StreamAccumulator();
        accumulator.accept(new StreamDelta.Text("hi"));
        accumulator.accept(new StreamDelta.Done());
        assertNull(accumulator.response(StopReason.END).usage());
    }

    @Test
    void aTruncatedFallbackWinsOverAssembledCalls() {
        StreamAccumulator accumulator = new StreamAccumulator();
        accumulator.accept(new StreamDelta.ToolCall(0, "c1", "mine", "{}"));
        accumulator.accept(new StreamDelta.Done());

        assertEquals(
                StopReason.MAX_TOKENS,
                accumulator.response(StopReason.MAX_TOKENS).stopReason(),
                "a cut-off batch is not ordinary tool use");
        assertEquals(
                StopReason.TOOL_USE,
                accumulator.response(StopReason.END).stopReason(),
                "a complete batch still reports tool use");
    }
}
