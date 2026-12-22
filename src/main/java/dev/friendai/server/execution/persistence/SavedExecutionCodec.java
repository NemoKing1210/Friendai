package dev.friendai.server.execution.persistence;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.execution.queue.QueueLimits;
import dev.friendai.execution.queue.QueueSave;
import dev.friendai.server.execution.RetryCheckpoints;
import dev.friendai.task.TaskState;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Bounded codec for the single target-format execution document stored by a companion. */
public final class SavedExecutionCodec {
    public static final int MAX_SAVE_BYTES = 1_000_000;
    public static final int CHUNK_CHARS = 16_000;
    public static final int MAX_PARTS = 64;
    private static final int MAX_TASK_STATE_CHARS = 8_192;

    private SavedExecutionCodec() {}

    public static String encode(SavedExecution saved) {
        JsonObject root = new JsonObject();
        root.addProperty("version", SavedExecution.CURRENT_VERSION);
        root.add("queue", QueueSave.encode(saved.queue().queue(), saved.queue().activeJobIds()));
        if (saved.manualPause()) {
            root.addProperty("manualPause", true);
        }
        // Written whenever the stop holds: an idle companion that the owner just stopped has nothing else to save.
        if (saved.stoppedByOrder()) {
            root.addProperty("stoppedByOrder", true);
        }
        if (!saved.activations().isEmpty()) {
            JsonArray activations = new JsonArray();
            for (SavedExecution.Activation activation : saved.activations()) {
                JsonObject row = new JsonObject();
                row.addProperty("job", activation.jobId());
                row.addProperty("type", activation.state().type());
                row.addProperty("data", activation.state().data());
                if (activation.elapsedTicks() > 0) row.addProperty("activeElapsedTicks", activation.elapsedTicks());
                if (activation.timeoutSec() > 0) row.addProperty("activeTimeoutSec", activation.timeoutSec());
                activations.add(row);
            }
            root.add("activeActivations", activations);
        }
        if (!saved.retryProgress().isEmpty()) {
            JsonArray retries = new JsonArray();
            saved.retryProgress().forEach((jobId, entry) -> {
                JsonObject row = new JsonObject();
                row.addProperty("job", jobId);
                row.addProperty("args", entry.args());
                if (entry.state() != null) {
                    row.addProperty("type", entry.state().type());
                    row.addProperty("data", entry.state().data());
                }
                retries.add(row);
            });
            root.add("retries", retries);
        }
        String encoded = root.toString();
        if (encoded.getBytes(StandardCharsets.UTF_8).length > MAX_SAVE_BYTES)
            throw new IllegalStateException("execution save exceeds size limit");
        return encoded;
    }

    /**
     * Whether this is a well-formed document from a build newer than this one. Such a payload is not acted on — a
     * version this build does not understand may mean anything — but it is kept verbatim, so a downgrade that loads
     * the world and autosaves it does not erase the newer build's queue and checkpoints.
     */
    public static boolean isFuture(String encoded) {
        if (encoded == null
                || encoded.length() > MAX_SAVE_BYTES
                || encoded.getBytes(StandardCharsets.UTF_8).length > MAX_SAVE_BYTES) return false;
        try {
            JsonObject root = JsonParser.parseString(encoded).getAsJsonObject();
            if (!root.has("version") || !root.get("version").isJsonPrimitive()) return false;
            return root.get("version").getAsInt() > SavedExecution.CURRENT_VERSION;
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    public static Optional<SavedExecution> decode(String encoded, QueueLimits limits) {
        if (encoded == null
                || encoded.length() > MAX_SAVE_BYTES
                || encoded.getBytes(StandardCharsets.UTF_8).length > MAX_SAVE_BYTES) return Optional.empty();
        try {
            JsonObject root = JsonParser.parseString(encoded).getAsJsonObject();
            int version = root.get("version").getAsInt();
            // An older document predates the pause, the retry progress or the active clock, so it loads with defaults.
            if (version < SavedExecution.LEGACY_VERSION || version > SavedExecution.CURRENT_VERSION)
                return Optional.empty();
            var queue = QueueSave.decode(root.getAsJsonObject("queue"), limits);
            if (queue.isEmpty()) return Optional.empty();
            boolean manualPause =
                    root.has("manualPause") && root.get("manualPause").getAsBoolean();
            // An older document predates the stop, so it cannot claim the owner ended the work on purpose.
            boolean stoppedByOrder = version >= SavedExecution.STOP_VERSION
                    && root.has("stoppedByOrder")
                    && root.get("stoppedByOrder").getAsBoolean();
            List<SavedExecution.Activation> activations = readActivations(root);
            if (activations == null) return Optional.empty();
            Map<Long, RetryCheckpoints.Entry> retryProgress = readRetries(root);
            if (retryProgress == null) return Optional.empty();
            return Optional.of(new SavedExecution(
                    SavedExecution.CURRENT_VERSION,
                    queue.get(),
                    activations,
                    manualPause,
                    stoppedByOrder,
                    retryProgress));
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }

    /** The activations a save carries, or null when the document is malformed or asks to keep too many. */
    private static List<SavedExecution.Activation> readActivations(JsonObject root) {
        if (root.has("activeActivations")) {
            JsonArray rows = root.getAsJsonArray("activeActivations");
            if (rows == null || rows.size() > SavedExecution.MAX_ACTIVATIONS) return null;
            List<SavedExecution.Activation> activations = new ArrayList<>();
            for (var element : rows) {
                // One unreadable activation row is skipped, not turned into a whole-document loss: the other rows are
                // independent work and their recovery must not depend on a corrupt sibling.
                if (!(element instanceof JsonObject row)) continue;
                TaskState state = readState(row);
                if (state == null) continue;

                long jobId = row.has("job") ? Math.max(0, row.get("job").getAsLong()) : 0;
                Integer elapsed = readElapsed(row);
                Integer timeout = readTimeout(row);
                // A blank or unreadable state is one broken row and is skipped; an out-of-range budget is a hostile or
                // corrupt document, and the whole save is refused rather than partially trusted.
                if (elapsed == null || timeout == null) return null;
                activations.add(new SavedExecution.Activation(jobId, state, elapsed, timeout));
            }
            return activations;
        }
        // A document from before several activations travelled together: one task, one budget, one timeout.
        TaskState activeTask = null;
        if (root.has("activeTask")) {
            activeTask = readState(root.getAsJsonObject("activeTask"));
            if (activeTask == null) return null;
        }
        Integer elapsed = root.has("activeElapsedTicks") ? readElapsed(root) : 0;
        Integer timeout = root.has("activeTimeoutSec") ? readTimeout(root) : 0;
        if (elapsed == null || timeout == null) return null;
        return activeTask == null ? List.of() : List.of(new SavedExecution.Activation(0, activeTask, elapsed, timeout));
    }

    /** One checkpoint's type and data, or null when it is malformed or too large. */
    private static TaskState readState(JsonObject row) {
        if (!row.has("type") || !row.has("data")) return null;
        String type = row.get("type").getAsString();
        String data = row.get("data").getAsString();
        if (data.length() > MAX_TASK_STATE_CHARS) return null;
        try {
            return new TaskState(type, data);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static Integer readElapsed(JsonObject row) {
        if (!row.has("activeElapsedTicks")) return 0;
        int value = row.get("activeElapsedTicks").getAsInt();
        return value < 0 || value > SavedExecution.MAX_ACTIVE_ELAPSED_TICKS ? null : value;
    }

    private static Integer readTimeout(JsonObject row) {
        if (!row.has("activeTimeoutSec")) return 0;
        int value = row.get("activeTimeoutSec").getAsInt();
        return value < 0 || value > SavedExecution.MAX_ACTIVE_TIMEOUT_SEC ? null : value;
    }

    /** The saved retry progress, or null when the document carries more of it than a save may hold. */
    private static Map<Long, RetryCheckpoints.Entry> readRetries(JsonObject root) {
        if (!root.has("retries")) return Map.of();
        JsonArray rows = root.getAsJsonArray("retries");
        if (rows == null || rows.size() > RetryCheckpoints.MAX_ENTRIES) return null;
        Map<Long, RetryCheckpoints.Entry> progress = new LinkedHashMap<>();
        for (var element : rows) {
            // Each row is validated on its own: one malformed or oversized retry row is skipped, never allowed to
            // bubble to decode's outer catch and discard the whole execution document (queue, plans and checkpoints).
            try {
                if (!element.isJsonObject()) continue;
                JsonObject row = element.getAsJsonObject();
                if (!row.has("job") || !row.get("job").isJsonPrimitive()) continue;
                long jobId = row.get("job").getAsLong();
                if (jobId <= 0) continue;
                if (!row.has("args") || !row.get("args").isJsonPrimitive()) continue;
                String args = row.get("args").getAsString();
                if (args.length() > RetryCheckpoints.MAX_ARGS_CHARS) continue;
                TaskState state = null;
                if (row.has("type") && row.has("data")) {
                    if (!row.get("type").isJsonPrimitive() || !row.get("data").isJsonPrimitive()) continue;
                    String type = row.get("type").getAsString();
                    String data = row.get("data").getAsString();
                    if (data.length() > MAX_TASK_STATE_CHARS) continue;
                    state = new TaskState(type, data);
                }
                progress.put(jobId, new RetryCheckpoints.Entry(args, state));
            } catch (RuntimeException malformedRow) {
                // Skip this row only; the rest of the retries and the rest of the document still load.
            }
        }
        return progress;
    }

    public static List<String> split(String encoded) {
        if (encoded == null || encoded.getBytes(StandardCharsets.UTF_8).length > MAX_SAVE_BYTES)
            throw new IllegalArgumentException("execution save exceeds size limit");
        List<String> parts = new ArrayList<>();
        for (int at = 0; at < encoded.length(); ) {
            int end = Math.min(encoded.length(), at + CHUNK_CHARS);
            if (end < encoded.length()
                    && Character.isHighSurrogate(encoded.charAt(end - 1))
                    && Character.isLowSurrogate(encoded.charAt(end))) end--;
            parts.add(encoded.substring(at, end));
            at = end;
        }
        if (parts.size() > MAX_PARTS) throw new IllegalArgumentException("execution save has too many parts");
        return List.copyOf(parts);
    }

    public static Optional<String> join(List<String> parts) {
        if (parts == null || parts.isEmpty() || parts.size() > MAX_PARTS) return Optional.empty();
        long chars = 0;
        for (String part : parts) {
            if (part == null || part.length() > CHUNK_CHARS) return Optional.empty();
            chars += part.length();
            if (chars > MAX_SAVE_BYTES) return Optional.empty();
        }
        String encoded = String.join("", parts);
        return encoded.getBytes(StandardCharsets.UTF_8).length <= MAX_SAVE_BYTES
                ? Optional.of(encoded)
                : Optional.empty();
    }
}
