package dev.friendai.agent.llm.protocol;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.agent.llm.JsonHttpTransport;
import dev.friendai.agent.llm.model.LlmErrorKind;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.agent.llm.model.LlmRequest;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.llm.provider.Endpoint;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** OpenAI Responses API wire format. */
public final class OpenAiResponsesProtocol implements LlmProtocol {
    private final JsonHttpTransport transport;

    public OpenAiResponsesProtocol(JsonHttpTransport transport) {
        this.transport = transport;
    }

    @Override
    public String id() {
        return "openai_responses";
    }

    @Override
    public CompletableFuture<LlmResponse> complete(Endpoint endpoint, LlmRequest request) {
        return ProtocolSupport.decode(
                transport.postJson(
                        ProtocolSupport.uri(endpoint, "/responses"),
                        ProtocolSupport.headers(endpoint),
                        toWire(request),
                        request.telemetry(),
                        request.deadlineNanos()),
                this::fromWire);
    }

    @Override
    public CompletableFuture<List<String>> listModels(Endpoint endpoint) {
        return ProtocolSupport.decode(
                transport.getJson(ProtocolSupport.uri(endpoint, "/models"), ProtocolSupport.headers(endpoint)),
                o -> ProtocolSupport.idsOf(ProtocolSupport.arr(o, "data"), "id"));
    }

    public JsonObject toWire(LlmRequest r) {
        JsonObject body = new JsonObject();
        body.addProperty("model", r.model());
        body.addProperty("instructions", r.system().text());
        body.addProperty("store", false);
        body.addProperty("max_output_tokens", r.maxTokens());
        if (r.jsonObject()) {
            JsonObject format = new JsonObject();
            format.addProperty("type", "json_object");
            JsonObject text = new JsonObject();
            text.add("format", format);
            body.add("text", text);
        }
        if (r.temperature() != null) {
            body.addProperty("temperature", r.temperature());
        }
        JsonArray input = new JsonArray();
        for (Message m : r.messages()) {
            switch (m.role()) {
                case USER -> input.add(roleItem("user", m.text()));
                case ASSISTANT -> {
                    if (!m.text().isEmpty()) {
                        input.add(roleItem("assistant", m.text()));
                    }
                    for (ToolCall c : m.toolCalls()) {
                        JsonObject item = new JsonObject();
                        item.addProperty("type", "function_call");
                        item.addProperty("call_id", c.id());
                        item.addProperty("name", c.name());
                        item.addProperty("arguments", ProtocolSupport.argumentsString(c.arguments()));
                        input.add(item);
                    }
                }
                case TOOL -> {
                    JsonObject item = new JsonObject();
                    item.addProperty("type", "function_call_output");
                    item.addProperty("call_id", m.toolCallId());
                    item.addProperty("output", m.text());
                    input.add(item);
                }
            }
        }
        body.add("input", input);
        if (r.tools() != null && !r.tools().isEmpty()) {
            JsonArray tools = new JsonArray();
            for (ToolSpec t : r.tools()) {
                JsonObject tool = new JsonObject();
                tool.addProperty("type", "function");
                tool.addProperty("name", t.name());
                tool.addProperty("description", t.description());
                tool.add("parameters", t.parametersSchema());
                tools.add(tool);
            }
            body.add("tools", tools);
        }
        ProtocolSupport.applyReasoning(body, id(), r);
        return body;
    }

    private static JsonObject roleItem(String role, String text) {
        JsonObject o = new JsonObject();
        o.addProperty("role", role);
        o.addProperty("content", text);
        return o;
    }

    public LlmResponse fromWire(JsonObject o) {
        StringBuilder text = new StringBuilder();
        List<ToolCall> calls = new ArrayList<>();
        int index = 0;
        for (JsonElement e : ProtocolSupport.arr(o, "output")) {
            JsonObject item = e.getAsJsonObject();
            String type = ProtocolSupport.str(item, "type");
            if ("message".equals(type)) {
                for (JsonElement part : ProtocolSupport.arr(item, "content")) {
                    JsonObject p = part.getAsJsonObject();
                    if ("output_text".equals(ProtocolSupport.str(p, "type"))) {
                        text.append(ProtocolSupport.str(p, "text"));
                    }
                }
            } else if ("function_call".equals(type)) {
                ProtocolSupport.ToolArguments args = ProtocolSupport.openAiArguments(item, "arguments");
                String id = ProtocolSupport.stringField(item, "call_id");
                calls.add(new ToolCall(
                        id == null || id.isBlank() ? ProtocolSupport.unmatchedCallId(index) : id,
                        ProtocolSupport.toolName(item, "name"),
                        args.arguments(),
                        args.raw(),
                        null));
                index++;
            } else if ("refusal".equals(type)) {
                String refusal = ProtocolSupport.str(item, "refusal");
                throw new LlmException(
                        LlmErrorKind.BAD_REQUEST,
                        "the provider refused the request"
                                + (refusal == null || refusal.isBlank() ? "" : ": " + refusal),
                        200,
                        "refusal");
            }
        }
        // An HTTP 200 is not the same as a successful reply: the provider can report a failure inside the body.
        // Decoding that as an ordinary empty answer would let the turn end silently as if the model had nothing to say.
        String status = ProtocolSupport.str(o, "status");
        if ("failed".equals(status) || "cancelled".equals(status)) {
            throw new LlmException(
                    LlmErrorKind.SERVER, "the provider reported a " + status + " response: " + providerCode(o));
        }
        StopReason stop;
        JsonObject incomplete = ProtocolSupport.obj(o, "incomplete_details");
        if ("incomplete".equals(status)) {
            String reason = incomplete == null ? null : ProtocolSupport.str(incomplete, "reason");
            if ("max_output_tokens".equals(reason)) {
                stop = StopReason.MAX_TOKENS;
            } else {
                // The reply stopped for a reason that is not a token limit (a filter, an expired turn and so on):
                // the partial body is not an answer, so it is reported as a failed call rather than used.
                throw new LlmException(
                        LlmErrorKind.SERVER, "the provider stopped before finishing the reply: " + safeToken(reason));
            }
        } else if (!calls.isEmpty()) {
            stop = StopReason.TOOL_USE;
        } else {
            stop = StopReason.END;
        }
        JsonObject usage = ProtocolSupport.obj(o, "usage");
        return new LlmResponse(
                text.toString(),
                calls,
                stop,
                new Usage(
                        ProtocolSupport.intOr(usage, "input_tokens", 0),
                        ProtocolSupport.intOr(usage, "output_tokens", 0),
                        ProtocolSupport.intOr(ProtocolSupport.obj(usage, "input_tokens_details"), "cached_tokens", 0),
                        0));
    }

    /** The provider's machine-readable error code from a failed body, never its prose. */
    private static String providerCode(JsonObject o) {
        JsonObject error = ProtocolSupport.obj(o, "error");
        String code = error == null ? null : ProtocolSupport.str(error, "code");
        return safeToken(code);
    }

    /** A short reason token safe to log: letters, digits and {@code _-.} only; anything else reads as unknown. */
    private static String safeToken(String value) {
        if (value == null || value.isBlank()) {
            return "unknown";
        }
        String token = value.strip();
        if (token.length() > 48) {
            token = token.substring(0, 48);
        }
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (!Character.isLetterOrDigit(c) && c != '_' && c != '-' && c != '.') {
                return "unknown";
            }
        }
        return token;
    }
}
