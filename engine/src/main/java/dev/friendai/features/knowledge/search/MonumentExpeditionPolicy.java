package dev.friendai.features.knowledge.search;

/** Bounded breathing/exit decision for an underwater ocean-monument expedition. */
public final class MonumentExpeditionPolicy {
    public enum Decision {
        DIVE,
        RETREAT_DEPLETED,
        RETREAT_NO_EXIT
    }

    public record Facts(
            boolean waterBreathingActive,
            boolean hasBreathingSupply,
            int airTicksRemaining,
            boolean exitRouteVerified) {
        public Facts {
            if (airTicksRemaining < 0) throw new IllegalArgumentException("air ticks must not be negative");
        }
    }

    private MonumentExpeditionPolicy() {}

    public static Decision decide(Facts facts) {
        if (facts == null) return Decision.RETREAT_NO_EXIT;
        if (!facts.exitRouteVerified()) return Decision.RETREAT_NO_EXIT;
        if (!facts.waterBreathingActive()) {
            if (!facts.hasBreathingSupply() || facts.airTicksRemaining() <= 20) {
                return Decision.RETREAT_DEPLETED;
            }
        }
        return Decision.DIVE;
    }
}
