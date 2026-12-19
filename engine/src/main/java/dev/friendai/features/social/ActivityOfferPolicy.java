package dev.friendai.features.social;

import dev.friendai.features.conversation.ConfirmationMatcher;
import java.util.List;
import java.util.Optional;

/**
 * Pure consent-gated small-chore offer policy: closed offer kinds tied to a validated target, eligibility requiring a
 * safe idle companion near the owner without recent cooldown or two ignored offers, a one-minute expiry, owner-only
 * yes/no resolution, and a pause after two missed offers.
 */
public final class ActivityOfferPolicy {
    public static final long OFFER_TTL_MILLIS = 60_000L;
    public static final long COOLDOWN_MILLIS = 10L * 60L * 1_000L;
    public static final int MISSED_OFFERS_PAUSE_AT = 2;

    public enum Kind {
        FETCH_WATER,
        CARRY_TO_HOME_CHEST,
        HARVEST_RIPE,
        SCOUT_TRADERS,
        INVITE_FISH
    }

    public record Target(Kind kind, String id, String label) {
        public Target {
            if (kind == null || id == null || id.isBlank())
                throw new IllegalArgumentException("kind and target id required");
            label = label == null ? "" : label.strip();
        }
    }

    public record Facts(
            boolean companionIdle,
            boolean safe,
            boolean ownerNear,
            boolean ownerHasQueuedWork,
            boolean targetInRange,
            boolean targetStillValid,
            long nowMillis,
            long lastOfferMillis,
            int consecutiveMissed) {
        public boolean eligible() {
            return companionIdle
                    && safe
                    && ownerNear
                    && !ownerHasQueuedWork
                    && targetInRange
                    && targetStillValid
                    && (lastOfferMillis <= 0L || nowMillis - lastOfferMillis >= COOLDOWN_MILLIS)
                    && consecutiveMissed < MISSED_OFFERS_PAUSE_AT;
        }
    }

    public record Offer(Target target, long createdAtMillis, long expiresAtMillis) {
        public boolean expired(long nowMillis) {
            return nowMillis >= expiresAtMillis;
        }
    }

    public enum Resolution {
        NONE,
        ACCEPTED,
        DECLINED,
        TIMED_OUT,
        TARGET_INVALID
    }

    private ActivityOfferPolicy() {}

    public static Optional<Offer> offer(Target target, Facts facts) {
        if (target == null || facts == null || !facts.eligible()) return Optional.empty();
        return Optional.of(new Offer(target, facts.nowMillis(), facts.nowMillis() + OFFER_TTL_MILLIS));
    }

    /**
     * Resolves an open owner offer. Only an explicit matching yes/no for the owning player counts; anything else is
     * NONE and leaves the offer pending until expiry. A yes rechecks the target and current eligibility before work.
     */
    public static Resolution resolve(
            Offer open,
            long nowMillis,
            String speakerId,
            String ownerId,
            String companionName,
            String text,
            boolean worldValid,
            boolean eligibleNow) {
        if (open == null) return Resolution.NONE;
        if (open.expired(nowMillis)) return Resolution.TIMED_OUT;
        if (speakerId == null || ownerId == null || !speakerId.equals(ownerId)) return Resolution.NONE;
        ConfirmationMatcher.Answer answer = ConfirmationMatcher.match(text, companionName);
        if (answer == ConfirmationMatcher.Answer.NO) return Resolution.DECLINED;
        if (answer == ConfirmationMatcher.Answer.YES) {
            if (!worldValid || !eligibleNow) return Resolution.TARGET_INVALID;
            return Resolution.ACCEPTED;
        }
        return Resolution.NONE;
    }

    /** A missed offer is one that expired without any answer. */
    public static int missedOfferCount(Offer open, long nowMillis, int currentMissed, boolean answered) {
        if (open != null && open.expired(nowMillis) && !answered) return currentMissed + 1;
        return currentMissed;
    }

    public static boolean pausedAfterMisses(int consecutiveMissed) {
        return consecutiveMissed >= MISSED_OFFERS_PAUSE_AT;
    }

    /** Closed list of chores that may be offered; each has a target validated again at acceptance. */
    public static List<Kind> kinds() {
        return List.of(Kind.values());
    }
}
