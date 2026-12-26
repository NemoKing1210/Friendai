package dev.friendai.agent.coordination;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Bounded JSON payload for one active shared objective, restored across a server restart. */
public final class ObjectiveSave {
    public static final int FORMAT_VERSION = 1;
    public static final int MAX_INPUT = 64 * 1024;
    public static final int MAX_BRANCHES = 32;
    public static final int MAX_TEXT = 512;
    public static final int MAX_TOOL = 64;
    public static final int MAX_WORKER = 128;
    public static final int MAX_ARGS = 8 * 1024;
    public static final int MAX_RETRIES = 64;

    /** One branch's immutable specification and its live dependency state. */
    public record Branch(
            UUID id,
            TeamObjective.Role role,
            String description,
            String workerName,
            String tool,
            JsonObject args,
            List<Integer> prerequisites,
            int requested,
            int verified,
            TeamObjective.State state,
            String blocker,
            CompanionId worker,
            long jobId) {
        public Branch {
            if (id == null || role == null || state == null) {
                throw new IllegalArgumentException("a saved branch needs an id, role and state");
            }
            description = bounded(description, MAX_TEXT);
            workerName = bounded(workerName, MAX_WORKER);
            tool = bounded(tool, MAX_TOOL);
            blocker = bounded(blocker, MAX_TEXT);
            args = args == null ? new JsonObject() : args.deepCopy();
            if (args.toString().length() > MAX_ARGS) {
                throw new IllegalArgumentException("saved branch arguments are too large");
            }
            requested = Math.max(0, requested);
            verified = requested == 0 ? Math.max(0, verified) : Math.max(0, Math.min(verified, requested));
            prerequisites = prerequisites == null ? List.of() : List.copyOf(prerequisites);
            jobId = Math.max(0L, jobId);
        }
    }

    /** The persisted objective, its ordered branches and the bounded retry counters. */
    public record Objective(
            String objective, String team, boolean autonomous, List<Branch> branches, Map<Integer, Integer> retries) {
        public Objective {
            objective = bounded(objective, MAX_TEXT);
            team = bounded(team, MAX_TOOL);
            if (branches == null || branches.isEmpty() || branches.size() > MAX_BRANCHES) {
                throw new IllegalArgumentException("a saved objective needs 1 to " + MAX_BRANCHES + " branches");
            }
            List<Branch> ordered = List.copyOf(branches);
            branches = ordered;
            Map<Integer, Integer> clean = new LinkedHashMap<>();
            if (retries != null) {
                retries.forEach((index, count) -> {
                    if (index != null
                            && count != null
                            && index >= 0
                            && index < ordered.size()
                            && count > 0
                            && count <= MAX_RETRIES) {
                        clean.put(index, count);
                    }
                });
            }
            retries = Map.copyOf(clean);
        }
    }

    private ObjectiveSave() {}

    public static String encode(Objective objective) {
        JsonObject root = new JsonObject();
        root.addProperty("version", FORMAT_VERSION);
        root.addProperty("objective", objective.objective());
        root.addProperty("team", objective.team());
        root.addProperty("autonomous", objective.autonomous());
        JsonArray rows = new JsonArray();
        for (Branch branch : objective.branches()) {
            JsonObject row = new JsonObject();
            row.addProperty("id", branch.id().toString());
            row.addProperty("role", branch.role().name());
            row.addProperty("description", branch.description());
            row.addProperty("workerName", branch.workerName());
            row.addProperty("tool", branch.tool());
            row.add("args", branch.args());
            JsonArray prerequisites = new JsonArray();
            for (int index : branch.prerequisites()) prerequisites.add(index);
            row.add("prerequisites", prerequisites);
            row.addProperty("requested", branch.requested());
            row.addProperty("verified", branch.verified());
            row.addProperty("state", branch.state().name());
            row.addProperty("blocker", branch.blocker());
            if (branch.worker() != null)
                row.addProperty("worker", branch.worker().toString());
            if (branch.jobId() > 0) row.addProperty("job", branch.jobId());
            rows.add(row);
        }
        root.add("branches", rows);
        if (!objective.retries().isEmpty()) {
            JsonObject retries = new JsonObject();
            objective.retries().forEach((index, count) -> retries.addProperty(Integer.toString(index), count));
            root.add("retries", retries);
        }
        String encoded = root.toString();
        if (encoded.length() > MAX_INPUT) throw new IllegalArgumentException("objective save is too large");
        return encoded;
    }

    public static Optional<Objective> decode(String saved) {
        if (saved == null || saved.isBlank() || saved.length() > MAX_INPUT) return Optional.empty();
        try {
            JsonObject root = JsonParser.parseString(saved).getAsJsonObject();
            if (!root.has("version") || root.get("version").getAsInt() != FORMAT_VERSION) {
                return Optional.empty();
            }
            String objective = root.get("objective").getAsString();
            String team = root.get("team").getAsString();
            boolean autonomous =
                    root.has("autonomous") && root.get("autonomous").getAsBoolean();
            JsonArray rows = root.getAsJsonArray("branches");
            if (rows == null || rows.isEmpty() || rows.size() > MAX_BRANCHES) return Optional.empty();
            List<Branch> branches = new ArrayList<>();
            Set<UUID> ids = new LinkedHashSet<>();
            for (int index = 0; index < rows.size(); index++) {
                JsonElement element = rows.get(index);
                if (!element.isJsonObject()) return Optional.empty();
                JsonObject row = element.getAsJsonObject();
                UUID id = UUID.fromString(row.get("id").getAsString());
                if (!ids.add(id)) return Optional.empty();
                TeamObjective.Role role =
                        TeamObjective.Role.valueOf(row.get("role").getAsString());
                TeamObjective.State state =
                        TeamObjective.State.valueOf(row.get("state").getAsString());
                String description =
                        row.has("description") ? row.get("description").getAsString() : "";
                String workerName =
                        row.has("workerName") ? row.get("workerName").getAsString() : "";
                String tool = row.get("tool").getAsString();
                if (tool.isBlank()) return Optional.empty();
                JsonElement argsElement = row.get("args");
                if (argsElement == null || !argsElement.isJsonObject()) return Optional.empty();
                JsonObject args = argsElement.getAsJsonObject();
                List<Integer> prerequisites = new ArrayList<>();
                Set<Integer> seen = new LinkedHashSet<>();
                JsonElement prerequisitesElement = row.get("prerequisites");
                if (prerequisitesElement != null && !prerequisitesElement.isJsonNull()) {
                    if (!prerequisitesElement.isJsonArray()) return Optional.empty();
                    for (JsonElement join : prerequisitesElement.getAsJsonArray()) {
                        int prerequisite = join.getAsInt();
                        if (prerequisite < 0 || prerequisite >= index || !seen.add(prerequisite)) {
                            return Optional.empty();
                        }
                        prerequisites.add(prerequisite);
                    }
                }
                int requested = Math.max(0, row.get("requested").getAsInt());
                int verified = Math.max(0, row.get("verified").getAsInt());
                String blocker = row.has("blocker") ? row.get("blocker").getAsString() : "";
                CompanionId worker = row.has("worker")
                        ? CompanionId.parse(row.get("worker").getAsString()).orElse(null)
                        : null;
                long job = row.has("job") ? Math.max(0L, row.get("job").getAsLong()) : 0L;
                branches.add(new Branch(
                        id,
                        role,
                        description,
                        workerName,
                        tool,
                        args,
                        prerequisites,
                        requested,
                        verified,
                        state,
                        blocker,
                        worker,
                        job));
            }
            Map<Integer, Integer> retries = new LinkedHashMap<>();
            if (root.has("retries") && root.get("retries").isJsonObject()) {
                for (Map.Entry<String, JsonElement> entry :
                        root.getAsJsonObject("retries").entrySet()) {
                    int index = Integer.parseInt(entry.getKey());
                    int count = entry.getValue().getAsInt();
                    if (index < 0 || index >= branches.size() || count < 0 || count > MAX_RETRIES) {
                        return Optional.empty();
                    }
                    if (count > 0) retries.put(index, count);
                }
            }
            return Optional.of(new Objective(objective, team, autonomous, branches, retries));
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }

    private static String bounded(String text, int limit) {
        if (text == null) return "";
        String clean = text.strip();
        return clean.length() <= limit ? clean : clean.substring(0, limit);
    }
}
