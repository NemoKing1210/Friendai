package dev.friendai.agent.llm.protocol;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import dev.friendai.agent.llm.ReasoningPolicy;
import dev.friendai.agent.llm.model.LlmRequest;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.provider.Endpoint;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** Helpers shared by all protocol implementations. */
public final class ProtocolSupport {
    private ProtocolSupport() {}

    /** Parses tool arguments sent as a JSON string. Returns null if blank, malformed or not an object. */
    public static JsonObject parseArguments(String raw) {
        if (raw == null || raw.isBlank()) {
            return new JsonObject();
        }
        try {
            JsonElement e = JsonParser.parseString(raw);
            return e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    public static String callId(int index) {
        return "call_" + index;
    }

    public static Map<String, String> headers(Endpoint endpoint) {
        Map<String, String> h = new LinkedHashMap<>();
        endpoint.authStyle().apply(h, endpoint.apiKey());
        h.putAll(endpoint.extraHeaders());
        return h;
    }

    public static URI uri(Endpoint endpoint, String path) {
        return URI.create(endpoint.baseUrl() + path);
    }

    /**
     * Adds the profile's provider-specific reasoning fields to a wire body, using the request's explicit reasoning
     * protocol when one was set and the protocol id otherwise. A disabled or unknown mapping adds nothing.
     */
    public static void applyReasoning(JsonObject target, String protocolId, LlmRequest request) {
        if (target == null || request == null || !request.includeReasoning()) {
            return;
        }
        String protocol = request.reasoningProtocol().isBlank() ? protocolId : request.reasoningProtocol();
        for (Map.Entry<String, Object> field :
                ReasoningPolicy.fields(protocol, request.reasoningEffort()).entrySet()) {
            target.add(field.getKey(), jsonValue(field.getValue()));
        }
    }

    /**
     * Adds the optional OpenRouter upstream-provider routing object. An empty preference adds nothing so ordinary
     * wire bodies stay byte-for-byte unchanged; lists are bounded and only non-empty fields are emitted.
     */
    public static void applyProviderPreferences(
            JsonObject target, dev.friendai.agent.llm.provider.ProviderPreferences prefs) {
        if (target == null || prefs == null || prefs.isEmpty() || target.has("provider")) {
            return;
        }
        JsonObject provider = new JsonObject();
        if (prefs.requireParameters() != null) provider.addProperty("require_parameters", prefs.requireParameters());
        if (prefs.allowFallbacks() != null) provider.addProperty("allow_fallbacks", prefs.allowFallbacks());
        if (!prefs.only().isEmpty()) {
            JsonArray only = new JsonArray();
            for (String slug : prefs.only()) only.add(slug);
            provider.add("only", only);
        }
        if (!prefs.ignore().isEmpty()) {
            JsonArray ignore = new JsonArray();
            for (String slug : prefs.ignore()) ignore.add(slug);
            provider.add("ignore", ignore);
        }
        if (provider.size() > 0) target.add("provider", provider);
    }

    private static JsonElement jsonValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            JsonObject object = new JsonObject();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                object.add(String.valueOf(entry.getKey()), jsonValue(entry.getValue()));
            }
            return object;
        }
        if (value instanceof Number number) {
            return new JsonPrimitive(number);
        }
        if (value instanceof Boolean bool) {
            return new JsonPrimitive(bool);
        }
        return new JsonPrimitive(String.valueOf(value));
    }

    /** Serializes tool arguments for the wire as a JSON object string; "{}" when they were malformed. */
    public static String argumentsString(JsonObject arguments) {
        return arguments == null ? "{}" : arguments.toString();
    }

    public static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return null;
        return e.getAsString();
    }

    /** Strict string member: a number, object, array, null or absent value is not a string. */
    public static String stringField(JsonObject o, String key) {
        JsonElement e = o == null ? null : o.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
    }

    /** A correlation placeholder for an envelope whose provider omitted or malformed a required call id. */
    public static String unmatchedCallId(int index) {
        return ToolCall.UNMATCHED_ID_PREFIX + (index + 1);
    }

    /**
     * OpenAI's tool arguments arrive as a JSON string. An absent value is a valid empty call; a JSON string is parsed
     * exactly as before; any other shape is malformed and kept only as bounded raw text with no parsed object, so the
     * call becomes one ordered error result instead of decoding the whole reply as failed or executing defaults.
     */
    public static ToolArguments openAiArguments(JsonObject owner, String key) {
        JsonElement value = owner == null ? null : owner.get(key);
        if (value == null || value.isJsonNull()) {
            return new ToolArguments(new JsonObject(), "{}");
        }
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            String raw = value.getAsString();
            return new ToolArguments(parseArguments(raw), raw);
        }
        String raw = value.toString();
        if (raw.length() > 4_096) raw = raw.substring(0, 4_096);
        return new ToolArguments(null, raw);
    }

    public static JsonObject obj(JsonObject o, String key) {
        if (o == null) {
            return null;
        }
        JsonElement e = o.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    /**
     * The tool name a provider envelope carries. A missing, null or blank name becomes {@link ToolCall#UNNAMED}, so a
     * malformed envelope still produces a call with an identity the brain can refuse and echo back.
     */
    public static String toolName(JsonObject o, String key) {
        String name = stringField(o, key);
        return name == null || name.isBlank() ? ToolCall.UNNAMED : name;
    }

    /**
     * A tool call's arguments and their raw text, from a provider envelope.
     *
     * <p>An absent or null value is a valid call with no arguments. A JSON object is kept as it arrived. Anything
     * else — a string, an array, a number — is malformed: it is kept as raw text with no parsed object, so
     * {@link dev.friendai.execution.tool.ToolRegistry} refuses it as one ordered error instead of running the tool on
     * defaults the model never asked for.
     */
    public record ToolArguments(JsonObject arguments, String raw) {}

    public static ToolArguments toolArguments(JsonObject owner, String key) {
        JsonElement value = owner == null ? null : owner.get(key);
        if (value == null || value.isJsonNull()) {
            return new ToolArguments(new JsonObject(), "{}");
        }
        if (value.isJsonObject()) {
            JsonObject object = value.getAsJsonObject();
            return new ToolArguments(object, object.toString());
        }
        return new ToolArguments(null, value.toString());
    }

    public static JsonArray arr(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonArray() ? e.getAsJsonArray() : new JsonArray();
    }

    public static int intOr(JsonObject o, String key, int fallback) {
        JsonElement e = o == null ? null : o.get(key);
        return e == null || e.isJsonNull() ? fallback : e.getAsInt();
    }

    /**
     * Decodes a reply on the exchange's own future, so cancelling the decoder cancels the HTTP exchange under it.
     * {@code thenApply} would return a dependent stage instead: cancelling that detaches the answer and leaves the
     * request, its retries and its backoff running, which is how a stopped turn kept spending money.
     */
    public static <T, R> CompletableFuture<R> decode(CompletableFuture<T> exchange, Function<T, R> decoder) {
        CompletableFuture<R> decoded = new CompletableFuture<>();
        exchange.whenComplete((value, error) -> {
            if (decoded.isCancelled()) return;
            if (error != null) {
                decoded.completeExceptionally(error);
                return;
            }
            try {
                decoded.complete(decoder.apply(value));
            } catch (RuntimeException broken) {
                decoded.completeExceptionally(broken);
            }
        });
        decoded.whenComplete((ignored, error) -> {
            if (decoded.isCancelled()) exchange.cancel(true);
        });
        return decoded;
    }

    public static List<String> idsOf(JsonArray array, String field) {
        List<String> out = new ArrayList<>();
        for (JsonElement e : array) {
            String v = str(e.getAsJsonObject(), field);
            if (v != null) {
                out.add(v);
            }
        }
        return out;
    }
}
