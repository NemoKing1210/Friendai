package dev.friendai.foundation.diagnostics;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Bounded, allocation-free-per-stage timing for the synchronous Friendai server pipeline. It records only measured
 * monotonic durations around named stages, keeps a fixed histogram per stage so snapshots report count, total,
 * maximum and an approximate p95 without sorting or growing a sample list, and never claims that the sum is the whole
 * server tick: asynchronous provider waits and world pauses are outside these stages.
 */
public final class TickStageTimer {
    /** Exponentially spaced buckets from 1 microsecond to roughly an hour; zero is its own first bucket. */
    private static final int BUCKETS = 48;

    private static final long FIRST_BUCKET_NANOS = 1_000L;

    private final LongSupplier nanoClock;
    private final Map<String, Stats> stages = new LinkedHashMap<>();
    private int tickCount;
    private long windowStartedNanos;
    private long windowWorstStageNanos;
    private String windowWorstStage = "";
    private long windowWorstWindowNanos;

    public TickStageTimer() {
        this(System::nanoTime);
    }

    public TickStageTimer(LongSupplier nanoClock) {
        this.nanoClock = nanoClock == null ? System::nanoTime : nanoClock;
        this.windowStartedNanos = this.nanoClock.getAsLong();
        this.windowWorstWindowNanos = 0L;
    }

    private static final class Stats {
        long samples;
        long totalNanos;
        long maxNanos;
        final long[] buckets = new long[BUCKETS];

        void add(long nanos) {
            long value = Math.max(0L, nanos);
            samples++;
            totalNanos = saturatingAdd(totalNanos, value);
            if (value > maxNanos) maxNanos = value;
            buckets[bucket(value)]++;
        }

        void add(Stats other) {
            samples += other.samples;
            totalNanos = saturatingAdd(totalNanos, other.totalNanos);
            if (other.maxNanos > maxNanos) maxNanos = other.maxNanos;
            for (int i = 0; i < BUCKETS; i++) buckets[i] += other.buckets[i];
        }

        void reset() {
            samples = 0L;
            totalNanos = 0L;
            maxNanos = 0L;
            java.util.Arrays.fill(buckets, 0L);
        }

        long percentile(int percent) {
            if (samples <= 0L) return 0L;
            long target = (samples * percent + 99L) / 100L;
            long seen = 0L;
            for (int i = 0; i < BUCKETS; i++) {
                seen += buckets[i];
                if (seen >= target) return Math.min(bucketUpperBoundNanos(i), maxNanos);
            }
            return maxNanos;
        }

        long percentile50() {
            return percentile(50);
        }

        long percentile95() {
            return percentile(95);
        }
    }

    /** One snapshot row: measured durations are monotonic nanoseconds of synchronous work in that stage. */
    public record Stage(String name, long samples, long totalNanos, long maxNanos, long p50Nanos, long p95Nanos) {
        public long averageNanos() {
            return samples <= 0L ? 0L : totalNanos / samples;
        }
    }

    /** Snapshot of one bounded window; {@code worstStageNanos} names the slowest single stage observation. */
    public record Window(
            int ticks,
            long windowNanos,
            long worstTickNanos,
            String worstStage,
            long worstStageNanos,
            List<Stage> stages) {
        public Window {
            stages = stages == null ? List.of() : List.copyOf(stages);
            worstStage = worstStage == null ? "" : worstStage;
        }
    }

    /** Starts a stage observation; pass the returned value to {@link #end(String, long)}. */
    public long begin() {
        return nanoClock.getAsLong();
    }

    /** Records the elapsed time of one synchronous stage; negative elapsed values are clamped to zero. */
    public void record(String stage, long elapsedNanos) {
        if (stage == null || stage.isBlank()) return;
        long elapsed = Math.max(0L, elapsedNanos);
        Stats stats = stages.get(stage);
        if (stats == null) {
            if (stages.size() >= 24) return;
            stats = new Stats();
            stages.put(stage, stats);
        }
        stats.add(elapsed);
        if (elapsed > windowWorstStageNanos) {
            windowWorstStageNanos = elapsed;
            windowWorstStage = stage;
        }
    }

    /** Ends one stage observation started by {@link #begin()}. */
    public void end(String stage, long startedNanos) {
        record(stage, nanoClock.getAsLong() - startedNanos);
    }

    /** Ends the measured pipeline portion of one server tick. */
    public void tick(long tickStartedNanos) {
        long now = nanoClock.getAsLong();
        tickCount++;
        long total = Math.max(0L, now - tickStartedNanos);
        if (total > windowWorstWindowNanos) windowWorstWindowNanos = total;
    }

    /** Immutable bounded view of the current window; does not reset the counters. */
    public Window snapshot() {
        List<Stage> rows = new ArrayList<>(stages.size());
        for (Map.Entry<String, Stats> entry : stages.entrySet()) {
            Stats stats = entry.getValue();
            rows.add(new Stage(
                    entry.getKey(),
                    stats.samples,
                    stats.totalNanos,
                    stats.maxNanos,
                    stats.percentile50(),
                    stats.percentile95()));
        }
        long now = nanoClock.getAsLong();
        return new Window(
                tickCount,
                Math.max(0L, now - windowStartedNanos),
                windowWorstWindowNanos,
                windowWorstStage,
                windowWorstStageNanos,
                rows);
    }

    /** Returns the snapshot and starts a fresh bounded window. */
    public Window drain() {
        Window result = snapshot();
        reset();
        return result;
    }

    /** Starts a fresh window and clears every stage histogram. */
    public void reset() {
        for (Stats stats : stages.values()) stats.reset();
        tickCount = 0;
        windowStartedNanos = nanoClock.getAsLong();
        windowWorstStageNanos = 0L;
        windowWorstStage = "";
        windowWorstWindowNanos = 0L;
    }

    /** Stable one-line summary bounded by the fixed stage set, for the structured server stream. */
    public Map<String, String> facts(Window window) {
        Map<String, String> data = new LinkedHashMap<>();
        if (window == null) return data;
        data.put("ticks", Integer.toString(window.ticks()));
        data.put("windowMs", Long.toString(window.windowNanos() / 1_000_000L));
        data.put("worstTickMs", Long.toString(window.worstTickNanos() / 1_000_000L));
        data.put("worstStage", window.worstStage());
        data.put("worstStageMs", Long.toString(window.worstStageNanos() / 1_000_000L));
        String worst = window.worstStage();
        List<Stage> ordered = new ArrayList<>(window.stages());
        // The record keeps only its first facts before the key bound, so the costliest stage row must come first.
        ordered.sort((left, right) -> {
            int byMax = Long.compare(right.maxNanos(), left.maxNanos());
            if (byMax != 0) return byMax;
            boolean leftWorst = !worst.isEmpty() && left.name().equals(worst);
            boolean rightWorst = !worst.isEmpty() && right.name().equals(worst);
            if (leftWorst != rightWorst) return leftWorst ? -1 : 1;
            int byTotal = Long.compare(right.totalNanos(), left.totalNanos());
            if (byTotal != 0) return byTotal;
            return left.name().compareTo(right.name());
        });
        // Keep the worst stage row first with its full sample shape, then always keep both session substage
        // identities before the remaining stages: the record cap keeps the first facts, so these are the ones a
        // session spike must name. Remaining stages stay as compact max/p95 pairs and the pipeline reports any
        // overflow through the standard truncation marker.
        java.util.Set<String> emitted = new java.util.HashSet<>();
        if (!ordered.isEmpty()) {
            emitFull(data, ordered.getFirst());
            emitted.add(ordered.getFirst().name());
        }
        for (String substage : List.of("sessions.scheduled", "sessions.idle")) {
            if (emitted.contains(substage)) continue;
            for (Stage stage : ordered) {
                if (!stage.name().equals(substage)) continue;
                emitCompact(data, stage);
                emitted.add(substage);
                break;
            }
        }
        for (Stage stage : ordered) {
            if (emitted.add(stage.name())) {
                emitCompact(data, stage);
            }
        }
        return data;
    }

    private static void emitFull(Map<String, String> data, Stage stage) {
        String prefix = "stage." + stage.name() + ".";
        data.put(prefix + "count", Long.toString(stage.samples()));
        data.put(prefix + "maxMs", Long.toString(stage.maxNanos() / 1_000_000L));
        data.put(prefix + "p50Ms", Long.toString(stage.p50Nanos() / 1_000_000L));
        data.put(prefix + "p95Ms", Long.toString(stage.p95Nanos() / 1_000_000L));
    }

    private static void emitCompact(Map<String, String> data, Stage stage) {
        String prefix = "stage." + stage.name() + ".";
        data.put(prefix + "count", Long.toString(stage.samples()));
        data.put(prefix + "maxMs", Long.toString(stage.maxNanos() / 1_000_000L));
        data.put(prefix + "p95Ms", Long.toString(stage.p95Nanos() / 1_000_000L));
    }

    /** Unmodifiable stage-name list for diagnostics fixtures. */
    public List<String> stageNames() {
        return Collections.unmodifiableList(new ArrayList<>(stages.keySet()));
    }

    private static long saturatingAdd(long left, long right) {
        long sum = left + right;
        return sum < left ? Long.MAX_VALUE : sum;
    }

    private static int bucket(long nanos) {
        if (nanos < FIRST_BUCKET_NANOS) return 0;
        int exponent = 63 - Long.numberOfLeadingZeros(nanos / FIRST_BUCKET_NANOS);
        return Math.min(BUCKETS - 1, 1 + Math.max(0, exponent));
    }

    private static long bucketUpperBoundNanos(int bucket) {
        if (bucket <= 0) return FIRST_BUCKET_NANOS - 1L;
        int shift = Math.min(50, bucket);
        return FIRST_BUCKET_NANOS << shift;
    }
}
