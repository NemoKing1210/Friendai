package dev.friendai.agent.llm.provider;

import java.util.List;

/**
 * A resolved profile ready for use.
 *
 * @param apiKey already resolved (no "env:" prefix)
 * @param baseUrl nullable, overrides the preset
 * @param routingOverride nullable, replaces the preset routing
 * @param contextTokens model context size override, or 0 to use the shipped model table
 */
public record LlmProfile(
        String provider,
        String model,
        String apiKey,
        String baseUrl,
        List<RoutingRule> routingOverride,
        Double temperature,
        int maxTokens,
        int contextTokens) {
    public LlmProfile(
            String provider,
            String model,
            String apiKey,
            String baseUrl,
            List<RoutingRule> routingOverride,
            Double temperature,
            int maxTokens) {
        this(provider, model, apiKey, baseUrl, routingOverride, temperature, maxTokens, 0);
    }

    @Override
    public String toString() {
        return "LlmProfile[provider=" + provider + ", model=" + model + ", apiKey=***]";
    }
}
