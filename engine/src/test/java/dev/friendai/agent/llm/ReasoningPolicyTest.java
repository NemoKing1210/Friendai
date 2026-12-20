package dev.friendai.agent.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class ReasoningPolicyTest {
    @Test
    void mapsEffortOnlyForKnownProtocolsAndNeverGuessesUnknownFields() {
        assertEquals(ReasoningPolicy.Effort.OFF, ReasoningPolicy.Effort.parse("none"));
        assertEquals(ReasoningPolicy.Effort.HIGH, ReasoningPolicy.Effort.parse("HIGH"));
        assertThrows(IllegalArgumentException.class, () -> ReasoningPolicy.Effort.parse("max"));
        assertTrue(
                ReasoningPolicy.fields("openrouter", ReasoningPolicy.Effort.OFF).isEmpty());
        assertEquals(
                Map.of("reasoning", Map.of("effort", "high")),
                ReasoningPolicy.fields("openrouter", ReasoningPolicy.Effort.HIGH));
        assertEquals(
                Map.of("reasoning_effort", "low"), ReasoningPolicy.fields("openai_chat", ReasoningPolicy.Effort.LOW));
        assertEquals(
                Map.of("reasoning", Map.of("effort", "medium")),
                ReasoningPolicy.fields("openai_responses", ReasoningPolicy.Effort.MEDIUM));
        assertEquals(
                Map.of("thinking", Map.of("type", "enabled", "budget_tokens", 4096)),
                ReasoningPolicy.fields("anthropic_messages", ReasoningPolicy.Effort.MEDIUM));
        assertEquals(
                Map.of("thinkingConfig", Map.of("thinkingBudget", 1024)),
                ReasoningPolicy.fields("gemini", ReasoningPolicy.Effort.LOW));
        assertTrue(ReasoningPolicy.fields("ollama", ReasoningPolicy.Effort.HIGH).isEmpty());
        assertTrue(
                ReasoningPolicy.fields("unknown", ReasoningPolicy.Effort.HIGH).isEmpty());
    }

    @Test
    void reasoningRejectionFallsBackOnceWithoutTheField() {
        assertTrue(ReasoningPolicy.isReasoningRejection("unsupported_parameter", "Unknown parameter: reasoning"));
        assertTrue(ReasoningPolicy.isReasoningRejection("invalid_request_error", "thinking is not supported"));
        assertFalse(ReasoningPolicy.isReasoningRejection("rate_limit", "slow down"));
        assertTrue(ReasoningPolicy.isReasoningRejection("", "reasoning is not supported for this model"));
        assertTrue(ReasoningPolicy.isReasoningRejection("invalid_argument", "thinking is not supported"));
        assertTrue(ReasoningPolicy.isReasoningRejection("", "Unrecognized request argument supplied: reasoning"));
        var plan = ReasoningPolicy.nextAfterRejection(ReasoningPolicy.Effort.HIGH, 100, 1);
        assertEquals(2, plan.attempt());
        assertFalse(plan.includeReasoning());
        assertTrue(plan.retryWithoutReasoning());
        assertEquals(100, plan.maxTokens());
        var exhausted = ReasoningPolicy.nextAfterRejection(ReasoningPolicy.Effort.HIGH, 100, 2);
        assertFalse(exhausted.retryWithoutReasoning());
        assertEquals(2, exhausted.attempt());
    }

    @Test
    void emptyOrTruncatedResponseRetriesOnceWithCappedBudgetAndCancellationDropsIt() {
        var retry = ReasoningPolicy.retryAfterEmpty(ReasoningPolicy.Effort.LOW, 1024, 1, false, true, false)
                .orElseThrow();
        assertEquals(2, retry.attempt());
        assertTrue(retry.retryEmpty());
        assertEquals(2048, retry.maxTokens());
        assertTrue(
                ReasoningPolicy.retryAfterEmpty(ReasoningPolicy.Effort.LOW, 1024, 2, false, true, false)
                        .isEmpty(),
                "never more than two attempts");
        assertTrue(
                ReasoningPolicy.retryAfterEmpty(ReasoningPolicy.Effort.LOW, 1024, 1, false, true, true)
                        .isEmpty(),
                "cancelled generation is dropped, not retried");
        var capped = ReasoningPolicy.retryAfterEmpty(ReasoningPolicy.Effort.HIGH, 10_000, 1, false, true, false)
                .orElseThrow();
        assertEquals(ReasoningPolicy.MAX_TOKEN_CAP, capped.maxTokens());
        var saturated = ReasoningPolicy.retryAfterEmpty(
                        ReasoningPolicy.Effort.HIGH, Integer.MAX_VALUE, 1, false, true, false)
                .orElseThrow();
        assertEquals(ReasoningPolicy.MAX_TOKEN_CAP, saturated.maxTokens(), "a huge budget never overflows the retry");
        assertTrue(
                ReasoningPolicy.retryAfterEmpty(ReasoningPolicy.Effort.LOW, 1024, 1, false, false, false)
                        .isEmpty(),
                "a normal reply is never retried");
        assertTrue(
                ReasoningPolicy.retryAfterEmpty(ReasoningPolicy.Effort.LOW, 1024, 1, true, false, false)
                        .isPresent(),
                "an explicit empty reply retries once even without truncation");
        assertEquals(2, ReasoningPolicy.attempts(9));
    }
}
