package dev.friendai.agent.llm.provider;

import dev.friendai.agent.llm.ReasoningPolicy;
import java.util.List;

/**
 * A resolved profile ready for use.
 *
 * @param apiKey already resolved (no "env:" prefix)
 * @param baseUrl nullable, overrides the preset
 * @param routingOverride nullable, replaces the preset routing
 * @param contextTokens model context size override, or 0 to use the shipped model table
 * @param reasoningEffort how much thinking the provider may spend; OFF sends no reasoning fields
 * @param providerPreferences optional OpenRouter upstream routing preferences; empty adds no wire field
 */
public record LlmProfile(
        String provider,
        String model,
        String apiKey,
        String baseUrl,
        List<RoutingRule> routingOverride,
        Double temperature,
        int maxTokens,
        int contextTokens,
        ReasoningPolicy.Effort reasoningEffort,
        ProviderPreferences providerPreferences) {
    public LlmProfile {
        reasoningEffort = reasoningEffort == null ? ReasoningPolicy.Effort.OFF : reasoningEffort;
        providerPreferences = providerPreferences == null ? ProviderPreferences.EMPTY : providerPreferences;
    }

    public LlmProfile(
            String provider,
            String model,
            String apiKey,
            String baseUrl,
            List<RoutingRule> routingOverride,
            Double temperature,
            int maxTokens,
            int contextTokens,
            ReasoningPolicy.Effort reasoningEffort) {
        this(
                provider,
                model,
                apiKey,
                baseUrl,
                routingOverride,
                temperature,
                maxTokens,
                contextTokens,
                reasoningEffort,
                ProviderPreferences.EMPTY);
    }

    public LlmProfile(
            String provider,
            String model,
            String apiKey,
            String baseUrl,
            List<RoutingRule> routingOverride,
            Double temperature,
            int maxTokens,
            int contextTokens) {
        this(
                provider,
                model,
                apiKey,
                baseUrl,
                routingOverride,
                temperature,
                maxTokens,
                contextTokens,
                ReasoningPolicy.Effort.OFF,
                ProviderPreferences.EMPTY);
    }

    public LlmProfile(
            String provider,
            String model,
            String apiKey,
            String baseUrl,
            List<RoutingRule> routingOverride,
            Double temperature,
            int maxTokens) {
        this(
                provider,
                model,
                apiKey,
                baseUrl,
                routingOverride,
                temperature,
                maxTokens,
                0,
                ReasoningPolicy.Effort.OFF,
                ProviderPreferences.EMPTY);
    }

    @Override
    public String toString() {
        return "LlmProfile[provider=" + provider + ", model=" + model + ", apiKey=***]";
    }
}
