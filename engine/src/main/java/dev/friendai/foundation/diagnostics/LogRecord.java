package dev.friendai.foundation.diagnostics;

import java.util.Map;
import java.util.UUID;

/**
 * One structured fact in the durable log. Producers build a draft with {@code seq = 0}; the pipeline assigns the
 * sequence and fills a missing timestamp before any sink sees it.
 */
public record LogRecord(
        long seq,
        long timeMillis,
        LogLevel level,
        LogCategory category,
        LogKind kind,
        String event,
        UUID owner,
        UUID companion,
        String session,
        long turn,
        long plan,
        long job,
        long task,
        String toolCall,
        long cause,
        long durationMs,
        String message,
        Map<String, String> data,
        LogError error,
        String boot,
        String source) {
    /** The historical shape: a record without an attached durable file scope. */
    public LogRecord(
            long seq,
            long timeMillis,
            LogLevel level,
            LogCategory category,
            LogKind kind,
            String event,
            UUID owner,
            UUID companion,
            String session,
            long turn,
            long plan,
            long job,
            long task,
            String toolCall,
            long cause,
            long durationMs,
            String message,
            Map<String, String> data,
            LogError error) {
        this(
                seq,
                timeMillis,
                level,
                category,
                kind,
                event,
                owner,
                companion,
                session,
                turn,
                plan,
                job,
                task,
                toolCall,
                cause,
                durationMs,
                message,
                data,
                error,
                "",
                "");
    }

    public LogRecord {
        event = event == null ? "" : event;
        session = session == null ? "" : session;
        toolCall = toolCall == null ? "" : toolCall;
        message = message == null ? "" : message;
        data = data == null ? Map.of() : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(data));
        boot = boot == null ? "" : boot;
        source = source == null ? "" : source;
    }

    /** The same record carrying the decoded file's boot and source identity. */
    public LogRecord withScope(String boot, String source) {
        return new LogRecord(
                seq,
                timeMillis,
                level,
                category,
                kind,
                event,
                owner,
                companion,
                session,
                turn,
                plan,
                job,
                task,
                toolCall,
                cause,
                durationMs,
                message,
                data,
                error,
                boot == null || boot.isBlank() ? this.boot : boot,
                source == null || source.isBlank() ? this.source : source);
    }
}
