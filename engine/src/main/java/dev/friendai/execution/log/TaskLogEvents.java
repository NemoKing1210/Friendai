package dev.friendai.execution.log;

import dev.friendai.execution.TaskDisposition;
import dev.friendai.foundation.diagnostics.LogCategory;
import dev.friendai.foundation.diagnostics.LogContext;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.diagnostics.LogRecord;
import dev.friendai.task.TaskPhase;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Builds the durable task, plan and queue records without touching the world. */
public final class TaskLogEvents {
    private TaskLogEvents() {}

    private static LogRecord record(
            LogLevel level,
            LogCategory category,
            String event,
            UUID owner,
            UUID companion,
            String session,
            long task,
            long plan,
            long job,
            String tool,
            String message,
            Map<String, String> data) {
        return new LogRecord(
                0L,
                0L,
                level,
                category,
                LogKind.TASK,
                event,
                owner,
                companion,
                session,
                0L,
                plan,
                job,
                task,
                tool,
                0L,
                -1L,
                message,
                data,
                null);
    }

    /** A task activation start; its parent is the invocation captured in the context. */
    public static TaskLogEvent startEvent(LogContext context, String tool) {
        return startEvent(context, tool, Map.of());
    }

    /** A start that names where the activation came from: a model call, a command, autonomy or a restore. */
    public static TaskLogEvent startEvent(LogContext context, String tool, Map<String, String> facts) {
        requireTool(tool);
        return new TaskLogEvent(
                context, TaskLogEvent.Parent.INVOCATION, LogEvents.TASK_START, tool, "started", -1L, facts);
    }

    /** A graceful terminal; its parent is the execution start resolved by {@link TaskLogCorrelation}. */
    public static TaskLogEvent finishEvent(LogContext context, String tool, String status) {
        return finishEvent(context, tool, status, -1L, Map.of());
    }

    /** A terminal carrying the measured activation time and its counters. */
    public static TaskLogEvent finishEvent(
            LogContext context, String tool, String status, long durationMs, Map<String, String> facts) {
        requireTool(tool);
        return new TaskLogEvent(
                context,
                TaskLogEvent.Parent.EXECUTION,
                LogEvents.TASK_FINISH,
                tool,
                status == null ? "unknown" : status,
                durationMs,
                facts);
    }

    /** A bounded phase fact; a repeated PROGRESS is already throttled by the caller. */
    public static TaskLogEvent phaseEvent(
            LogContext context, String tool, TaskPhase phase, int percent, String reason, String detail) {
        return phaseEvent(context, tool, phase, percent, reason, detail, Map.of());
    }

    /** A phase fact with caller metadata; canonical lifecycle fields always win. */
    public static TaskLogEvent phaseEvent(
            LogContext context,
            String tool,
            TaskPhase phase,
            int percent,
            String reason,
            String detail,
            Map<String, String> extraFacts) {
        requireTool(tool);
        TaskPhase value = phase == null ? TaskPhase.PROGRESS : phase;
        Map<String, String> facts = new LinkedHashMap<>();
        if (extraFacts != null) facts.putAll(extraFacts);
        facts.remove("percent");
        facts.remove("reason");
        facts.remove("detail");
        facts.put("phase", value.name().toLowerCase(Locale.ROOT));
        if (percent >= 0) facts.put("percent", Integer.toString(percent));
        if (reason != null && !reason.isBlank()) facts.put("reason", reason);
        if (detail != null && !detail.isBlank()) facts.put("detail", detail);
        return new TaskLogEvent(
                context,
                TaskLogEvent.Parent.EXECUTION,
                value == TaskPhase.PROGRESS ? LogEvents.TASK_PROGRESS : LogEvents.TASK_PHASE,
                tool,
                value.name().toLowerCase(Locale.ROOT),
                -1L,
                facts);
    }

    /** One decision the owning task already made: selected step, strategy, recipe or station. */
    public static TaskLogEvent decisionEvent(
            LogContext context, String event, String tool, String reason, Map<String, String> facts) {
        requireTool(tool);
        Map<String, String> bounded = new LinkedHashMap<>();
        if (facts != null) bounded.putAll(facts);
        if (reason != null && !reason.isBlank()) bounded.put("reason", reason);
        return new TaskLogEvent(context, TaskLogEvent.Parent.EXECUTION, event, tool, "decided", -1L, bounded);
    }

    /** One bounded snapshot of the work state, captured before a stall stop clears it. */
    public static TaskLogEvent snapshotEvent(
            LogContext context, String tool, String reason, Map<String, String> facts) {
        requireTool(tool);
        Map<String, String> bounded = new LinkedHashMap<>();
        if (facts != null) bounded.putAll(facts);
        bounded.put("reason", reason == null ? "" : reason);
        return new TaskLogEvent(
                context, TaskLogEvent.Parent.EXECUTION, LogEvents.TASK_SNAPSHOT, tool, "snapshot", -1L, bounded);
    }

    /** A nested span opening; its parent is the enclosing span or the execution. */
    public static TaskLogEvent spanStart(
            LogContext context, String operation, String reason, Map<String, String> facts) {
        Map<String, String> bounded = new LinkedHashMap<>();
        if (facts != null) bounded.putAll(facts);
        bounded.put("operation", operation == null ? "" : operation);
        if (reason != null && !reason.isBlank()) bounded.put("reason", reason);
        return new TaskLogEvent(
                context,
                context.parentSpan() > 0L ? TaskLogEvent.Parent.SPAN : TaskLogEvent.Parent.EXECUTION,
                LogEvents.SPAN_START,
                operation,
                "started",
                -1L,
                bounded);
    }

    /** A nested span closing; it descends from its own start, which the resolver addresses by execution and span. */
    public static TaskLogEvent spanEnd(
            LogContext context, String operation, String status, String reason, Map<String, String> facts) {
        Map<String, String> bounded = new LinkedHashMap<>();
        if (facts != null) bounded.putAll(facts);
        bounded.put("operation", operation == null ? "" : operation);
        if (reason != null && !reason.isBlank()) bounded.put("reason", reason);
        return new TaskLogEvent(
                context,
                TaskLogEvent.Parent.SPAN,
                LogEvents.SPAN_END,
                operation,
                status == null ? "unknown" : status,
                -1L,
                bounded);
    }

    /**
     * The readable line for a diagnostic event: a task event names its tool, while a detached world-level event
     * names its scope instead of starting with a bare colon.
     */
    public static String message(TaskLogEvent event) {
        if (event == null) return "";
        String status = event.status() == null || event.status().isBlank() ? "unknown" : event.status();
        String label = event.tool().isBlank() ? "world" : event.tool();
        return label + ": " + status;
    }

    /** One observed server tick gap with no evidence for its cause, so its reason stays {@code unknown}. */
    public static TaskLogEvent clockGap(long gapMs) {
        return clockGap(LogContext.NONE, gapMs, Map.of());
    }

    /** Captures a gap under the interrupted activation without inferring why time passed. */
    public static TaskLogEvent clockGap(LogContext context, long gapMs, Map<String, String> facts) {
        return clockGap(context, gapMs, "unknown", facts);
    }

    /**
     * Captures a gap under the interrupted activation with the reason its observer could measure. A caller that has no
     * evidence passes {@code unknown}, which is the honest answer for a freeze or a wall-clock jump: the runner can
     * prove its own work covered the interval, or that the client's pause menu covered it, never that time it never saw
     * was idle.
     */
    public static TaskLogEvent clockGap(LogContext context, long gapMs, String reason, Map<String, String> facts) {
        LogContext identity = context == null ? LogContext.NONE : context;
        String cause = reason == null || reason.isBlank() ? "unknown" : reason;
        long gap = Math.max(0L, gapMs);
        Map<String, String> data = new LinkedHashMap<>();
        if (facts != null) data.putAll(facts);
        data.put("reason", cause);
        data.put("gapMs", Long.toString(gap));
        return new TaskLogEvent(
                identity,
                identity.execution() > 0 ? TaskLogEvent.Parent.EXECUTION : TaskLogEvent.Parent.INVOCATION,
                LogEvents.CLOCK_GAP,
                data.getOrDefault("tool", ""),
                cause,
                gap,
                data);
    }

    public static TaskLogEvent cancelEvent(LogContext context, String tool, String reason) {
        return cancelEvent(context, tool, reason, -1L);
    }

    /** A cancellation carrying the activation time already spent, so stop receipt → cancellation is measurable. */
    public static TaskLogEvent cancelEvent(LogContext context, String tool, String reason, long durationMs) {
        return cancelEvent(context, tool, reason, durationMs, Map.of());
    }

    /** A cancellation with bounded caller facts such as the partial work verified before stop. */
    public static TaskLogEvent cancelEvent(
            LogContext context, String tool, String reason, long durationMs, Map<String, String> extraFacts) {
        requireTool(tool);
        Map<String, String> facts = new LinkedHashMap<>();
        if (extraFacts != null) facts.putAll(extraFacts);
        facts.put("disposition", "cancelled");
        facts.put("reason", reason == null ? "" : reason);
        return new TaskLogEvent(
                context, TaskLogEvent.Parent.EXECUTION, LogEvents.TASK_CANCEL, tool, "cancelled", durationMs, facts);
    }

    /** A queued job cancelled before activation, linked to the invocation stamped on that job when available. */
    public static TaskLogEvent queuedCancelEvent(LogContext context, String tool, String reason) {
        requireTool(tool);
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("disposition", "CANCELLED");
        facts.put("phase", "queued");
        facts.put("reason", reason == null ? "" : reason);
        return new TaskLogEvent(
                context, TaskLogEvent.Parent.INVOCATION, LogEvents.TASK_CANCEL, tool, "cancelled", -1L, facts);
    }

    public static TaskLogEvent holdEvent(LogContext context, String tool) {
        requireTool(tool);
        return new TaskLogEvent(
                context, TaskLogEvent.Parent.EXECUTION, LogEvents.TASK_HOLD, tool, "held", -1L, Map.of());
    }

    public static TaskLogEvent resumeEvent(LogContext context, String tool) {
        requireTool(tool);
        return new TaskLogEvent(
                context, TaskLogEvent.Parent.EXECUTION, LogEvents.TASK_RESUME, tool, "resumed", -1L, Map.of());
    }

    public static LogRecord start(
            UUID owner, UUID companion, String session, long task, long plan, long job, String tool) {
        requireTool(tool);
        return record(
                LogLevel.INFO,
                LogCategory.TASK,
                LogEvents.TASK_START,
                owner,
                companion,
                session,
                task,
                plan,
                job,
                tool,
                "task " + task + " started: " + tool,
                Map.of("tool", tool));
    }

    public static LogRecord progress(UUID owner, UUID companion, String session, long task, String text) {
        return record(
                LogLevel.DEBUG,
                LogCategory.TASK,
                LogEvents.TASK_PROGRESS,
                owner,
                companion,
                session,
                task,
                0L,
                0L,
                "",
                text == null ? "" : text,
                Map.of());
    }

    public static LogRecord finish(
            UUID owner,
            UUID companion,
            String session,
            long task,
            long plan,
            long job,
            String tool,
            boolean success,
            String summary) {
        requireTool(tool);
        return record(
                success ? LogLevel.INFO : LogLevel.ERROR,
                LogCategory.TASK,
                LogEvents.TASK_FINISH,
                owner,
                companion,
                session,
                task,
                plan,
                job,
                tool,
                tool + ": " + (success ? "SUCCESS" : "FAILURE") + " " + (summary == null ? "" : summary),
                Map.of("status", success ? "success" : "failure"));
    }

    public static LogRecord cancel(UUID owner, UUID companion, String session, long task, String tool, String reason) {
        requireTool(tool);
        return record(
                LogLevel.WARN,
                LogCategory.TASK,
                LogEvents.TASK_CANCEL,
                owner,
                companion,
                session,
                task,
                0L,
                0L,
                tool,
                tool + " cancelled: " + (reason == null ? "" : reason),
                Map.of());
    }

    public static LogRecord queueBlock(
            UUID owner,
            UUID companion,
            String session,
            long plan,
            long job,
            String tool,
            String reason,
            int remaining) {
        requireTool(tool);
        return record(
                LogLevel.WARN,
                LogCategory.QUEUE,
                LogEvents.QUEUE_BLOCK,
                owner,
                companion,
                session,
                0L,
                plan,
                job,
                tool,
                "blocked " + tool + ": " + (reason == null ? "" : reason),
                Map.of("remaining", Integer.toString(remaining)));
    }

    private static LogContext scoped(LogContext base, long plan, long job) {
        LogContext value = base == null ? LogContext.NONE : base;
        return new LogContext(value.trace(), value.turn(), plan, job, 0L, 0L, 0L, 0L, value.toolCall(), value.cause());
    }

    private static TaskLogEvent queueLifecycle(
            LogContext base, String event, long plan, long job, String tool, String status, Map<String, String> facts) {
        if (tool == null || tool.isBlank()) throw new IllegalArgumentException("tool name is required");
        Map<String, String> bounded = new LinkedHashMap<>();
        if (facts != null) bounded.putAll(facts);
        bounded.put("plan", Long.toString(Math.max(0L, plan)));
        bounded.put("job", Long.toString(Math.max(0L, job)));
        return new TaskLogEvent(
                scoped(base, Math.max(0L, plan), Math.max(0L, job)),
                TaskLogEvent.Parent.INVOCATION,
                event,
                tool,
                status,
                -1L,
                bounded);
    }

    /** A job admitted to a queue, with its plan and local job identity. */
    public static TaskLogEvent queueAdd(LogContext base, long plan, long job, String tool, String reason) {
        Map<String, String> facts = new LinkedHashMap<>();
        if (reason != null && !reason.isBlank()) facts.put("reason", reason);
        return queueLifecycle(base, LogEvents.QUEUE_ADD, plan, job, tool, "queued", facts);
    }

    /** A queued job beginning its activation. */
    public static TaskLogEvent queueActivate(LogContext base, long plan, long job, String tool, String reason) {
        Map<String, String> facts = new LinkedHashMap<>();
        if (reason != null && !reason.isBlank()) facts.put("reason", reason);
        return queueLifecycle(base, LogEvents.QUEUE_ACTIVATE, plan, job, tool, "activated", facts);
    }

    /** A plan admitted with a bounded step count. */
    public static TaskLogEvent planStart(LogContext base, long plan, String tool, int steps, String reason) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("steps", Integer.toString(Math.max(0, steps)));
        if (reason != null && !reason.isBlank()) facts.put("reason", reason);
        return new TaskLogEvent(
                scoped(base, plan, 0L),
                TaskLogEvent.Parent.INVOCATION,
                LogEvents.PLAN_START,
                tool == null ? "" : tool,
                "queued",
                -1L,
                facts);
    }

    /** One plan step activation with its local job identity. */
    public static TaskLogEvent planStep(LogContext base, long plan, long job, String tool, int step) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("step", Integer.toString(Math.max(0, step)));
        return queueLifecycle(base, LogEvents.PLAN_STEP, plan, job, tool, "step", facts);
    }

    public static LogRecord planFinish(
            UUID owner,
            UUID companion,
            String session,
            long plan,
            String tool,
            TaskDisposition disposition,
            String summary) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put(
                "disposition",
                disposition == null ? "unknown" : disposition.name().toLowerCase(java.util.Locale.ROOT));
        facts.put("summary", summary == null ? "" : summary);
        return record(
                disposition == TaskDisposition.SUCCESS ? LogLevel.INFO : LogLevel.WARN,
                LogCategory.QUEUE,
                LogEvents.PLAN_FINISH,
                owner,
                companion,
                session,
                0L,
                plan,
                0L,
                tool == null ? "" : tool,
                "plan #" + plan + " finished: " + (disposition == null ? "unknown" : disposition),
                facts);
    }

    public static LogRecord restore(UUID owner, UUID companion, String session, String message) {
        return record(
                LogLevel.INFO,
                LogCategory.TASK,
                LogEvents.TASK_RESTORE,
                owner,
                companion,
                session,
                0L,
                0L,
                0L,
                "",
                message == null ? "" : message,
                Map.of());
    }

    public static LogRecord reject(UUID owner, UUID companion, String session, String message) {
        return record(
                LogLevel.WARN,
                LogCategory.TASK,
                LogEvents.TASK_REJECT,
                owner,
                companion,
                session,
                0L,
                0L,
                0L,
                "",
                message == null ? "" : message,
                Map.of());
    }

    private static void requireTool(String tool) {
        if (tool == null || tool.isBlank()) throw new IllegalArgumentException("tool name is required");
    }
}
