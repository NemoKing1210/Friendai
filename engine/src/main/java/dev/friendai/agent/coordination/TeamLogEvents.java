package dev.friendai.agent.coordination;

import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.diagnostics.LogCategory;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.diagnostics.LogRecord;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Typed, bounded team lifecycle records. The server emits them at authoritative transitions; each carries the stable
 * team token, full assignment identity and only counts or short reason keys, never a teammate's private dialogue or a
 * whole queue. A refused offer or spoken acknowledgement is a distinct phase from an admitted job and a verified
 * receipt, so a report cannot credit a promise as work.
 */
public final class TeamLogEvents {
    private TeamLogEvents() {}

    public static LogRecord objective(
            UUID owner,
            UUID speaker,
            String session,
            String team,
            String kind,
            String workload,
            int targets,
            int workers) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("team", text(team));
        facts.put("kind", text(kind));
        facts.put("phase", "admitted");
        facts.put("workload", text(workload));
        facts.put("targets", Integer.toString(Math.max(0, targets)));
        facts.put("workers", Integer.toString(Math.max(0, workers)));
        return record(
                LogEvents.TEAM_OBJECTIVE,
                LogLevel.INFO,
                owner,
                speaker,
                session,
                team,
                null,
                0L,
                "team objective admitted: " + text(workload) + ", " + targets + " targets, " + workers + " workers",
                facts);
    }

    public static LogRecord assignment(
            UUID owner,
            UUID worker,
            String session,
            String team,
            String phase,
            UUID assignmentId,
            CompanionId workerId,
            long job,
            String target,
            String reason,
            int requested,
            int remaining) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("team", text(team));
        facts.put("phase", text(phase));
        if (assignmentId != null) facts.put("assignment", assignmentId.toString());
        if (workerId != null) facts.put("worker", workerId.toString());
        if (job > 0L) facts.put("job", Long.toString(job));
        if (target != null && !target.isBlank()) facts.put("target", target);
        if (reason != null && !reason.isBlank()) facts.put("reason", reason);
        if (requested > 0) facts.put("requested", Integer.toString(requested));
        if (remaining > 0) facts.put("remaining", Integer.toString(remaining));
        return record(
                LogEvents.TEAM_ASSIGNMENT,
                "refused".equals(phase) ? LogLevel.WARN : LogLevel.INFO,
                owner,
                worker,
                session,
                team,
                assignmentId,
                job,
                "team assignment " + text(phase) + (reason == null || reason.isBlank() ? "" : ": " + reason),
                facts);
    }

    public static LogRecord outcome(
            UUID owner,
            UUID worker,
            String session,
            String team,
            UUID assignmentId,
            CompanionId workerId,
            long job,
            String disposition,
            int requested,
            int verified,
            int remaining,
            boolean blocked) {
        return outcome(
                owner,
                worker,
                session,
                team,
                assignmentId,
                workerId,
                job,
                disposition,
                requested,
                verified,
                remaining,
                blocked,
                "");
    }

    /** One measured line's outcome, naming its item so a multi-line job does not read as repeated records. */
    public static LogRecord outcome(
            UUID owner,
            UUID worker,
            String session,
            String team,
            UUID assignmentId,
            CompanionId workerId,
            long job,
            String disposition,
            int requested,
            int verified,
            int remaining,
            boolean blocked,
            String item) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("team", text(team));
        if (assignmentId != null) facts.put("assignment", assignmentId.toString());
        if (workerId != null) facts.put("worker", workerId.toString());
        if (job > 0L) facts.put("job", Long.toString(job));
        facts.put("phase", "terminal");
        facts.put("disposition", text(disposition));
        facts.put("requested", Integer.toString(Math.max(0, requested)));
        facts.put("verified", Integer.toString(Math.max(0, verified)));
        facts.put("remaining", Integer.toString(Math.max(0, remaining)));
        facts.put("blocked", Boolean.toString(blocked));
        String measured = text(item).strip();
        if (!measured.isEmpty()) facts.put("item", measured);
        int safeRequested = Math.max(0, requested);
        int safeVerified = Math.max(0, verified);
        String progress = safeRequested > 0
                ? safeVerified + "/" + safeRequested + " verified"
                : safeVerified > 0 ? safeVerified + " verified" : "";
        return record(
                LogEvents.TEAM_OUTCOME,
                blocked ? LogLevel.WARN : LogLevel.INFO,
                owner,
                worker,
                session,
                team,
                assignmentId,
                job,
                "team outcome: " + text(disposition) + (progress.isEmpty() ? "" : ", " + progress)
                        + (blocked ? ", blocked" : "") + (measured.isEmpty() ? "" : " for " + measured),
                facts);
    }

    public static LogRecord handoff(
            UUID owner,
            UUID source,
            UUID target,
            String session,
            String team,
            String phase,
            String item,
            int count,
            String reason) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("team", text(team));
        facts.put("phase", text(phase));
        if (source != null) facts.put("from", source.toString());
        if (target != null) facts.put("to", target.toString());
        facts.put("item", text(item));
        facts.put("count", Integer.toString(Math.max(0, count)));
        if (reason != null && !reason.isBlank()) facts.put("reason", reason);
        return record(
                LogEvents.TEAM_HANDOFF,
                LogLevel.INFO,
                owner,
                source,
                session,
                team,
                null,
                0L,
                "team handoff " + text(phase) + ": " + count + " " + text(item),
                facts);
    }

    public static LogRecord dependency(
            UUID owner, UUID worker, String session, String team, UUID assignmentId, String waitingFor, String reason) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("team", text(team));
        if (assignmentId != null) facts.put("assignment", assignmentId.toString());
        facts.put("waitingFor", text(waitingFor));
        facts.put("phase", "waiting");
        if (reason != null && !reason.isBlank()) facts.put("reason", reason);
        return record(
                LogEvents.TEAM_DEPENDENCY,
                LogLevel.INFO,
                owner,
                worker,
                session,
                team,
                assignmentId,
                0L,
                "team dependency waiting: " + text(waitingFor),
                facts);
    }

    private static LogRecord record(
            String event,
            LogLevel level,
            UUID owner,
            UUID companion,
            String session,
            String team,
            UUID assignmentId,
            long job,
            String message,
            Map<String, String> facts) {
        return new LogRecord(
                0L,
                0L,
                level,
                LogCategory.TASK,
                LogKind.TASK,
                event,
                owner,
                companion,
                session == null ? "" : session,
                0L,
                0L,
                job,
                0L,
                "",
                0L,
                -1L,
                message,
                facts,
                null);
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }
}
