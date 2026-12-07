package dev.friendai.agent.llm.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

class ToolCallTest {
    @Test
    void aCallWithNoNameIsNormalizedToThePlaceholder() {
        ToolCall nameless = new ToolCall("u1", null, new JsonObject(), "{}", null);
        ToolCall blank = new ToolCall("u2", " ", new JsonObject(), "{}", null);
        ToolCall named = new ToolCall("c3", "stay", new JsonObject(), "{}", null);

        assertEquals(ToolCall.UNNAMED, nameless.normalizedName());
        assertEquals(ToolCall.UNNAMED, blank.normalizedName());
        assertEquals("stay", named.normalizedName());
        assertEquals(ToolCall.UNNAMED, nameless.normalized().name());
        assertEquals("u1", nameless.normalized().id(), "the provider's id survives");
        assertSame(named, named.normalized(), "a named call needs no copy");
    }

    @Test
    void aMissingOrPlaceholderIdIsNotACorrelationId() {
        ToolCall none = new ToolCall(null, "stay", new JsonObject(), "{}", null);
        ToolCall blank = new ToolCall("  ", "stay", new JsonObject(), "{}", null);
        ToolCall unmatched = new ToolCall(ToolCall.UNMATCHED_ID_PREFIX + "1", "stay", new JsonObject(), "{}", null);
        ToolCall real = new ToolCall("call_1", "stay", new JsonObject(), "{}", null);

        assertFalse(none.hasId());
        assertFalse(blank.hasId());
        assertFalse(unmatched.hasId(), "a placeholder stands for a call the provider never correlated");
        assertTrue(real.hasId());
        assertEquals("call_2", real.withId("call_2").id(), "a renamed call keeps its name and payload");
        assertEquals("stay", real.withId("call_2").name());
    }

    @Test
    void thePlaceholderIsAValidFunctionNameToken() {
        assertEquals(ToolCall.UNNAMED, ToolCall.UNNAMED.strip());
        assertEquals(-1, ToolCall.UNNAMED.indexOf(' '));
    }
}
