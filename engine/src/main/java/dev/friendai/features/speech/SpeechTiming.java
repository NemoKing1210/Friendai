package dev.friendai.features.speech;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Bounded, privacy-safe timing for the client speech output pipeline. One event records the measured queue dwell,
 * engine/model load, synthesis and playback durations of one utterance, keyed by backend, local/cloud and companion, so
 * a slow model load, a slow provider synthesis, queue waiting and cancelled playback are separate outcomes. It stores
 * only numbers and identifiers, never text or audio.
 */
public final class SpeechTiming {
    /** One measured utterance; unknown phases are -1 and stay distinguishable from zero. */
    public record Event(
            String phase,
            String outcome,
            String backend,
            boolean local,
            UUID companion,
            long queueMs,
            long engineMs,
            long synthesisMs,
            long playbackMs) {
        public Event {
            phase = phase == null ? "" : phase;
            outcome = outcome == null ? "" : outcome;
            backend = backend == null || backend.isBlank() ? "unknown" : backend;
        }
    }

    private static final int MAX_KEYS = 32;
    private static final int MAX_SAMPLES = 128;

    private static final class Series {
        final long[] queue = new long[MAX_SAMPLES];
        final long[] engine = new long[MAX_SAMPLES];
        final long[] synthesis = new long[MAX_SAMPLES];
        final long[] playback = new long[MAX_SAMPLES];
        int count;
        long total;
        final Map<String, Integer> outcomes = new LinkedHashMap<>();

        void add(Event event) {
            int index = count < MAX_SAMPLES ? count : count % MAX_SAMPLES;
            queue[index] = Math.max(0L, event.queueMs());
            engine[index] = Math.max(0L, event.engineMs());
            synthesis[index] = Math.max(0L, event.synthesisMs());
            playback[index] = Math.max(0L, event.playbackMs());
            count++;
            total++;
            if (!event.outcome().isEmpty()) {
                outcomes.merge(event.outcome(), 1, Integer::sum);
            }
        }

        int sampleCount() {
            return Math.min(count, MAX_SAMPLES);
        }

        static long percentile(long[] values, int count, int percent) {
            int used = Math.min(count, MAX_SAMPLES);
            if (used <= 0) return -1L;
            long[] copy = Arrays.copyOf(values, used);
            Arrays.sort(copy);
            int rank = Math.max(1, Math.min(used, (int) Math.ceil(used * percent / 100.0)));
            return copy[rank - 1];
        }

        static long max(long[] values, int count) {
            int used = Math.min(count, MAX_SAMPLES);
            long best = -1L;
            for (int i = 0; i < used; i++) best = Math.max(best, values[i]);
            return best;
        }
    }

    private final Map<String, Series> series = new LinkedHashMap<>();
    private long events;

    /** Records one measured utterance; storage is bounded per key and keys are capped. */
    public synchronized void record(Event event) {
        if (event == null) return;
        String key = event.backend() + "|" + (event.local() ? "local" : "cloud") + "|"
                + (event.companion() == null ? "local" : event.companion());
        Series stats = series.get(key);
        if (stats == null) {
            if (series.size() >= MAX_KEYS) return;
            stats = new Series();
            series.put(key, stats);
        }
        stats.add(event);
        events++;
    }

    public synchronized long eventCount() {
        return events;
    }

    /** Compact percentile summary per backend/local/companion key, bounded to the first sixteen keys. */
    public synchronized Map<String, String> summaryFacts() {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("events", Long.toString(events));
        int keys = 0;
        for (Map.Entry<String, Series> entry : series.entrySet()) {
            if (keys >= 16) break;
            Series stats = entry.getValue();
            int used = stats.sampleCount();
            String prefix = "speech." + keys + ".";
            facts.put(prefix + "key", entry.getKey());
            facts.put(prefix + "samples", Integer.toString(used));
            long q50 = Series.percentile(stats.queue, stats.count, 50);
            long q95 = Series.percentile(stats.queue, stats.count, 95);
            long e50 = Series.percentile(stats.engine, stats.count, 50);
            long e95 = Series.percentile(stats.engine, stats.count, 95);
            long s50 = Series.percentile(stats.synthesis, stats.count, 50);
            long s95 = Series.percentile(stats.synthesis, stats.count, 95);
            long p50 = Series.percentile(stats.playback, stats.count, 50);
            long p95 = Series.percentile(stats.playback, stats.count, 95);
            facts.put(prefix + "queueP50Ms", Long.toString(q50));
            facts.put(prefix + "queueP95Ms", Long.toString(q95));
            facts.put(prefix + "engineP50Ms", Long.toString(e50));
            facts.put(prefix + "engineP95Ms", Long.toString(e95));
            facts.put(prefix + "synthesisP50Ms", Long.toString(s50));
            facts.put(prefix + "synthesisP95Ms", Long.toString(s95));
            facts.put(prefix + "playbackP50Ms", Long.toString(p50));
            facts.put(prefix + "playbackP95Ms", Long.toString(p95));
            facts.put(prefix + "queueMaxMs", Long.toString(Series.max(stats.queue, stats.count)));
            facts.put(prefix + "engineMaxMs", Long.toString(Series.max(stats.engine, stats.count)));
            facts.put(prefix + "synthesisMaxMs", Long.toString(Series.max(stats.synthesis, stats.count)));
            facts.put(prefix + "playbackMaxMs", Long.toString(Series.max(stats.playback, stats.count)));
            List<String> outcomes = new ArrayList<>();
            stats.outcomes.forEach((outcome, count) -> outcomes.add(outcome + "=" + count));
            facts.put(prefix + "outcomes", String.join(",", outcomes));
            keys++;
        }
        return facts;
    }
}
