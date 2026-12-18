package dev.friendai.agent.recover;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Groups repeated typed failures that leave the same obstacle and no verified progress into one bounded incident.
 * Only a failure observation feeds it; a legal wait, a paused run or a verified change is not a broken loop and resets
 * or bypasses the episode. The detector derives a stable signature from the failure kind and normalized detail, so
 * alternating aliases of one source stay one episode instead of flooding the log.
 */
public final class RepeatedBlockerDetector {
    public static final int DEFAULT_MIN_ATTEMPTS = 3;
    public static final long DEFAULT_MIN_ELAPSED_MILLIS = 120_000L;
    private static final long MAX_EPISODE_MILLIS = 3_600_000L;

    public enum Evidence {
        /** A verified world/inventory change was measured. */
        CHANGED,
        /** The same target remained with measured and unchanged relevant facts. */
        UNCHANGED,
        /** The caller could not establish whether anything changed. */
        UNKNOWN
    }

    public record Attempt(
            String tool,
            FailureKind kind,
            String detail,
            Evidence evidence,
            boolean waiting,
            boolean paused,
            long workTicks,
            long nowMillis) {
        public Attempt {
            tool = tool == null ? "" : tool;
            kind = kind == null ? FailureKind.UNKNOWN : kind;
            detail = detail == null ? "" : detail;
            evidence = evidence == null ? Evidence.UNKNOWN : evidence;
            workTicks = Math.max(0L, workTicks);
        }
    }

    public record Incident(
            String signature,
            String tool,
            FailureKind kind,
            int attempts,
            long elapsedMillis,
            long workTicks,
            Evidence evidence,
            String lastDetail) {
        public Map<String, String> facts() {
            Map<String, String> facts = new LinkedHashMap<>();
            facts.put("signature", signature);
            facts.put("tool", tool);
            facts.put("kind", kind.name());
            facts.put("attempts", Integer.toString(attempts));
            facts.put("elapsedMs", Long.toString(elapsedMillis));
            facts.put("workTicks", Long.toString(workTicks));
            facts.put("evidence", evidence.name().toLowerCase(java.util.Locale.ROOT));
            facts.put("lastDetail", lastDetail);
            facts.put("disposition", "diagnostic_only");
            return facts;
        }
    }

    private final int minAttempts;
    private final long minElapsedMillis;
    private String signature = "";
    private String tool = "";
    private FailureKind kind = FailureKind.UNKNOWN;
    private String lastDetail = "";
    private int attempts;
    private long firstMillis;
    private long workTicks;
    private Evidence evidence = Evidence.UNKNOWN;
    private long lastEmittedAt = Long.MIN_VALUE;

    public RepeatedBlockerDetector() {
        this(DEFAULT_MIN_ATTEMPTS, DEFAULT_MIN_ELAPSED_MILLIS);
    }

    public RepeatedBlockerDetector(int minAttempts, long minElapsedMillis) {
        this.minAttempts = Math.max(2, minAttempts);
        this.minElapsedMillis = Math.max(0L, minElapsedMillis);
    }

    /** Stable signature for one typed failure; numbers become placeholders and whitespace is collapsed. */
    public static String signature(String tool, FailureKind kind, String detail) {
        String normalized = detail == null
                ? ""
                : detail.toLowerCase(java.util.Locale.ROOT)
                        .replaceAll("\\d+", "#")
                        .replaceAll("\\s+", " ")
                        .strip();
        return (tool == null ? "" : tool.strip()) + "|" + (kind == null ? FailureKind.UNKNOWN : kind).name() + "|"
                + normalized;
    }

    /**
     * Observes one failed attempt. Returns an incident once when the repetition crosses the configured threshold,
     * and not again for the same episode until progress, a terminal change or a scope reset clears it.
     */
    public synchronized Optional<Incident> observe(Attempt attempt) {
        if (attempt == null || attempt.waiting() || attempt.paused()) return Optional.empty();
        if (attempt.evidence() == Evidence.CHANGED) {
            reset();
            return Optional.empty();
        }
        String next = signature(attempt.tool(), attempt.kind(), attempt.detail());
        if (!next.equals(signature) || attempt.nowMillis() - firstMillis > MAX_EPISODE_MILLIS) {
            signature = next;
            tool = attempt.tool();
            kind = attempt.kind();
            firstMillis = attempt.nowMillis();
            attempts = 0;
            workTicks = 0L;
            evidence = attempt.evidence();
            lastEmittedAt = Long.MIN_VALUE;
        }
        attempts++;
        workTicks += attempt.workTicks();
        lastDetail = attempt.detail();
        if (attempt.evidence() == Evidence.UNCHANGED) evidence = Evidence.UNCHANGED;
        else if (evidence == Evidence.UNKNOWN) evidence = attempt.evidence();
        long elapsed = Math.max(0L, attempt.nowMillis() - firstMillis);
        if (attempts < minAttempts && elapsed < minElapsedMillis) return Optional.empty();
        if (lastEmittedAt == firstMillis) return Optional.empty();
        lastEmittedAt = firstMillis;
        return Optional.of(new Incident(signature, tool, kind, attempts, elapsed, workTicks, evidence, lastDetail));
    }

    /** Verified progress, a terminal owner action or a scope change starts a fresh episode. */
    public synchronized void reset() {
        signature = "";
        tool = "";
        kind = FailureKind.UNKNOWN;
        lastDetail = "";
        attempts = 0;
        firstMillis = 0L;
        workTicks = 0L;
        evidence = Evidence.UNKNOWN;
        lastEmittedAt = Long.MIN_VALUE;
    }
}
