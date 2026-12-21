package dev.friendai.agent.llm.stream;

import com.google.gson.JsonObject;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.llm.protocol.ProtocolSupport;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Assembled view of one incremental response. Text is kept in order; tool-call fragments are joined per provider index
 * and only exposed after the stream finishes. Sentence release is deliberately conservative: a sentence is offered to
 * the caller only at its terminator, so a guard sees the whole sentence even when its words arrived in separate chunks.
 * Any increment after {@link StreamDelta.Done} or {@link #stop()} is ignored.
 */
public final class StreamAccumulator {
    private final StringBuilder text = new StringBuilder();
    private final TreeMap<Integer, Builder> calls = new TreeMap<>();
    private int inputTokens = -1;
    private int outputTokens = -1;
    private int cacheReadTokens = -1;
    private int cacheWriteTokens = -1;
    private boolean done;
    private boolean stopped;

    /** Applies one increment; terminal increments close the accumulation. */
    public synchronized void accept(StreamDelta delta) {
        if (delta == null || done || stopped) {
            return;
        }
        switch (delta) {
            case StreamDelta.Text value -> text.append(value.text());
            case StreamDelta.ToolCall value ->
                calls.computeIfAbsent(value.index(), ignored -> new Builder()).merge(value);
            case StreamDelta.Usage value -> {
                if (value.inputTokens() != null) inputTokens = value.inputTokens();
                if (value.outputTokens() != null) outputTokens = value.outputTokens();
                if (value.cacheReadTokens() != null) cacheReadTokens = value.cacheReadTokens();
                if (value.cacheWriteTokens() != null) cacheWriteTokens = value.cacheWriteTokens();
            }
            case StreamDelta.Done ignored -> done = true;
        }
    }

    public synchronized String text() {
        return text.toString();
    }

    /** Current length of the accumulated text without copying it. */
    public synchronized int length() {
        return text.length();
    }

    /** Index of the first sentence terminator at or after {@code from}, or -1 when none arrived yet. */
    public synchronized int indexOfBoundary(int from) {
        for (int i = Math.max(0, from); i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '.' || c == '!' || c == '?' || c == '。' || c == '！' || c == '？') {
                return i;
            }
        }
        return -1;
    }

    public synchronized boolean done() {
        return done;
    }

    public synchronized boolean stopped() {
        return stopped;
    }

    /** Assembles tool calls in provider index order; malformed JSON keeps the raw text and a null arguments object. */
    public synchronized List<ToolCall> toolCalls() {
        List<ToolCall> assembled = new ArrayList<>(calls.size());
        for (Map.Entry<Integer, Builder> entry : calls.entrySet()) {
            int index = entry.getKey();
            Builder builder = entry.getValue();
            String raw = builder.arguments.toString();
            // Match the non-stream assembly: a call with no id or name still names itself through the protocol
            // fallbacks, and present-but-blank arguments are an empty object rather than a missing one.
            String id = builder.id.isBlank() ? ProtocolSupport.unmatchedCallId(index) : builder.id;
            String name = builder.name.isBlank() ? ToolCall.UNNAMED : builder.name;
            JsonObject arguments = builder.malformed ? null : ProtocolSupport.parseArguments(raw);
            assembled.add(new ToolCall(id, name, arguments, raw, ""));
        }
        return List.copyOf(assembled);
    }

    /**
     * The complete response; a tool call wins over the caller's fallback stop reason, except for a truncated reply. A
     * cut-off batch can carry a decoded prefix of calls, and reporting that prefix as ordinary tool use would let the
     * brain run half an order as though the model had finished asking for it.
     */
    public synchronized LlmResponse response(StopReason fallback) {
        List<ToolCall> toolCalls = toolCalls();
        StopReason reason =
                fallback == StopReason.MAX_TOKENS ? fallback : toolCalls.isEmpty() ? fallback : StopReason.TOOL_USE;
        Usage usage = inputTokens < 0 && outputTokens < 0
                ? null
                : new Usage(
                        Math.max(0, inputTokens),
                        Math.max(0, outputTokens),
                        Math.max(0, cacheReadTokens),
                        Math.max(0, cacheWriteTokens));
        return new LlmResponse(text.toString(), toolCalls, reason, usage);
    }

    /** Stops releasing text and tool calls; a late increment is dropped. */
    public synchronized void stop() {
        stopped = true;
    }

    private static final class Builder {
        String id = "";
        String name = "";
        boolean malformed;
        final StringBuilder arguments = new StringBuilder();

        void merge(StreamDelta.ToolCall value) {
            if (id.isEmpty()) id = value.id();
            if (name.isEmpty()) name = value.name();
            if (value.malformedArguments()) malformed = true;
            arguments.append(value.arguments());
        }
    }
}
