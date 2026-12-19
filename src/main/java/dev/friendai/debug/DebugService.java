package dev.friendai.debug;

import dev.friendai.execution.history.TaskHistory;
import dev.friendai.execution.log.TaskLogCorrelation;
import dev.friendai.execution.log.TaskLogEvent;
import dev.friendai.execution.log.TaskLogEvents;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.diagnostics.DebugLog;
import dev.friendai.foundation.diagnostics.LogCategory;
import dev.friendai.foundation.diagnostics.LogEventData;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.diagnostics.LogPipeline;
import dev.friendai.foundation.diagnostics.LogRecord;
import dev.friendai.foundation.diagnostics.LogSettings;
import dev.friendai.foundation.diagnostics.LogSink;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/** Per-owner debug state: the brain log, task history and menu subscriptions, plus the record pipeline. */
public final class DebugService implements LogSink {
    public static final int LOG_CAPACITY = 500;
    public static final int LOG_TEXT_CHARS = 2000;
    public static final int HISTORY_CAPACITY = 20;

    private final UnaryOperator<String> redactor;
    private final LongSupplier clock;
    private final LogPipeline pipeline;
    private final Map<UUID, DebugLog> logs = new HashMap<>();
    private final Map<UUID, TaskHistory> histories = new HashMap<>();
    private final Map<CompanionId, TaskHistory> companionHistories = new HashMap<>();
    private final Map<UUID, Long> subscribers = new HashMap<>();
    private final Set<UUID> movementViewers = new HashSet<>();
    private final Set<UUID> actionViewers = new HashSet<>();
    public static final int CORRELATION_CAPACITY = 64;

    private record CorrelationScope(UUID owner, UUID companion, String session) {}

    private final Map<CorrelationScope, TaskLogCorrelation> correlations = new LinkedHashMap<>();

    public DebugService(UnaryOperator<String> redactor, LongSupplier clock) {
        this(redactor, clock, () -> LogSettings.off(), null);
    }

    public DebugService(
            UnaryOperator<String> redactor, LongSupplier clock, Supplier<LogSettings> settings, LogSink fileSink) {
        this.redactor = redactor;
        this.clock = clock;
        this.pipeline = new LogPipeline(
                this,
                settings == null ? () -> LogSettings.off() : settings,
                redactor,
                fileSink == null ? new LogSink[0] : new LogSink[] {fileSink});
    }

    /** The one producer entry point: the ring always, files per the current settings. */
    public LogPipeline pipeline() {
        return pipeline;
    }

    public void update(LogSettings settings) {
        pipeline.update(settings);
    }

    /** Keeps the menu buffer to records that have a dialogue role and an owner. */
    @Override
    public void accept(LogRecord record) {
        if (record == null || record.owner() == null || record.kind() == null) return;
        logOf(record.owner()).add(record);
    }

    public synchronized DebugLog logOf(UUID owner) {
        return logs.computeIfAbsent(owner, o -> new DebugLog(LOG_CAPACITY, LOG_TEXT_CHARS, redactor, clock));
    }

    public UnaryOperator<String> redactor() {
        return redactor;
    }

    /**
     * The bounded parent resolver for one companion session's deferred lifecycle facts. It is transient bookkeeping,
     * not an event store: local execution and span numbers belong to one companion session, so sibling bodies can
     * reuse the same numbers without one body's terminal record erasing another's active parent.
     */
    public synchronized TaskLogCorrelation correlation(UUID owner, UUID companion, String session) {
        CorrelationScope scope = new CorrelationScope(owner, companion, session == null ? "" : session);
        TaskLogCorrelation existing = correlations.get(scope);
        if (existing != null) {
            return existing;
        }
        while (correlations.size() >= CORRELATION_CAPACITY) {
            var oldest = correlations.keySet().iterator();
            if (!oldest.hasNext()) break;
            oldest.next();
            oldest.remove();
        }
        TaskLogCorrelation created = new TaskLogCorrelation();
        correlations.put(scope, created);
        return created;
    }

    /** Drops one companion session's resolver when its body or brain goes away; siblings keep theirs. */
    public synchronized void clearCorrelation(UUID owner, UUID companion, String session) {
        correlations.remove(new CorrelationScope(owner, companion, session == null ? "" : session));
    }

    /** Emits one task lifecycle diagnostic with its cause resolved inside the originating companion session. */
    public long emitTaskDiagnostic(UUID owner, UUID companion, String session, TaskLogEvent event) {
        return emitTaskDiagnostic(owner, companion, session, "", event);
    }

    /** Emits one task lifecycle diagnostic carrying the bounded stable companion identity when known. */
    public long emitTaskDiagnostic(UUID owner, UUID companion, String session, String companionId, TaskLogEvent event) {
        if (event == null) return 0L;
        TaskLogCorrelation correlation;
        long seq;
        synchronized (this) {
            correlation = correlation(owner, companion, session);
        }
        long parent = correlation.parentSeq(event);
        Map<String, String> data = new java.util.LinkedHashMap<>(LogEventData.build(event.context(), event.facts()));
        long cause = parent;
        if (parent < 0L) {
            cause = 0L;
            data.put("unresolved", event.parent().name().toLowerCase(java.util.Locale.ROOT));
        }
        String status = event.status() == null ? "" : event.status().strip().toLowerCase(java.util.Locale.ROOT);
        if (LogEvents.TASK_FINISH.equals(event.event()) && !status.isEmpty()) {
            data.putIfAbsent("disposition", status);
        }
        if (companionId != null && !companionId.isBlank()) {
            data.putIfAbsent("companionId", companionId);
        }
        LogLevel level =
                LogEvents.TASK_FINISH.equals(event.event()) && ("failed".equals(status) || "timed_out".equals(status))
                        ? LogLevel.ERROR
                        : LogLevel.INFO;
        seq = pipeline.emit(new LogRecord(
                0L,
                0L,
                level,
                LogCategory.TASK,
                LogKind.TASK,
                event.event(),
                owner,
                companion,
                session == null ? "" : session,
                event.context().turn(),
                event.context().plan(),
                event.context().job(),
                event.context().task(),
                event.tool(),
                cause,
                event.durationMs(),
                TaskLogEvents.message(event),
                data,
                null));
        if (event.starts()) {
            correlation.recordStart(event, seq);
        } else if (event.terminal()) {
            correlation.recordTerminal(event);
        }
        return seq;
    }

    synchronized int correlationCount() {
        return correlations.size();
    }

    public synchronized TaskHistory historyOf(UUID owner) {
        return histories.computeIfAbsent(owner, o -> new TaskHistory(HISTORY_CAPACITY));
    }

    /**
     * One companion's own task history, so the menu's Tasks tab describes the body its tab shows rather than every
     * sibling's work mixed together. A caller that names no body keeps reading the owner-wide {@link #historyOf}.
     */
    public synchronized TaskHistory historyOf(CompanionId companion) {
        return companionHistories.computeIfAbsent(companion, c -> new TaskHistory(HISTORY_CAPACITY));
    }

    public synchronized void subscribe(UUID owner) {
        subscribers.put(owner, 0L);
    }

    public synchronized void unsubscribe(UUID owner) {
        subscribers.remove(owner);
    }

    public synchronized Set<UUID> subscribers() {
        return new HashSet<>(subscribers.keySet());
    }

    /** Cheap empty check so idle servers do not copy the subscriber set every tick. */
    public synchronized boolean hasSubscribers() {
        return !subscribers.isEmpty();
    }

    /** Drops one owner's in-memory debug state when the owner leaves; their next join starts fresh. */
    public synchronized void forget(UUID owner) {
        if (owner == null) return;
        logs.remove(owner);
        histories.remove(owner);
    }

    /** Drops one companion's task history when its identity is removed. */
    public synchronized void forgetCompanion(CompanionId companion) {
        if (companion != null) companionHistories.remove(companion);
    }

    /** Turns the movement overlay on or off for a player. */
    public synchronized void setMovementDebug(UUID owner, boolean on) {
        if (on) {
            movementViewers.add(owner);
        } else {
            movementViewers.remove(owner);
        }
    }

    public synchronized boolean movementDebug(UUID owner) {
        return movementViewers.contains(owner);
    }

    public synchronized Set<UUID> movementViewers() {
        return new HashSet<>(movementViewers);
    }

    public synchronized boolean hasMovementViewers() {
        return !movementViewers.isEmpty();
    }

    /** Turns the action overlay on or off for a player. */
    public synchronized void setActionDebug(UUID owner, boolean on) {
        if (on) {
            actionViewers.add(owner);
        } else {
            actionViewers.remove(owner);
        }
    }

    public synchronized boolean actionDebug(UUID owner) {
        return actionViewers.contains(owner);
    }

    public synchronized Set<UUID> actionViewers() {
        return new HashSet<>(actionViewers);
    }

    public synchronized boolean hasActionViewers() {
        return !actionViewers.isEmpty();
    }

    public synchronized long lastSent(UUID owner) {
        return subscribers.getOrDefault(owner, 0L);
    }

    public synchronized void markSent(UUID owner, long logId) {
        if (subscribers.containsKey(owner)) {
            subscribers.put(owner, logId);
        }
    }
}
