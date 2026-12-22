package dev.friendai.features.inventory;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Bounded retry memory for owner-thrown gifts the companion failed to collect. A quiet pickup errand should wait
 * after a failure instead of restarting on every scan, skip retrying while the bag has no room, and stop retrying an
 * unchanged drop after a few attempts; a changed stack or a vanished drop starts fresh.
 */
public final class OwnerGiftRetries {
    /** Ticks to wait after a failed attempt before trying the same unchanged drop again. */
    public static final int DEFAULT_COOLDOWN_TICKS = 100;
    /** How many attempts one unchanged drop may take before the companion leaves it alone. */
    public static final int DEFAULT_MAX_ATTEMPTS = 3;
    /** The most failed drops one body remembers; the oldest entry falls off past this bound. */
    public static final int MAX_TRACKED = 32;

    private record Attempt(String signature, int failures, long retryAfter) {}

    private final Map<UUID, Attempt> attempts = new LinkedHashMap<>();
    private final int cooldownTicks;
    private final int maxAttempts;

    public OwnerGiftRetries() {
        this(DEFAULT_COOLDOWN_TICKS, DEFAULT_MAX_ATTEMPTS);
    }

    OwnerGiftRetries(int cooldownTicks, int maxAttempts) {
        if (cooldownTicks < 0) throw new IllegalArgumentException("cooldown cannot be negative");
        if (maxAttempts < 1) throw new IllegalArgumentException("at least one attempt is needed");
        this.cooldownTicks = cooldownTicks;
        this.maxAttempts = maxAttempts;
    }

    /**
     * Whether the companion may start an errand for a drop with this stack signature right now.
     *
     * @param nowTick current body tick
     * @param hasRoom whether the inventory can accept any part of the drop's stack
     */
    public boolean mayAttempt(UUID dropId, String signature, long nowTick, boolean hasRoom) {
        Objects.requireNonNull(dropId, "dropId");
        Objects.requireNonNull(signature, "signature");
        Attempt attempt = attempts.get(dropId);
        if (attempt == null) {
            // A full bag makes even the first errand pointless: the walk would end with the drop still on the ground.
            return hasRoom;
        }
        if (!attempt.signature().equals(signature)) {
            // A changed stack starts over, but a full bag still makes the errand pointless: the same rule as a
            // drop seen for the first time.
            attempts.remove(dropId);
            return hasRoom;
        }
        if (attempt.failures() >= maxAttempts) {
            return false;
        }
        if (nowTick < attempt.retryAfter()) {
            return false;
        }
        return hasRoom;
    }

    /** Records one failed attempt; an unchanged signature adds up, a changed one starts from one. */
    public void failed(UUID dropId, String signature, long nowTick) {
        Objects.requireNonNull(dropId, "dropId");
        Objects.requireNonNull(signature, "signature");
        Attempt previous = attempts.get(dropId);
        int failures = previous != null && previous.signature().equals(signature) ? previous.failures() + 1 : 1;
        attempts.remove(dropId);
        attempts.put(dropId, new Attempt(signature, failures, nowTick + cooldownTicks));
        while (attempts.size() > MAX_TRACKED) {
            var oldest = attempts.keySet().iterator();
            oldest.next();
            oldest.remove();
        }
    }

    /** Whether any failed drop is currently remembered. */
    public boolean isEmpty() {
        return attempts.isEmpty();
    }

    /** Forgets a drop whose errand ended without a failure, such as a completed or vanished pickup. */
    public void forget(UUID dropId) {
        if (dropId != null) {
            attempts.remove(dropId);
        }
    }

    /** Drops remembered entries whose entity is no longer in the world. */
    public void prune(Predicate<UUID> stillPresent) {
        if (attempts.isEmpty() || stillPresent == null) {
            return;
        }
        attempts.keySet().removeIf(id -> !stillPresent.test(id));
    }
}
