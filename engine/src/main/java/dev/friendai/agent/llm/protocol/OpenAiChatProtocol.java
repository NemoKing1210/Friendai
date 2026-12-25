package dev.friendai.agent.llm.protocol;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
import dev.friendai.agent.llm.stream.SseFrames;
import dev.friendai.agent.llm.stream.StreamAssembly;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** OpenAI Chat Completions wire format (also spoken by most compatible gateways). */
public final class OpenAiChatProtocol implements LlmProtocol, StreamingProtocol {
    private final JsonHttpTransport transport;

    public OpenAiChatProtocol(JsonHttpTransport transport) {
        this.transport = transport;
    }

    @Override
    public String id() {
        return "openai_chat";
    }

    @Override
    public CompletableFuture<LlmResponse> complete(Endpoint endpoint, LlmRequest request) {
        return ProtocolSupport.decode(
                transport.postJson(
                        ProtocolSupport.uri(endpoint, "/chat/completions"),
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

    @Override
    public String streamingPath() {
        return "/chat/completions";
    }

    @Override
    public String streamingBody(LlmRequest request) {
        JsonObject body = toWire(request);
        body.addProperty("stream", true);
        JsonObject options = new JsonObject();
        options.addProperty("include_usage", true);
        body.add("stream_options", options);
        return body.toString();
    }

    @Override
    public void onFrame(SseFrames.Frame frame, StreamAssembly assembly) {
        String payload = frame.data().strip();
        if (payload.isEmpty()) {
            return;
        }
        if ("[DONE]".equals(payload)) {
            assembly.done();
            return;
        }
        JsonObject chunk;
        try {
            chunk = JsonParser.parseString(payload).getAsJsonObject();
        } catch (RuntimeException notJson) {
            return; // a keep-alive or a provider quirk; the ordinary path still decides if nothing streamed
        }
        JsonArray choices = ProtocolSupport.arr(chunk, "choices");
        if (!choices.isEmpty()) {
            JsonObject choice = choices.get(0).getAsJsonObject();
            JsonObject delta = ProtocolSupport.obj(choice, "delta");
            if (delta != null) {
                assembly.text(ProtocolSupport.str(delta, "content"));
                for (JsonElement element : ProtocolSupport.arr(delta, "tool_calls")) {
                    JsonObject call = element.getAsJsonObject();
                    JsonObject function = ProtocolSupport.obj(call, "function");
                    String arguments = null;
                    boolean malformed = false;
                    JsonElement rawArguments = function == null ? null : function.get("arguments");
                    if (rawArguments != null && !rawArguments.isJsonNull()) {
                        if (rawArguments.isJsonPrimitive()
                                && rawArguments.getAsJsonPrimitive().isString()) {
                            arguments = rawArguments.getAsString();
                        } else {
                            arguments = rawArguments.toString();
                            if (arguments.length() > 4_096) arguments = arguments.substring(0, 4_096);
                            malformed = true;
                        }
                    }
                    assembly.toolCall(
                            ProtocolSupport.intOr(call, "index", 0),
                            ProtocolSupport.str(call, "id"),
                            function == null ? null : ProtocolSupport.str(function, "name"),
                            arguments,
                            malformed);
                }
            }
            String finish = ProtocolSupport.str(choice, "finish_reason");
            if (finish != null) {
                assembly.stop(
                        switch (finish) {
                            case "stop" -> StopReason.END;
                            case "tool_calls" -> StopReason.TOOL_USE;
                            case "length" -> StopReason.MAX_TOKENS;
                            default -> StopReason.OTHER;
                        });
            }
        }
        JsonObject usage = ProtocolSupport.obj(chunk, "usage");
        if (usage != null) {
            Integer input =
                    usage.has("prompt_tokens") ? usage.get("prompt_tokens").getAsInt() : null;
            Integer output = usage.has("completion_tokens")
                    ? usage.get("completion_tokens").getAsInt()
                    : null;
            JsonObject details = ProtocolSupport.obj(usage, "prompt_tokens_details");
            Integer cached = details != null && details.has("cached_tokens")
                    ? details.get("cached_tokens").getAsInt()
                    : null;
            assembly.usage(input, output, cached);
        }
    }

    public JsonObject toWire(LlmRequest r) {
        JsonObject body = new JsonObject();
        body.addProperty("model", r.model());
        JsonArray messages = new JsonArray();
        JsonObject system = new JsonObject();
        system.addProperty("role", "system");
        system.addProperty("content", r.system().text());
        messages.add(system);
        for (Message m : r.messages()) {
            messages.add(messageToWire(m));
        }
        body.add("messages", messages);
        if (r.jsonObject()) {
            JsonObject responseFormat = new JsonObject();
            responseFormat.addProperty("type", "json_object");
            body.add("response_format", responseFormat);
        }
        if (r.tools() != null && !r.tools().isEmpty()) {
            JsonArray tools = new JsonArray();
            for (ToolSpec t : r.tools()) {
                JsonObject fn = new JsonObject();
                fn.addProperty("name", t.name());
                fn.addProperty("description", t.description());
                fn.add("parameters", t.parametersSchema());
                JsonObject tool = new JsonObject();
                tool.addProperty("type", "function");
                tool.add("function", fn);
                tools.add(tool);
            }
            body.add("tools", tools);
        }
        body.addProperty("max_tokens", r.maxTokens());
        if (r.temperature() != null) {
            body.addProperty("temperature", r.temperature());
        }
        ProtocolSupport.applyReasoning(body, id(), r);
        ProtocolSupport.applyProviderPreferences(body, r.providerPreferences());
        return body;
    }

    private static JsonObject messageToWire(Message m) {
        JsonObject o = new JsonObject();
        switch (m.role()) {
            case USER -> {
                o.addProperty("role", "user");
                o.addProperty("content", m.text());
            }
            case TOOL -> {
                o.addProperty("role", "tool");
                o.addProperty("tool_call_id", m.toolCallId());
                o.addProperty("content", m.text());
            }
            case ASSISTANT -> {
                o.addProperty("role", "assistant");
                if (m.text().isEmpty() && !m.toolCalls().isEmpty()) {
                    o.add("content", com.google.gson.JsonNull.INSTANCE);
                } else {
                    o.addProperty("content", m.text());
                }
                if (!m.toolCalls().isEmpty()) {
                    JsonArray calls = new JsonArray();
                    for (ToolCall c : m.toolCalls()) {
                        JsonObject fn = new JsonObject();
                        fn.addProperty("name", c.name());
                        fn.addProperty("arguments", ProtocolSupport.argumentsString(c.arguments()));
                        JsonObject call = new JsonObject();
                        call.addProperty("id", c.id());
                        call.addProperty("type", "function");
                        call.add("function", fn);
                        calls.add(call);
                    }
                    o.add("tool_calls", calls);
                }
            }
        }
        return o;
    }

    public LlmResponse fromWire(JsonObject o) {
        JsonArray choices = ProtocolSupport.arr(o, "choices");
        JsonObject choice =
                choices.isEmpty() ? new JsonObject() : choices.get(0).getAsJsonObject();
        JsonObject message = ProtocolSupport.obj(choice, "message");
        String text = "";
        List<ToolCall> calls = new ArrayList<>();
        if (message != null) {
            String content = ProtocolSupport.str(message, "content");
            text = content == null ? "" : content;
            int index = 0;
            for (JsonElement e : ProtocolSupport.arr(message, "tool_calls")) {
                JsonObject call = e.getAsJsonObject();
                JsonObject fn = ProtocolSupport.obj(call, "function");
                ProtocolSupport.ToolArguments args = ProtocolSupport.openAiArguments(fn, "arguments");
                String id = ProtocolSupport.stringField(call, "id");
                calls.add(new ToolCall(
                        id == null || id.isBlank() ? ProtocolSupport.unmatchedCallId(index) : id,
                        ProtocolSupport.toolName(fn, "name"),
                        args.arguments(),
                        args.raw(),
                        null));
                index++;
            }
        }
        String finish = ProtocolSupport.str(choice, "finish_reason");
        if ("content_filter".equals(finish)) {
            // A filtered reply is not an answer: typing it as a provider failure keeps it out of speech and history.
            throw new LlmException(LlmErrorKind.BAD_REQUEST, "the provider filtered the reply", 200, "content_filter");
        }
        StopReason stop = switch (finish == null ? "" : finish) {
            case "stop" -> StopReason.END;
            case "tool_calls" -> StopReason.TOOL_USE;
            case "length" -> StopReason.MAX_TOKENS;
            default -> StopReason.OTHER;
        };
        JsonObject usage = ProtocolSupport.obj(o, "usage");
        return new LlmResponse(
                text,
                calls,
                stop,
                new Usage(
                        ProtocolSupport.intOr(usage, "prompt_tokens", 0),
                        ProtocolSupport.intOr(usage, "completion_tokens", 0),
                        ProtocolSupport.intOr(ProtocolSupport.obj(usage, "prompt_tokens_details"), "cached_tokens", 0),
                        0));
    }
}
