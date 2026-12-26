package dev.friendai.agent.llm;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import dev.friendai.agent.llm.model.LlmErrorKind;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.plan.PlanShape;
import dev.friendai.agent.plan.PlannerParser;
import dev.friendai.execution.queue.QueuedStep;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * One bounded fallback for providers that reject native tool calling. The fallback asks for the same JSON plan shape
 * the planner already uses, then maps its reply and ordered steps to ordinary {@link ToolCall}s so the normal offered
 * tool and argument validation path handles every refusal without a second parser.
 */
public final class ToolFallbackPolicy {
    public static final String INSTRUCTION =
            "Tool calling is unavailable. Answer with one JSON object and nothing else: "
                    + "{\"reply\":\"short reply to the player\",\"steps\":[{\"tool\":\"name\",\"args\":{}}]}. "
                    + "Use only the offered tools; omit steps when no action is needed.";

    private static final Gson STRICT =
            new GsonBuilder().setStrictness(Strictness.STRICT).create();
    private static final int MAX_STEPS = 8;
    private static final int MAX_ARGS = 8192;
    private static final int MAX_TOTAL = 49152;

    private ToolFallbackPolicy() {}

    /** True only for a typed 400/404/422 refusal that names tools or functions as unsupported. */
    public static boolean isToolUnsupported(LlmException failure) {
        if (failure == null || failure.kind() != LlmErrorKind.BAD_REQUEST) return false;
        int status = failure.httpStatus();
        if (status != 400 && status != 404 && status != 422) return false;
        String text = ((failure.errorCode() == null ? "" : failure.errorCode()) + " "
                        + (failure.getMessage() == null ? "" : failure.getMessage()))
                .toLowerCase(Locale.ROOT);
        boolean mentions = text.contains("tool") || text.contains("function");
        boolean unsupported = text.contains("unsupported")
                || text.contains("not supported")
                || text.contains("does not support")
                || text.contains("doesn't support")
                || text.contains("unknown")
                || text.contains("unrecognized")
                || text.contains("not allowed")
                || text.contains("not permitted")
                || text.contains("extra")
                || text.contains("unexpected")
                || text.contains("not available")
                || text.contains("disabled");
        return mentions && unsupported;
    }

    /** Parses the fallback JSON reply into assistant text and ordered tool calls, never throwing. */
    public static LlmResponse parseReply(String text, List<ToolSpec> offered, Usage usage) {
        Usage billed = usage == null ? new Usage(0, 0) : usage;
        String reply = "";
        JsonElement root = null;
        try {
            root = STRICT.fromJson(text == null ? "" : text, JsonElement.class);
        } catch (RuntimeException ignored) {
            // Malformed JSON becomes one ordered error call below.
        }
        if (root != null && root.isJsonObject()) {
            JsonObject object = root.getAsJsonObject();
            reply = string(object, "reply");
            JsonElement steps = object.get("steps");
            if (steps == null) {
                return new LlmResponse(reply, List.of(), StopReason.END, billed);
            }
            Map<String, JsonObject> schemas = new LinkedHashMap<>();
            Set<String> names = new LinkedHashSet<>();
            if (offered != null) {
                for (ToolSpec spec : offered) {
                    if (spec == null) continue;
                    schemas.put(spec.name(), spec.parametersSchema());
                    names.add(spec.name());
                }
            }
            PlannerParser.Parsed parsed = PlannerParser.parse(
                    text, schemas, Map.of(), names, MAX_STEPS, MAX_ARGS, MAX_TOTAL, PlanShape.ACTIONS);
            if (parsed.ok()) {
                List<ToolCall> calls = new ArrayList<>();
                int index = 1;
                for (QueuedStep step : parsed.proposal().get().plan().executableActions()) {
                    calls.add(new ToolCall("fallback-" + index++, step.tool(), step.args(), step.argsJson(), null));
                }
                return new LlmResponse(reply, calls, calls.isEmpty() ? StopReason.END : StopReason.TOOL_USE, billed);
            }
            if (steps.isJsonArray()) {
                List<ToolCall> calls = rawCalls(steps.getAsJsonArray());
                return new LlmResponse(reply, calls, calls.isEmpty() ? StopReason.END : StopReason.TOOL_USE, billed);
            }
        }
        List<ToolCall> calls =
                List.of(new ToolCall("fallback-1", ToolCall.UNNAMED, null, text == null ? "" : text, null));
        return new LlmResponse(reply, calls, StopReason.TOOL_USE, billed);
    }

    private static List<ToolCall> rawCalls(com.google.gson.JsonArray steps) {
        List<ToolCall> calls = new ArrayList<>();
        int index = 1;
        for (JsonElement element : steps) {
            if (!element.isJsonObject()) {
                calls.add(new ToolCall("fallback-" + index++, ToolCall.UNNAMED, null, element.toString(), null));
                continue;
            }
            JsonObject step = element.getAsJsonObject();
            String name = string(step, "tool");
            if (name.isBlank()) name = ToolCall.UNNAMED;
            JsonObject args = null;
            String raw = "{}";
            JsonElement value = step.get("args");
            if (value != null && value.isJsonObject()) {
                args = value.getAsJsonObject().deepCopy();
                raw = args.toString();
            } else if (value != null && value.isJsonPrimitive()) {
                raw = value.getAsString();
                try {
                    JsonElement parsed = STRICT.fromJson(raw, JsonElement.class);
                    if (parsed != null && parsed.isJsonObject()) args = parsed.getAsJsonObject();
                } catch (RuntimeException ignored) {
                    // Keep arguments null so the normal tool path reports invalid JSON.
                }
            } else if (value != null) {
                raw = value.toString();
            }
            calls.add(new ToolCall("fallback-" + index++, name, args, raw, null));
        }
        return calls;
    }

    private static String string(JsonObject object, String key) {
        if (object == null || !object.has(key) || !object.get(key).isJsonPrimitive()) return "";
        return object.get(key).getAsString();
    }
}
