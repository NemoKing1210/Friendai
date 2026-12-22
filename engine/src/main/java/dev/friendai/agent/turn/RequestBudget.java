package dev.friendai.agent.turn;

import com.google.gson.JsonObject;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.provider.ContextWindows;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Fits one provider request into a token budget before it is sent.
 *
 * <p>Characters are estimated, not tokenized: ASCII text counts four characters per token, other scripts two and
 * scripts with wide code points (CJK, Hangul, emoji) one, which overstates the count rather than understating it. The
 * budget is the model's context minus the reply reservation, so a long history or a large tool catalog can never
 * overflow the provider and fail after a paid round trip.
 *
 * <p>Two reductions are applied in order, each keeping the exchange a request still needs: optional tool schemas are
 * dropped first (the model can still ask for a group with {@code request_tools}), then whole completed exchanges are
 * removed oldest-first, never the current one and never splitting a tool call from its results. A request that still
 * does not fit is refused with one typed result instead of being sent.
 */
public final class RequestBudget {

    /** Characters per token in ASCII prose, the usual English/code ratio. */
    public static final int ASCII_CHARS_PER_TOKEN = 4;

    /** Characters per token for ASCII punctuation and symbols, which JSON bodies pack densely. */
    public static final int PUNCTUATION_CHARS_PER_TOKEN = 2;

    /** Fixed framing tokens charged for every message envelope (role, separators). */
    public static final int MESSAGE_OVERHEAD_TOKENS = 4;

    /** Fixed framing tokens charged for every tool call and every tool schema. */
    public static final int TOOL_CALL_OVERHEAD_TOKENS = 4;

    /** Fixed framing tokens charged for every offered tool schema. */
    public static final int TOOL_SPEC_OVERHEAD_TOKENS = 8;

    /** Characters per token in Latin-1, Cyrillic, Greek, Arabic and other non-wide scripts. */
    public static final int OTHER_CHARS_PER_TOKEN = 2;

    /** A budget below this is never produced, so the reserve cannot starve a request of every token. */
    private static final int MIN_INPUT_TOKENS = 1_024;

    private RequestBudget() {}

    /** The outcome of fitting: an accepted request or the numbers behind a refusal. */
    public sealed interface Fit {
        /** Tokens the request carries, after any reduction. */
        int tokens();

        /** Tokens the input could use. */
        int budget();
    }

    /** A request that fits, with the reduced lists that are actually sent. */
    public record Fitted(String system, List<Message> history, List<ToolSpec> tools, int tokens, int budget)
            implements Fit {
        public Fitted {
            history = List.copyOf(history);
            tools = List.copyOf(tools);
        }
    }

    /** A request that cannot fit even after every reduction; nothing is sent. */
    public record Refusal(int tokens, int budget) implements Fit {}

    /**
     * Fits a request into the provider's context.
     *
     * @param contextTokens the model's context size, or 0 when the gateway cannot say (the conservative fallback)
     * @param outputTokens the reply reservation, or 0 when the profile does not state one
     * @param essentialTool whether a tool schema must survive narrowing (core tools and {@code request_tools})
     */
    public static Fit fit(
            String system,
            List<Message> history,
            List<ToolSpec> tools,
            int contextTokens,
            int outputTokens,
            Predicate<String> essentialTool) {
        return fit(system, history, tools, contextTokens, outputTokens, essentialTool, name -> false);
    }

    /**
     * The same fit with a second preference: a tool {@code preferredTool} keeps is dropped only after every
     * non-essential, non-preferred tool has gone, so a family the order explicitly named survives a tight budget longer
     * than the optional floor groups it competes with.
     */
    public static Fit fit(
            String system,
            List<Message> history,
            List<ToolSpec> tools,
            int contextTokens,
            int outputTokens,
            Predicate<String> essentialTool,
            Predicate<String> preferredTool) {
        int budget = inputBudget(contextTokens, outputTokens);

        String prompt = system == null ? "" : system;
        List<Message> keptHistory = history == null ? List.of() : history;
        List<ToolSpec> keptTools = tools == null ? List.of() : new ArrayList<>(tools);

        int fixed = estimateTokens(prompt);
        int total = fixed + estimateHistory(keptHistory) + estimateTools(keptTools);

        if (total > budget) {
            // Drop the least valued tools first: optional floor groups from the end, then preferred ones, never core.
            for (int pass = 0; pass < 2 && total > budget; pass++) {
                for (int i = keptTools.size() - 1; i >= 0 && total > budget; i--) {
                    ToolSpec tool = keptTools.get(i);
                    if (essentialTool != null && essentialTool.test(tool.name())) continue;
                    boolean preferred = preferredTool != null && preferredTool.test(tool.name());
                    if (pass == 0 && preferred) continue;
                    total -= estimateTokens(tool);
                    keptTools.remove(i);
                }
            }
        }
        if (total > budget && keptHistory.size() > 1) {
            int historyBudget = Math.max(0, budget - fixed - estimateTools(keptTools));
            List<Message> compacted = compactWholeExchanges(keptHistory, historyBudget);
            if (compacted.size() != keptHistory.size()) {
                total = fixed + estimateHistory(compacted) + estimateTools(keptTools);
                keptHistory = compacted;
            }
        }
        if (total > budget) {
            return new Refusal(total, budget);
        }
        return new Fitted(prompt, keptHistory, keptTools, total, budget);
    }

    /** The input tokens a request may use for its context after reserving the model's reply allowance. */
    public static int inputBudget(int contextTokens, int outputTokens) {
        int context = contextTokens > 0 ? contextTokens : ContextWindows.FALLBACK_TOKENS;
        int reserve = outputTokens > 0 ? outputTokens : ContextWindows.FALLBACK_OUTPUT_TOKENS;
        reserve = Math.min(reserve, Math.max(MIN_INPUT_TOKENS, context / 2));
        return Math.max(MIN_INPUT_TOKENS, context - reserve);
    }

    /** The tokens of a list of history messages, using the same estimate as a request. */
    public static int estimateHistoryTokens(List<Message> history) {
        return estimateHistory(history);
    }

    /** Drops the oldest whole exchanges, keeping the last one whatever its size. */
    static List<Message> compactWholeExchanges(List<Message> history, int historyBudget) {
        // The restored rolling summary is standing context, not a live exchange: it stays at the head of the request
        // while old exchanges after it are dropped.
        boolean leadingSummary = !history.isEmpty() && ConversationSummary.isSummaryMessage(history.get(0));
        int first = leadingSummary ? 1 : 0;
        List<Integer> starts = new ArrayList<>();
        for (int i = first; i < history.size(); i++) {
            if (history.get(i).role() == dev.friendai.agent.llm.model.Role.USER
                    && (!history.get(i).internal() || history.get(i).opensEventTurn())) {
                starts.add(i);
            }
        }
        if (starts.size() <= 1) {
            return history;
        }
        int total = estimateHistory(history);
        int firstKept = 0;
        while (firstKept < starts.size() - 1 && total > historyBudget) {
            int from = starts.get(firstKept);
            int to = starts.get(firstKept + 1);
            total -= estimateHistory(history.subList(from, to));
            firstKept++;
        }
        if (firstKept == 0) {
            return history;
        }
        List<Message> kept = new ArrayList<>();
        if (leadingSummary) kept.add(history.get(0));
        kept.addAll(history.subList(starts.get(firstKept), history.size()));
        return kept;
    }

    /** Conservative token estimate of one message: its envelope, text, tool calls and tool-result fields. */
    public static int estimateTokens(Message message) {
        if (message == null) {
            return 0;
        }
        int tokens = MESSAGE_OVERHEAD_TOKENS;
        tokens += estimateTokens(message.text());
        if (message.toolCallId() != null) tokens += estimateTokens(message.toolCallId());
        if (message.toolName() != null) tokens += estimateTokens(message.toolName());
        for (ToolCall call : message.toolCalls()) {
            tokens += TOOL_CALL_OVERHEAD_TOKENS;
            tokens += estimateTokens(call.id());
            tokens += estimateTokens(call.name());
            tokens += estimateTokens(argumentsText(call));
            tokens += estimateTokens(call.signature());
        }
        return tokens;
    }

    private static String argumentsText(ToolCall call) {
        if (call.rawArguments() != null) return call.rawArguments();
        return call.arguments() == null ? "" : call.arguments().toString();
    }

    /** Conservative token estimate of a tool schema: its name, description and parameter JSON. */
    public static int estimateTokens(ToolSpec spec) {
        if (spec == null) {
            return 0;
        }
        JsonObject schema = spec.parametersSchema();
        return TOOL_SPEC_OVERHEAD_TOKENS
                + estimateTokens(spec.name())
                + estimateTokens(spec.description())
                + estimateTokens(schema == null ? "" : schema.toString());
    }

    /**
     * Conservative token estimate of a text: ASCII prose four characters per token, JSON punctuation and escaped
     * symbols two characters per token, other scripts two and wide scripts one per code point.
     */
    public static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        long prose = 0;
        long dense = 0;
        long other = 0;
        long wide = 0;
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            i += Character.charCount(codePoint);
            if (codePoint == '"' || codePoint == '\\' || codePoint < 0x20) {
                // JSON string escaping: a quote, backslash or control character becomes a two-character escape.
                dense += 2;
            } else if (codePoint < 0x80) {
                if (Character.isLetterOrDigit(codePoint) || codePoint == ' ') {
                    prose++;
                } else {
                    dense++;
                }
            } else if (codePoint < 0x2E80) {
                other++;
            } else {
                wide++;
            }
        }
        return (int) Math.ceil(prose / (double) ASCII_CHARS_PER_TOKEN
                + dense / (double) PUNCTUATION_CHARS_PER_TOKEN
                + other / (double) OTHER_CHARS_PER_TOKEN
                + wide);
    }

    private static int estimateHistory(List<Message> history) {
        int tokens = 0;
        for (Message message : history) {
            tokens += estimateTokens(message);
        }
        return tokens;
    }

    private static int estimateTools(List<ToolSpec> tools) {
        int tokens = 0;
        for (ToolSpec spec : tools) {
            tokens += estimateTokens(spec);
        }
        return tokens;
    }
}
