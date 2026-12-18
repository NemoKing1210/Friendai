package dev.friendai.features.knowledge.search;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class MonumentExpeditionPolicyTest {
    @Test
    void divesOnlyWithBreathAndAVerifiedExit() {
        assertEquals(
                MonumentExpeditionPolicy.Decision.DIVE,
                MonumentExpeditionPolicy.decide(new MonumentExpeditionPolicy.Facts(true, false, 0, true)));
        assertEquals(
                MonumentExpeditionPolicy.Decision.RETREAT_NO_EXIT,
                MonumentExpeditionPolicy.decide(new MonumentExpeditionPolicy.Facts(true, false, 0, false)));
    }

    @Test
    void missingFactsAreTreatedAsNoExit() {
        assertEquals(MonumentExpeditionPolicy.Decision.RETREAT_NO_EXIT, MonumentExpeditionPolicy.decide(null));
        assertEquals(
                MonumentExpeditionPolicy.Decision.RETREAT_NO_EXIT,
                MonumentExpeditionPolicy.decide(new MonumentExpeditionPolicy.Facts(false, true, 100, false)));
    }

    @Test
    void retreatsWhenBreathingIsDepletedOrUnavailable() {
        assertEquals(
                MonumentExpeditionPolicy.Decision.RETREAT_DEPLETED,
                MonumentExpeditionPolicy.decide(new MonumentExpeditionPolicy.Facts(false, false, 100, true)));
        assertEquals(
                MonumentExpeditionPolicy.Decision.RETREAT_DEPLETED,
                MonumentExpeditionPolicy.decide(new MonumentExpeditionPolicy.Facts(false, true, 20, true)));
        assertEquals(
                MonumentExpeditionPolicy.Decision.DIVE,
                MonumentExpeditionPolicy.decide(new MonumentExpeditionPolicy.Facts(false, true, 21, true)));
    }
}
