package dev.friendai.agent.llm.stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.llm.model.StopReason;
import org.junit.jupiter.api.Test;

/** A streamed reply is complete only when the provider said so, never because some content arrived. */
class StreamAssemblyTest {
    @Test
    void textWithoutATerminalFrameIsNotACompleteReply() {
        StreamAssembly assembly = new StreamAssembly();
        assembly.text("Hel");
        assembly.text("lo");

        assertTrue(assembly.started(), "text arrived");
        assertFalse(assembly.terminal(), "nothing said the reply ended");
    }

    @Test
    void toolCallFragmentsWithoutATerminalFrameAreNotACompleteReply() {
        StreamAssembly assembly = new StreamAssembly();
        assembly.toolCall(0, "call-1", "mine_blocks", "{\"count\":");

        assertTrue(assembly.started(), "a tool call arrived");
        assertFalse(assembly.terminal(), "nothing said the reply ended");
    }

    @Test
    void aStreamedCallWithNoNameIsCarriedUnderThePlaceholderName() {
        StreamAssembly assembly = new StreamAssembly();
        assembly.toolCall(0, null, null, "{}");
        assembly.stop(StopReason.TOOL_USE);

        assertEquals(
                dev.friendai.agent.llm.model.ToolCall.UNNAMED,
                assembly.response().toolCalls().get(0).name());
    }

    @Test
    void aMalformedNonStringArgumentsValueKeepsRawTextAndNoObject() {
        StreamAssembly assembly = new StreamAssembly();
        assembly.toolCall(0, "c1", "mine_blocks", "{\"count\":3}", true);
        assembly.stop(StopReason.TOOL_USE);

        var call = assembly.response().toolCalls().get(0);
        assertTrue(call.arguments() == null, "malformed arguments parse to null");
        assertEquals("{\"count\":3}", call.rawArguments(), "the raw text is kept for the error result");
        assertFalse(call.id().isBlank());
        assertEquals("c1", call.id());
    }

    @Test
    void aBlankStreamedCallIdUsesTheNonStreamingUnmatchedId() {
        StreamAssembly assembly = new StreamAssembly();
        assembly.toolCall(0, " ", "stay", "{}");
        assembly.stop(StopReason.TOOL_USE);

        var call = assembly.response().toolCalls().get(0);
        assertTrue(call.id().startsWith(dev.friendai.agent.llm.model.ToolCall.UNMATCHED_ID_PREFIX), call.id());
        assertFalse(call.hasId(), "an unmatched id is refused before it can run");
    }

    @Test
    void aStopReasonIsTerminal() {
        StreamAssembly assembly = new StreamAssembly();
        assembly.text("done");
        assembly.stop(StopReason.END);

        assertTrue(assembly.terminal());
    }

    @Test
    void aDoneFrameIsTerminalEvenWithoutContent() {
        StreamAssembly assembly = new StreamAssembly();
        assembly.done();

        assertFalse(assembly.started(), "an empty stream carried nothing");
        assertTrue(assembly.terminal());
    }
}
