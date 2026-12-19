package dev.friendai.client.render;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Which companion is speaking on this client right now, keyed by entity UUID. {@code SpeechRuntime} shifts the mark
 * to the companion whose clip starts playing here and fades it out when the queue drains, so the renderer draws the
 * microphone mark over exactly the companion this player can hear. A short fade in and out keeps a reply made of
 * several sentences from blinking between them.
 */
public final class SpeakingIndicator {
    /** How long the mark takes to appear and to disappear, measured on the client clock. */
    static final long FADE_IN_NANOS = 120_000_000L;

    static final long FADE_OUT_NANOS = 350_000_000L;

    /** One companion's mark: while speaking it fades in from {@code startedAt}, after that it fades out from its last value. */
    private static final class Presence {
        private boolean speaking;
        private long startedAt;
        private long silentSince;
        private float silentAlpha;

        private Presence(long now) {
            this.speaking = true;
            this.startedAt = now;
        }
    }

    private static final Object LOCK = new Object();
    private static final Map<UUID, Presence> PRESENT = new HashMap<>();
    private static volatile LongSupplier clock = System::nanoTime;

    private SpeakingIndicator() {}

    /** The companion's reply started playing here: show its mark, or keep it visible without a new fade-in. */
    public static void begin(UUID companionId) {
        if (companionId == null) {
            return;
        }
        synchronized (LOCK) {
            beginLocked(companionId, clock.getAsLong());
        }
    }

    /**
     * Shifts the mark to the companion whose clip is starting: any other companion still marked starts fading out and
     * this one fades in, while another chunk for the same companion keeps the mark lit without blinking.
     */
    public static void switchTo(UUID companionId) {
        if (companionId == null) {
            return;
        }
        synchronized (LOCK) {
            long now = clock.getAsLong();
            for (Map.Entry<UUID, Presence> entry : PRESENT.entrySet()) {
                if (!entry.getKey().equals(companionId)) {
                    endLocked(entry.getValue(), now);
                }
            }
            beginLocked(companionId, now);
        }
    }

    /** The reply is over here: let the mark fade out from where it is. A companion that was never marked is ignored. */
    public static void end(UUID companionId) {
        if (companionId == null) {
            return;
        }
        synchronized (LOCK) {
            endLocked(PRESENT.get(companionId), clock.getAsLong());
        }
    }

    /** Every reply is over here: all marked companions fade out from where they are. */
    public static void endAll() {
        synchronized (LOCK) {
            long now = clock.getAsLong();
            for (Presence present : PRESENT.values()) {
                endLocked(present, now);
            }
        }
    }

    private static void beginLocked(UUID companionId, long now) {
        Presence present = PRESENT.get(companionId);
        if (present == null) {
            PRESENT.put(companionId, new Presence(now));
            return;
        }
        if (present.speaking) {
            return;
        }
        // Speaking again while the mark still fades out returns it to full brightness instead of dipping to zero.
        present.speaking = true;
        present.startedAt = now - FADE_IN_NANOS;
    }

    private static void endLocked(Presence present, long now) {
        if (present != null && present.speaking) {
            present.silentAlpha = alphaAt(present, now);
            present.speaking = false;
            present.silentSince = now;
        }
    }

    /** Drops every mark at once, for a stop or a disconnect where a fade would outlive the sound. */
    public static void clear() {
        synchronized (LOCK) {
            PRESENT.clear();
        }
    }

    /** 0 at rest, up to 1 while the companion's voice is playing here, with a short fade in and out. */
    public static float alpha(UUID companionId) {
        if (companionId == null) {
            return 0.0F;
        }
        synchronized (LOCK) {
            Presence present = PRESENT.get(companionId);
            if (present == null) {
                return 0.0F;
            }
            long now = clock.getAsLong();
            float alpha = alphaAt(present, now);
            if (!present.speaking && now - present.silentSince >= FADE_OUT_NANOS) {
                PRESENT.remove(companionId);
            }
            return alpha;
        }
    }

    private static float alphaAt(Presence present, long now) {
        if (!present.speaking) {
            long silentFor = now - present.silentSince;
            if (silentFor >= FADE_OUT_NANOS) {
                return 0.0F;
            }
            return present.silentAlpha * smooth(1.0F - (float) silentFor / FADE_OUT_NANOS);
        }
        long speakingFor = now - present.startedAt;
        if (speakingFor >= FADE_IN_NANOS) {
            return 1.0F;
        }
        return smooth((float) speakingFor / FADE_IN_NANOS);
    }

    private static float smooth(float progress) {
        float clamped = Math.min(1.0F, Math.max(0.0F, progress));
        return clamped * clamped * (3.0F - 2.0F * clamped);
    }

    /** Test seam: the fades are measured, not slept through. */
    static void useClockForTests(LongSupplier testClock) {
        clock = testClock == null ? System::nanoTime : testClock;
    }

    /** Test seam: the marks left behind by one test must not reach the next. */
    static void reset() {
        clear();
    }
}
