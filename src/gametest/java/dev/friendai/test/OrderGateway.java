package dev.friendai.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.LlmGateway;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** A tiny scripted model that turns exact chat orders into the matching tool call and records every request. */
final class OrderGateway implements LlmGateway {
    final List<List<Message>> requests = Collections.synchronizedList(new ArrayList<>());
    private final String hangQuestion;
    volatile CompletableFuture<LlmResponse> held;

    OrderGateway() {
        this(null);
    }

    OrderGateway(String hangQuestion) {
        this.hangQuestion = hangQuestion;
    }

    @Override
    public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
        requests.add(new ArrayList<>(messages));
        Message last = messages.get(messages.size() - 1);
        if (last.role() == Role.TOOL) return CompletableFuture.completedFuture(text("Done."));
        String line = "";
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).role() == Role.USER) {
                line = messages.get(i).text();
                break;
            }
        }
        if (hangQuestion != null && line.contains(hangQuestion)) {
            held = new CompletableFuture<>();
            return held;
        }
        ToolCall call = orderFor(line);
        return CompletableFuture.completedFuture(call == null ? text("Okay.") : call(call));
    }

    private static ToolCall orderFor(String line) {
        String command = line == null ? "" : line;
        int marker = command.lastIndexOf("]: ");
        if (marker >= 0) command = command.substring(marker + 3);
        String lower = command.strip().toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("why") || lower.contains("?")) return null;
        if (lower.contains("beck") || lower.contains("главн") || lower.contains("leader"))
            return new ToolCall("call_1", "set_leader", args("{\"name\":\"Beck\"}"), "{\"name\":\"Beck\"}", null);
        if (lower.contains("follow")) return new ToolCall("call_1", "follow_player", args("{}"), "{}", null);
        if (lower.contains("come here"))
            return new ToolCall("call_1", "go_to", args("{\"target\":\"owner\"}"), "{\"target\":\"owner\"}", null);
        if (lower.contains("останов") || lower.contains("стоп") || lower.contains("stop"))
            return new ToolCall("call_1", "stop", args("{}"), "{}", null);
        if (lower.contains("stay")) return new ToolCall("call_1", "stay", args("{}"), "{}", null);
        return null;
    }

    private static JsonObject args(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static LlmResponse call(ToolCall call) {
        return new LlmResponse("", List.of(call), StopReason.TOOL_USE, new Usage(0, 0));
    }

    private static LlmResponse text(String text) {
        return new LlmResponse(text, List.of(), StopReason.END, new Usage(0, 0));
    }
}
