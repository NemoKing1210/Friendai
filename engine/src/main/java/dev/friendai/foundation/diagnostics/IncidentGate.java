package dev.friendai.foundation.diagnostics;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bounded, per-key admission for automatic incident captures. Each key has a cooldown and the whole gate has a
 * per-window cap, so a repeated blocker cannot flood bundles while an unrelated first failure is still captured. The
 * gate stores only short reason keys and counters, never player text.
 */
public final class IncidentGate {
    public static final long DEFAULT_COOLDOWN_MILLIS = 5 * 60_000L;
    public static final long DEFAULT_WINDOW_MILLIS = 10 * 60_000L;
    public static final int DEFAULT_MAX_PER_WINDOW = 4;
    public static final int MAX_KEYS = 64;

    private record Entry(long lastMillis, long windowStart, int count) {}

    private final long cooldownMillis;
    private final long windowMillis;
    private final int maxPerWindow;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private long windowStart;
    private int windowCount;

    public IncidentGate() {
        this(DEFAULT_COOLDOWN_MILLIS, DEFAULT_WINDOW_MILLIS, DEFAULT_MAX_PER_WINDOW);
    }

    public IncidentGate(long cooldownMillis, long windowMillis, int maxPerWindow) {
        this.cooldownMillis = Math.max(0L, cooldownMillis);
        this.windowMillis = Math.max(1L, windowMillis);
        this.maxPerWindow = Math.max(1, maxPerWindow);
    }

    /** True when this key may capture now; an admitted call consumes the gate's slot and key cooldown. */
    public synchronized boolean allow(String key, long nowMillis) {
        if (key == null || key.isBlank()) return false;
        if (nowMillis - windowStart >= windowMillis) {
            windowStart = nowMillis;
            windowCount = 0;
        }
        if (windowCount >= maxPerWindow) return false;
        String bounded = key.length() <= 120 ? key : key.substring(0, 120);
        Entry previous = entries.get(bounded);
        if (previous != null && nowMillis - previous.lastMillis() < cooldownMillis) return false;
        if (previous == null && entries.size() >= MAX_KEYS) {
            var oldest = entries.keySet().iterator();
            if (oldest.hasNext()) {
                oldest.next();
                oldest.remove();
            }
        }
        entries.put(bounded, new Entry(nowMillis, windowStart, (previous == null ? 0 : previous.count) + 1));
        windowCount++;
        return true;
    }

    /** Clears all cooldowns and window state; for tests and a restored server runtime. */
    public synchronized void reset() {
        entries.clear();
        windowStart = 0L;
        windowCount = 0;
    }
}
