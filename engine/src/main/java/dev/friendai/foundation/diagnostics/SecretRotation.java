package dev.friendai.foundation.diagnostics;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Bounded working set of current and recently replaced credentials. A configuration change marks keys that are no
 * longer current as pending for a grace window, so records still queued or in flight with the old key stay redacted
 * when the writer thread processes them. Expired keys are dropped on the next read.
 */
public final class SecretRotation {
    /** Long enough to cover in-flight requests after a live config save; old keys then expire. */
    public static final long DEFAULT_GRACE_MILLIS = 120_000L;

    private static final long ACTIVE = Long.MAX_VALUE;

    private final LongSupplier clock;
    private final long graceMillis;
    private final Map<String, Long> tracked = new LinkedHashMap<>();

    public SecretRotation(LongSupplier clock) {
        this(clock, DEFAULT_GRACE_MILLIS);
    }

    public SecretRotation(LongSupplier clock, long graceMillis) {
        this.clock = Objects.requireNonNull(clock, "clock");
        if (graceMillis <= 0) throw new IllegalArgumentException("graceMillis must be positive");
        this.graceMillis = graceMillis;
    }

    /** Rebuilds the key set at the clock's current time. */
    public void refresh(Collection<String> current) {
        refresh(current, clock.getAsLong());
    }

    /** Rebuilds the active key set at {@code now}; keys no longer current become pending until the grace expires. */
    public synchronized void refresh(Collection<String> current, long now) {
        prune(now);
        Set<String> fresh = new LinkedHashSet<>();
        if (current != null) {
            for (String secret : current) {
                if (secret != null && !secret.isBlank()) fresh.add(secret);
            }
        }
        Map<String, Long> next = new LinkedHashMap<>();
        for (Map.Entry<String, Long> entry : tracked.entrySet()) {
            if (fresh.contains(entry.getKey())) {
                next.put(entry.getKey(), ACTIVE);
            } else {
                long expires = entry.getValue() == ACTIVE ? now + graceMillis : entry.getValue();
                if (expires > now) next.put(entry.getKey(), expires);
            }
        }
        for (String secret : fresh) {
            next.putIfAbsent(secret, ACTIVE);
        }
        tracked.clear();
        tracked.putAll(next);
    }

    /** Current and not-yet-expired replaced secrets, read on every redaction so the writer never caches them. */
    public synchronized List<String> secrets() {
        prune(clock.getAsLong());
        return List.copyOf(tracked.keySet());
    }

    private void prune(long now) {
        tracked.entrySet().removeIf(entry -> entry.getValue() != ACTIVE && entry.getValue() <= now);
    }
}
