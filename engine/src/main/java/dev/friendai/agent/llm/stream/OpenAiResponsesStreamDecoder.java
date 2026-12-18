package dev.friendai.agent.llm.stream;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.protocol.ProtocolSupport;
import java.util.ArrayList;
import java.util.List;

/**
 * OpenAI Responses API stream. Text arrives as {@code response.output_text.delta}; a function call is announced by
 * {@code response.output_item.added} and its arguments follow as
 * {@code response.function_call_arguments.delta}; {@code response.completed} ends the response and carries usage.
 */
public final class OpenAiResponsesStreamDecoder implements StreamDecoder {
    private boolean done;
    private boolean failed;

    @Override
    public List<StreamDelta> accept(StreamEvent event) {
        if (done || failed || event == null) return List.of();
        String data = event.data().strip();
        if (data.isEmpty() || "[DONE]".equals(data)) {
            if ("[DONE]".equals(data)) {
                done = true;
                return List.of(new StreamDelta.Done());
            }
            return List.of();
        }
        try {
            JsonObject root = JsonParser.parseString(data).getAsJsonObject();
            String type = root.has("type") ? root.get("type").getAsString() : "";
            List<StreamDelta> deltas = new ArrayList<>(1);
            switch (type) {
                case "response.output_text.delta" -> {
                    String text = ProtocolSupport.stringField(root, "delta");
                    if (text != null && !text.isEmpty()) deltas.add(new StreamDelta.Text(text));
                }
                case "response.output_item.added" -> {
                    JsonObject item = ProtocolSupport.obj(root, "item");
                    if (item == null) item = new JsonObject();
                    if ("function_call".equals(ProtocolSupport.stringField(item, "type"))) {
                        deltas.add(new StreamDelta.ToolCall(
                                outputIndex(root),
                                ProtocolSupport.stringField(item, "call_id") == null
                                        ? ""
                                        : ProtocolSupport.stringField(item, "call_id"),
                                ProtocolSupport.stringField(item, "name") == null
                                        ? ""
                                        : ProtocolSupport.stringField(item, "name"),
                                ""));
                    }
                }
                case "response.function_call_arguments.delta" -> {
                    JsonElement rawDelta = root.get("delta");
                    if (rawDelta != null && !rawDelta.isJsonNull()) {
                        boolean malformed = !(rawDelta.isJsonPrimitive()
                                && rawDelta.getAsJsonPrimitive().isString());
                        String arguments = rawDelta.isJsonPrimitive() ? rawDelta.getAsString() : rawDelta.toString();
                        deltas.add(new StreamDelta.ToolCall(outputIndex(root), "", "", arguments, malformed));
                    }
                }
                case "response.completed" -> {
                    deltas.add(new StreamDelta.Done());
                    done = true;
                    if (root.has("response") && root.get("response").isJsonObject()) {
                        JsonObject response = root.getAsJsonObject("response");
                        JsonObject usage = response.has("usage") ? response.getAsJsonObject("usage") : new JsonObject();
                        if (usage.has("input_tokens") || usage.has("output_tokens")) {
                            deltas.add(new StreamDelta.Usage(
                                    usage.has("input_tokens")
                                            ? usage.get("input_tokens").getAsInt()
                                            : null,
                                    usage.has("output_tokens")
                                            ? usage.get("output_tokens").getAsInt()
                                            : null));
                        }
                    }
                }
                case "error" -> failed = true;
                default -> {}
            }
            return deltas;
        } catch (RuntimeException invalid) {
            failed = true;
            return List.of();
        }
    }

    private static int outputIndex(JsonObject root) {
        JsonElement raw = root.get("output_index");
        if (raw == null || !raw.isJsonPrimitive()) return 0;
        try {
            return raw.getAsInt();
        } catch (RuntimeException invalid) {
            return 0;
        }
    }

    public boolean failed() {
        return failed;
    }
}
