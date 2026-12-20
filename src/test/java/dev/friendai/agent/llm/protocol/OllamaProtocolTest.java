package dev.friendai.agent.llm.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.ReasoningPolicy;
import dev.friendai.agent.llm.model.LlmRequest;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.provider.AuthStyle;
import dev.friendai.agent.llm.provider.Endpoint;
import dev.friendai.llm.http.HttpTransport;
import dev.friendai.testutil.MockHttpServer;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class OllamaProtocolTest {
    private final OllamaProtocol protocol = new OllamaProtocol(
            new HttpTransport(HttpClient.newHttpClient(), Duration.ofSeconds(5), 0, Duration.ofMillis(1)));

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    @Test
    void toWire() {
        ToolCall call = new ToolCall("c", "go_to", json("{\"x\":1}"), "{\"x\":1}", null);
        JsonObject w = protocol.toWire(new LlmRequest(
                "llama",
                "SYS",
                List.of(
                        Message.user("go"),
                        Message.assistant("", List.of(call)),
                        Message.toolResult("c", "go_to", "ok")),
                List.of(),
                null,
                1024));
        assertFalse(w.get("stream").getAsBoolean());
        assertFalse(w.has("format"));
        assertEquals(
                "system",
                w.getAsJsonArray("messages")
                        .get(0)
                        .getAsJsonObject()
                        .get("role")
                        .getAsString());
        assertEquals(1024, w.getAsJsonObject("options").get("num_predict").getAsInt());
        JsonObject fn = w.getAsJsonArray("messages")
                .get(2)
                .getAsJsonObject()
                .getAsJsonArray("tool_calls")
                .get(0)
                .getAsJsonObject()
                .getAsJsonObject("function");
        assertTrue(fn.get("arguments").isJsonObject());
        assertEquals(1, fn.getAsJsonObject("arguments").get("x").getAsInt());
        JsonObject tool = w.getAsJsonArray("messages").get(3).getAsJsonObject();
        assertEquals("tool", tool.get("role").getAsString());
        assertEquals("go_to", tool.get("tool_name").getAsString());
        assertEquals("ok", tool.get("content").getAsString());
    }

    @Test
    void toWireRequestsJsonFormatOnlyWhenEnabled() {
        LlmRequest request = new LlmRequest("llama", "SYS", List.of(), List.of(), null, 1024, true);
        assertEquals("json", protocol.toWire(request).get("format").getAsString());
    }

    @Test
    void fromWireToolCallsWithoutIds() {
        LlmResponse r = protocol.fromWire(json("""
                {"message":{"role":"assistant","content":"","tool_calls":[{"function":{"name":"stay","arguments":{}}}]},
                 "done_reason":"stop","prompt_eval_count":5,"eval_count":6}"""));
        assertEquals("call_0", r.toolCalls().get(0).id());
        assertEquals(StopReason.TOOL_USE, r.stopReason());
        assertEquals(5, r.usage().inputTokens());
        assertEquals(6, r.usage().outputTokens());
        assertEquals(StopReason.MAX_TOKENS, protocol.fromWire(json("""
                {"message":{"role":"assistant","content":"cut"},"done_reason":"length"}""")).stopReason());
    }

    @Test
    void aMalformedArgumentValueIsKeptForTheRegistryToRefuse() {
        LlmResponse r = protocol.fromWire(json("""
                {"message":{"role":"assistant","content":"","tool_calls":[
                  {"function":{"name":"stop","arguments":"all"}},
                  {"function":{"name":"stay"}}]},"done_reason":"stop"}"""));
        assertNull(r.toolCalls().get(0).arguments());
        assertEquals("\"all\"", r.toolCalls().get(0).rawArguments());
        assertEquals(
                new JsonObject(), r.toolCalls().get(1).arguments(), "an absent arguments key is a valid empty call");
    }

    @Test
    void completeAndListModelsHitNativePaths() throws Exception {
        try (MockHttpServer server = new MockHttpServer()) {
            server.enqueue(200, "{\"message\":{\"role\":\"assistant\",\"content\":\"hi\"},\"done_reason\":\"stop\"}");
            server.enqueue(200, "{\"models\":[{\"name\":\"llama3\"}]}");
            Endpoint endpoint = new Endpoint(server.baseUrl(), "", AuthStyle.NONE);
            protocol.complete(
                            endpoint, new LlmRequest("llama", "SYS", List.of(Message.user("hi")), List.of(), null, 64))
                    .get();
            assertEquals(List.of("llama3"), protocol.listModels(endpoint).get());
            assertEquals("/api/chat", server.requests().get(0).path());
            assertEquals("/api/tags", server.requests().get(1).path());
        }
    }

    @Test
    void toWireSendsNoReasoningFieldsForAnUnsupportedProtocol() {
        LlmRequest base = new LlmRequest("llama", "SYS", List.of(Message.user("hi")), List.of(), null, 64);
        JsonObject withEffort = protocol.toWire(base.withAttempt(64, ReasoningPolicy.Effort.HIGH, true, "ollama"));
        assertFalse(withEffort.has("reasoning_effort"));
        assertFalse(withEffort.has("reasoning"));
        assertFalse(withEffort.has("thinking"));
    }
}
