package dev.friendai.agent.llm;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Per-profile reasoning effort mapping and bounded retry policy. Effort maps to provider-specific fields only where
 * known; an unsupported protocol sends nothing. A provider rejection of the reasoning field retries once without it.
 * An empty or truncated response is retried at most once with a larger bounded token budget, never more than two
 * attempts for the turn; a cancelled/late generation is dropped and never retried.
 */
public final class ReasoningPolicy {
    public static final int MAX_ATTEMPTS = 2;
    public static final int MAX_TOKEN_CAP = 16_384;

    public enum Effort {
        OFF,
        LOW,
        MEDIUM,
        HIGH;

        public static Effort parse(String raw) {
            if (raw == null || raw.isBlank()) return OFF;
            return switch (raw.strip().toLowerCase(Locale.ROOT)) {
                case "off", "none", "0" -> OFF;
                case "low", "1" -> LOW;
                case "medium", "med", "2" -> MEDIUM;
                case "high", "3" -> HIGH;
                default -> throw new IllegalArgumentException("effort must be off, low, medium or high");
            };
        }
    }

    public record RequestBody(Map<String, Object> fields) {
        public RequestBody {
            fields = Map.copyOf(fields);
        }
    }

    public record Plan(
            Effort effort,
            boolean includeReasoning,
            int maxTokens,
            boolean retryWithoutReasoning,
            boolean retryEmpty,
            int attempt) {}

    private ReasoningPolicy() {}

    /** Known wire mapping: OpenRouter/OpenAI chat use reasoning effort; Responses uses reasoning.effort; Anthropic
     * thinking gets a budget tier; Gemini uses thinkingBudget; unknown protocols send no reasoning fields. */
    public static Map<String, Object> fields(String protocol, Effort effort) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (effort == null || effort == Effort.OFF || protocol == null || protocol.isBlank()) return fields;
        String key = protocol.strip().toLowerCase(Locale.ROOT);
        switch (key) {
            case "openrouter" -> {
                Map<String, Object> reasoning = new LinkedHashMap<>();
                reasoning.put("effort", effort.name().toLowerCase(Locale.ROOT));
                fields.put("reasoning", reasoning);
            }
            case "openai_chat", "openai_compatible" ->
                fields.put("reasoning_effort", effort.name().toLowerCase(Locale.ROOT));
            case "openai_responses" -> {
                Map<String, Object> reasoning = new LinkedHashMap<>();
                reasoning.put("effort", effort.name().toLowerCase(Locale.ROOT));
                fields.put("reasoning", reasoning);
            }
            case "anthropic_messages" ->
                fields.put("thinking", Map.of("type", "enabled", "budget_tokens", budget(effort)));
            case "gemini" -> fields.put("thinkingConfig", Map.of("thinkingBudget", budget(effort)));
            default -> {
                // Unsupported provider: never guess an unknown field.
            }
        }
        return fields;
    }

    private static int budget(Effort effort) {
        return switch (effort) {
            case LOW -> 1_024;
            case MEDIUM -> 4_096;
            case HIGH -> 12_288;
            default -> 0;
        };
    }

    /** True when a typed provider error indicates the reasoning/thinking field itself was rejected. */
    public static boolean isReasoningRejection(String errorCode, String errorMessage) {
        String code = errorCode == null ? "" : errorCode.toLowerCase(Locale.ROOT);
        String message = errorMessage == null ? "" : errorMessage.toLowerCase(Locale.ROOT);
        boolean mentionsReasoning = message.contains("reasoning") || message.contains("thinking");
        boolean unsupported = message.contains("unknown")
                || message.contains("unsupported")
                || message.contains("not supported")
                || message.contains("not permitted")
                || message.contains("not allowed")
                || message.contains("unrecognized")
                || message.contains("extra input");
        if (code.contains("unsupported_parameter") && mentionsReasoning) {
            return true;
        }
        if ((code.contains("invalid_request") || code.contains("invalid_argument"))
                && mentionsReasoning
                && unsupported) {
            return true;
        }
        return mentionsReasoning && unsupported;
    }

    /** Attempt 1 includes the effort when supported; a reasoning rejection moves attempt 2 to plain fields. */
    public static Plan nextAfterRejection(Effort effort, int capturedTokens, int attempt) {
        int next = Math.max(1, attempt);
        if (next >= MAX_ATTEMPTS) return new Plan(effort, false, cappedTokens(capturedTokens), false, false, next);
        return new Plan(effort, false, cappedTokens(capturedTokens), true, false, next + 1);
    }

    /** An empty or truncated response may retry once with a larger bounded token budget. */
    public static Optional<Plan> retryAfterEmpty(
            Effort effort,
            int plannedTokens,
            int attempt,
            boolean emptyResponse,
            boolean truncated,
            boolean cancelled) {
        if (cancelled || attempt >= MAX_ATTEMPTS) return Optional.empty();
        if (!truncated && !emptyResponse) return Optional.empty();
        long grown = Math.max((long) plannedTokens + 1L, Math.max(512L, (long) plannedTokens * 2L));
        int nextTokens = (int) Math.min(MAX_TOKEN_CAP, grown);
        return Optional.of(new Plan(effort, effort != Effort.OFF, nextTokens, false, true, attempt + 1));
    }

    public static int cappedTokens(int tokens) {
        return Math.max(1, Math.min(MAX_TOKEN_CAP, tokens));
    }

    /** Never returns more than two attempts for one turn. */
    public static int attempts(int currentAttempt) {
        return Math.min(MAX_ATTEMPTS, Math.max(0, currentAttempt));
    }
}
