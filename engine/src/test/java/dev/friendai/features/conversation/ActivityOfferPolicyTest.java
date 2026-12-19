package dev.friendai.features.conversation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ActivityOfferPolicyTest {
    private static ActivityOfferPolicy.Facts facts(long now, long last, int missed, boolean safe, boolean idle) {
        return new ActivityOfferPolicy.Facts(idle, safe, true, false, true, true, now, last, missed);
    }

    @Test
    void eligibilityChecksSafetyIdleRangeCooldownAndMissedOffers() {
        var target = new ActivityOfferPolicy.Target(ActivityOfferPolicy.Kind.FETCH_WATER, "well:home", "home well");
        assertTrue(ActivityOfferPolicy.offer(target, facts(100_000L, 0L, 0, true, true))
                .isPresent());
        assertTrue(ActivityOfferPolicy.offer(target, facts(100_000L, 0L, 2, true, true))
                .isEmpty());
        assertTrue(ActivityOfferPolicy.offer(target, facts(100_000L, 0L, 0, false, true))
                .isEmpty());
        assertTrue(ActivityOfferPolicy.offer(target, facts(100_000L, 0L, 0, true, false))
                .isEmpty());
        assertTrue(ActivityOfferPolicy.offer(target, facts(100_000L, 99_000L, 0, true, true))
                .isEmpty());
        var blocked = new ActivityOfferPolicy.Facts(true, true, true, false, false, true, 100_000L, 0L, 0);
        assertFalse(blocked.eligible(), "target out of range blocks the offer");
        assertTrue(ActivityOfferPolicy.pausedAfterMisses(2));
        assertEquals(5, ActivityOfferPolicy.kinds().size());
    }

    @Test
    void ownerYesAndNoResolveAndExpiryOrInvalidTargetDoNotStartWork() {
        var target = new ActivityOfferPolicy.Target(ActivityOfferPolicy.Kind.HARVEST_RIPE, "farm:home", "home farm");
        var open = ActivityOfferPolicy.offer(target, facts(1_000L, 0L, 0, true, true))
                .orElseThrow();
        assertEquals(ActivityOfferPolicy.OFFER_TTL_MILLIS, open.expiresAtMillis() - open.createdAtMillis());
        assertEquals(
                ActivityOfferPolicy.Resolution.NONE,
                ActivityOfferPolicy.resolve(open, 2_000L, "guest", "owner", "Ada", "yes", true, true));
        assertEquals(
                ActivityOfferPolicy.Resolution.ACCEPTED,
                ActivityOfferPolicy.resolve(open, 2_000L, "owner", "owner", "Ada", "Ada, да", true, true));
        assertEquals(
                ActivityOfferPolicy.Resolution.DECLINED,
                ActivityOfferPolicy.resolve(open, 2_000L, "owner", "owner", "Ada", "no", true, true));
        assertEquals(
                ActivityOfferPolicy.Resolution.NONE,
                ActivityOfferPolicy.resolve(open, 2_000L, "owner", "owner", "Ada", "maybe later", true, true));
        assertEquals(
                ActivityOfferPolicy.Resolution.TARGET_INVALID,
                ActivityOfferPolicy.resolve(open, 2_000L, "owner", "owner", "Ada", "yes", false, true));
        assertEquals(
                ActivityOfferPolicy.Resolution.TIMED_OUT,
                ActivityOfferPolicy.resolve(open, 61_000L, "owner", "owner", "Ada", "no", true, true));
        assertEquals(1, ActivityOfferPolicy.missedOfferCount(open, 61_001L, 0, false));
        assertEquals(0, ActivityOfferPolicy.missedOfferCount(open, 61_001L, 0, true));
    }
}
