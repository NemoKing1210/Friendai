package dev.friendai.debug;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.companion.view.TeamPlanView;
import dev.friendai.features.memory.transcript.TranscriptEntry;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.companion.CompanionRoster;
import dev.friendai.foundation.diagnostics.DebugLog;
import dev.friendai.foundation.diagnostics.DiagnosticRedaction;
import dev.friendai.foundation.diagnostics.LogEntry;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.runtime.ServerRuntime;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.level.ServerPlayer;

/** Collects the bounded, redacted facts a maintainer needs from one owner's companion. */
public final class DiagnosticCollector {
    private static final int LOG_LIMIT = 200;
    private static final int CHAT_LIMIT = 200;
    private static final int MAX_ROSTER_ROWS = 32;
    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().create();

    private DiagnosticCollector() {}

    public static Map<String, String> collect(
            ServerRuntime runtime, ServerPlayer owner, boolean includeChat, UnaryOperator<String> redactor) {
        Map<String, String> files = new LinkedHashMap<>();
        ServerConfig config = runtime.config();
        var roster = runtime.companions().roster().roster();
        List<CompanionRoster.Entry> members = new java.util.ArrayList<>();
        for (CompanionRoster.Entry entry : roster.all()) {
            if (entry.owner().equals(owner.getUUID()) && entry.state() != CompanionRoster.State.RETIRED) {
                members.add(entry);
            }
            if (members.size() >= MAX_ROSTER_ROWS) break;
        }
        CompanionEntity companion = roster.primaryId(owner.getUUID())
                .flatMap(id -> runtime.companions().findById(id))
                .or(() -> runtime.companions().find(owner.getUUID()))
                .orElse(null);
        List<LogEntry> logs = runtime.sessions()
                .debug()
                .logOf(owner.getUUID())
                .query(new DebugLog.Query(Set.of(), 0L, 0L, LOG_LIMIT, true));

        StringBuilder summary = new StringBuilder();
        summary.append("friendai diagnostic bundle\n");
        summary.append("created: ").append(Instant.now()).append('\n');
        summary.append("subject: ")
                .append(owner.getName().getString())
                .append(" (")
                .append(owner.getUUID())
                .append(")\n");
        summary.append("mod: ").append(version("friendai")).append('\n');
        summary.append("minecraft: ").append(version("minecraft")).append('\n');
        summary.append("fabric loader: ").append(version("fabricloader")).append('\n');
        summary.append("java: ").append(System.getProperty("java.version")).append('\n');
        summary.append("active profile: ").append(config.activeProfile).append('\n');
        summary.append("logs: ").append(runtime.fileLog().root()).append('\n');
        String stores = StoreHealth.summary(runtime.storeStatuses(), owner.getUUID());
        if (!stores.isBlank()) {
            summary.append("persistence:\n").append(stores);
        }
        var logStats = runtime.fileLog().stats();
        summary.append("log records: accepted ")
                .append(logStats.accepted())
                .append(" dropped ")
                .append(logStats.dropped())
                .append(" errors ")
                .append(logStats.errors())
                .append('\n');
        ServerConfig.ProfileConfig profile = config.profiles.get(config.activeProfile);
        if (profile != null) {
            summary.append("provider: ")
                    .append(profile.provider)
                    .append(", model: ")
                    .append(profile.model)
                    .append('\n');
        }
        summary.append("profiles: ").append(config.profiles.keySet()).append('\n');
        if (companion == null) {
            summary.append("companion: absent\n");
        } else {
            summary.append("companion: ")
                    .append(companion.getName().getString())
                    .append(" at ")
                    .append(companion.blockPosition())
                    .append(" in ")
                    .append(companion.level().dimension().identifier())
                    .append(", health ")
                    .append(companion.getHealth())
                    .append(", food ")
                    .append(companion.syncedFood())
                    .append('\n');
            summary.append("queue: ")
                    .append(companion.executionCoordinator().queueSummary())
                    .append('\n');
            summary.append("active task: ")
                    .append(companion.executionCoordinator().currentToolName())
                    .append('\n');
            summary.append("places: ")
                    .append(runtime.placeService().book(companion).all().size())
                    .append('\n');
        }
        var ownerView = roster.ownerView(owner.getUUID());
        summary.append("roster: counted ")
                .append(ownerView.counted())
                .append(", published ")
                .append(ownerView.published())
                .append(", reserved ")
                .append(ownerView.reserved())
                .append(", primary ")
                .append(ownerView.primary().map(CompanionId::toString).orElse("none"))
                .append(", shown ")
                .append(members.size())
                .append('\n');
        List<Map<String, Object>> memberRows = new java.util.ArrayList<>();
        StringBuilder rosterText = new StringBuilder();
        StringBuilder queueText = new StringBuilder();
        for (CompanionRoster.Entry entry : members) {
            CompanionEntity body = runtime.companions().findById(entry.id()).orElse(null);
            boolean leader = entry.id().equals(ownerView.primary().orElse(null));
            String state = body == null ? "unloaded" : "loaded";
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", entry.id().toString());
            row.put("name", entry.name());
            row.put("state", entry.state().name());
            row.put("presence", state);
            row.put("leader", leader);
            summary.append("roster member: ")
                    .append(entry.name())
                    .append(" (")
                    .append(entry.id())
                    .append(") state=")
                    .append(entry.state())
                    .append(" body=")
                    .append(state)
                    .append(leader ? " leader" : "")
                    .append('\n');
            rosterText
                    .append(entry.name())
                    .append(" | ")
                    .append(entry.id())
                    .append(" | ")
                    .append(entry.state())
                    .append(" | ")
                    .append(state)
                    .append(leader ? " | leader" : "")
                    .append('\n');
            queueText
                    .append("# ")
                    .append(entry.name())
                    .append(" (")
                    .append(entry.id())
                    .append(") ")
                    .append(state)
                    .append('\n');
            if (body == null) {
                summary.append("  position: unknown (body not loaded; no chunk was loaded)\n");
                summary.append("  active task: unknown\n");
                summary.append("  queue: unknown\n");
                row.put("position", "unknown");
                row.put("task", "unknown");
                row.put("queue", "unknown");
                queueText.append("unknown (body not loaded)\n");
            } else {
                summary.append("  position: ")
                        .append(body.blockPosition())
                        .append(" in ")
                        .append(body.level().dimension().identifier())
                        .append("\n");
                summary.append("  health: ")
                        .append(body.getHealth())
                        .append(", food ")
                        .append(body.syncedFood())
                        .append('\n');
                summary.append("  active task: ")
                        .append(body.executionCoordinator().currentToolName())
                        .append('\n');
                summary.append("  queue: ")
                        .append(body.executionCoordinator().queueSummary())
                        .append('\n');
                row.put("position", body.blockPosition().toShortString());
                row.put("dimension", body.level().dimension().identifier().toString());
                row.put("health", body.getHealth());
                row.put("food", body.syncedFood());
                row.put("task", body.executionCoordinator().currentToolName());
                row.put("queue", body.executionCoordinator().queueSummary());
                queueText.append(body.executionCoordinator().queueSummary()).append('\n');
                for (var queueRow : body.executionCoordinator().queueRows()) {
                    queueText.append(queueRow).append('\n');
                }
            }
            memberRows.add(row);
        }
        TeamPlanView team = runtime.coordination().teamPlan(owner.getUUID());
        summary.append("team plan: present=")
                .append(team.present())
                .append(", active=")
                .append(team.active())
                .append(", complete=")
                .append(team.complete())
                .append(", workers=")
                .append(team.workers())
                .append(", requested=")
                .append(team.requested())
                .append(", verified=")
                .append(team.verified())
                .append(", remaining=")
                .append(team.remaining())
                .append(", blocked=")
                .append(team.blocked())
                .append('\n');
        StringBuilder teamText = new StringBuilder();
        for (TeamPlanView.Row row : team.rows()) {
            summary.append("  team ")
                    .append(row.worker())
                    .append(": state=")
                    .append(row.state())
                    .append(" item=")
                    .append(row.itemId())
                    .append(" verified=")
                    .append(row.verified())
                    .append("/")
                    .append(row.requested())
                    .append(row.blocked() ? " blocked" : "")
                    .append('\n');
            teamText.append(row.worker())
                    .append(" | ")
                    .append(row.itemId())
                    .append(" | ")
                    .append(row.verified())
                    .append('/')
                    .append(row.requested())
                    .append(" | ")
                    .append(row.state())
                    .append(" | ")
                    .append(row.blocked() ? "blocked" : "")
                    .append('\n');
        }
        Map<String, Object> rosterJson = new LinkedHashMap<>();
        rosterJson.put("counted", ownerView.counted());
        rosterJson.put("published", ownerView.published());
        rosterJson.put("reserved", ownerView.reserved());
        rosterJson.put("primary", ownerView.primary().map(CompanionId::toString).orElse(""));
        rosterJson.put("members", memberRows);
        files.put("roster.json", PRETTY.toJson(rosterJson));
        files.put("team.txt", teamText.toString());
        summary.append("memory: ")
                .append(runtime.memory().book(owner.getUUID()).allFacts().size())
                .append(" facts, ")
                .append(runtime.memory().book(owner.getUUID()).players().size())
                .append(" players\n");
        summary.append("skills: ")
                .append(runtime.skills().listed(owner.getUUID()).size())
                .append('\n');
        summary.append("tools: ").append(runtime.sessions().toolNames().size()).append('\n');
        summary.append("included chat: ").append(includeChat).append('\n');
        summary.append("last provider error: ").append(lastProviderError(logs)).append('\n');
        files.put("summary.txt", summary.toString());

        String configJson = PRETTY.toJson(JsonParser.parseString(new Gson().toJson(config)));
        String maskedConfig = PRETTY.toJson(DiagnosticRedaction.maskConfig(JsonParser.parseString(configJson)));
        files.put("config.json", maskedConfig);
        Map<String, String> fingerprintFacts = new LinkedHashMap<>();
        fingerprintFacts.put("mod", version("friendai"));
        fingerprintFacts.put("minecraft", version("minecraft"));
        fingerprintFacts.put("fabricloader", version("fabricloader"));
        fingerprintFacts.put("java", System.getProperty("java.version"));
        fingerprintFacts.put("profile", config.activeProfile);
        if (profile != null) {
            fingerprintFacts.put("provider", String.valueOf(profile.provider));
            fingerprintFacts.put("model", String.valueOf(profile.model));
        }
        fingerprintFacts.putAll(DiagnosticRuntimeFacts.effectiveSettings(config));
        fingerprintFacts.put("rosterCount", Integer.toString(ownerView.counted()));
        fingerprintFacts.put(
                "configHash",
                dev.friendai.foundation.diagnostics.DiagnosticFingerprint.compute(Map.of("config", maskedConfig)));
        Map<String, Object> fingerprint = new LinkedHashMap<>();
        fingerprint.put("schema", 1);
        fingerprint.put(
                "fingerprint", dev.friendai.foundation.diagnostics.DiagnosticFingerprint.compute(fingerprintFacts));
        fingerprint.put("facts", dev.friendai.foundation.diagnostics.DiagnosticFingerprint.canonical(fingerprintFacts));
        files.put("fingerprint.json", PRETTY.toJson(fingerprint));

        if (!queueText.isEmpty()) {
            files.put("queue.txt", queueText.toString());
        } else if (companion != null) {
            String queue = companion.executionCoordinator().queueSummary() + "\n"
                    + companion.executionCoordinator().queueRows().stream()
                            .map(row -> row.toString())
                            .collect(Collectors.joining("\n"));
            files.put("queue.txt", queue);
        }
        if (rosterText.length() > 0) {
            files.put("roster.txt", rosterText.toString());
        }
        files.put(
                "tasks.json",
                PRETTY.toJson(
                        runtime.sessions().debug().historyOf(owner.getUUID()).recent()));
        files.put(
                "log.txt",
                logs.stream()
                        .map(entry -> "[" + entry.id() + "] " + entry.kind() + " " + entry.text())
                        .collect(Collectors.joining("\n")));
        files.put("tools.txt", String.join("\n", runtime.sessions().toolNames()));
        if (includeChat) {
            files.put("chat.txt", chat(runtime, owner));
        }
        if (redactor != null) {
            files.replaceAll((name, text) -> redactor.apply(text));
        }
        return files;
    }

    private static String version(String modId) {
        return FabricLoader.getInstance()
                .getModContainer(modId)
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse("unknown");
    }

    private static String lastProviderError(List<LogEntry> logs) {
        for (LogEntry entry : logs) {
            if (entry.text().contains("LLM request failed")) {
                return entry.text();
            }
        }
        return "none";
    }

    private static String chat(ServerRuntime runtime, ServerPlayer owner) {
        List<TranscriptEntry> entries =
                runtime.transcripts().book(owner.getUUID()).all(CHAT_LIMIT, System.currentTimeMillis());
        return entries.stream()
                .filter(entry -> owner.getUUID().equals(entry.playerUuid()))
                .map(entry -> entry.atMillis() + " " + entry.speaker() + ": " + entry.text())
                .collect(Collectors.joining("\n"));
    }
}
