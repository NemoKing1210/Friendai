package dev.friendai.debug;

import dev.friendai.infrastructure.config.ServerConfig;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The minimum redacted effective runtime settings that identify a reproducible server configuration. Values come from
 * the already validated runtime {@link ServerConfig}; no credential, endpoint or prompt text is copied.
 */
public final class DiagnosticRuntimeFacts {
    private DiagnosticRuntimeFacts() {}

    public static Map<String, String> effectiveSettings(ServerConfig config) {
        Map<String, String> facts = new LinkedHashMap<>();
        if (config == null) return facts;
        facts.put("activeProfile", String.valueOf(config.activeProfile));
        ServerConfig.ProfileConfig profile = config.profiles == null ? null : config.profiles.get(config.activeProfile);
        if (profile != null) {
            facts.put("provider", String.valueOf(profile.provider));
            facts.put("model", String.valueOf(profile.model));
            facts.put("maxTokens", Integer.toString(profile.maxTokens));
            facts.put("temperature", String.valueOf(profile.temperature));
        }
        if (config.agent != null) {
            String planner = config.agent.planner == null || config.agent.planner.isBlank()
                    ? String.valueOf(config.activeProfile)
                    : config.agent.planner;
            facts.put("plannerProfile", planner);
            facts.put("plannerRetries", Integer.toString(config.agent.plannerRetries));
            facts.put("plannerTimeoutSec", Integer.toString(config.agent.plannerTimeoutSec));
            facts.put("plannerMode", String.valueOf(config.agent.plannerMode));
            facts.put("plannerBudget", Integer.toString(config.agent.promptBudget));
            facts.put("initiative", String.valueOf(config.agent.initiative));
            facts.put("maxReplans", Integer.toString(config.agent.maxReplans));
        }
        if (config.brain != null) {
            facts.put("maxToolStepsPerTurn", Integer.toString(config.brain.maxToolStepsPerTurn));
            facts.put("historyMessages", Integer.toString(config.brain.historyMessages));
            facts.put("requestTimeoutSec", Integer.toString(config.brain.requestTimeoutSec));
        }
        if (config.pathing != null) {
            facts.put("searchBudgetMs", Integer.toString(config.pathing.searchBudgetMs));
            facts.put("searchBudgetPerTickMs", Integer.toString(config.pathing.searchBudgetPerTickMs));
            facts.put("maxNodes", Integer.toString(config.pathing.maxNodes));
            facts.put("maxGatherBlocks", Integer.toString(config.pathing.maxGatherBlocks));
        }
        if (config.tasks != null) {
            facts.put("queueMaxJobs", Integer.toString(config.tasks.queueMaxJobs));
            facts.put("queueMaxPlans", Integer.toString(config.tasks.queueMaxPlans));
            facts.put("queueMaxStepsPerAdd", Integer.toString(config.tasks.queueMaxStepsPerAdd));
            facts.put("taskTimeoutSec", Integer.toString(config.tasks.taskTimeoutSec));
            facts.put("freeTimeWatchdogSec", Integer.toString(config.tasks.freeTimeWatchdogSec));
        }
        if (config.companion != null) {
            facts.put("maxCompanionsPerOwner", Integer.toString(config.companion.maxPerOwner));
            facts.put("companionLanguage", String.valueOf(config.companion.language));
        }
        if (config.chat != null) {
            facts.put("ambientSpeech", Boolean.toString(config.chat.ambientSpeech));
            facts.put("hearingRadius", Integer.toString(config.chat.hearingRadius));
            facts.put("maxReplyChars", Integer.toString(config.chat.maxReplyChars));
        }
        if (config.logging != null) {
            facts.put("logLevel", String.valueOf(config.logging.level));
            facts.put("logDigest", Boolean.toString(config.logging.digest));
            facts.put("logMaxFileBytes", Long.toString(config.logging.maxFileBytes));
            facts.put("logRetentionDays", Integer.toString(config.logging.retentionDays));
        }
        facts.put("settingsSource", "validated-runtime");
        return facts;
    }
}
