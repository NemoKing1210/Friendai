package dev.friendai.agent.coordination;

import dev.friendai.foundation.companion.CompanionId;
import java.util.List;
import java.util.Map;

/**
 * Pure all-or-nothing admission for a two-way swap between two companions of one owner. Both directions are checked
 * before either body moves: both bodies free, each giver has free (unreserved) stock, each receiver has room for the
 * incoming bundle after giving its own away, and both are eligible to pick up a world drop.
 */
public final class HandoffSwap {
    public record Request(CompanionId first, CompanionId second, List<HandoffEntry> give, List<HandoffEntry> receive) {
        public Request {
            if (first == null || second == null) throw new IllegalArgumentException("two companions are required");
            if (first.equals(second)) throw new IllegalArgumentException("a swap needs two different companions");
            give = HandoffBundle.checked(give);
            receive = HandoffBundle.checked(receive);
        }
    }

    public enum Decision {
        ACCEPT,
        REFUSE_SAME_COMPANION,
        REFUSE_OWNER_OFFLINE,
        REFUSE_NOT_ALLOWED,
        REFUSE_FIRST_BUSY,
        REFUSE_SECOND_BUSY,
        REFUSE_FIRST_STOCK,
        REFUSE_SECOND_STOCK,
        REFUSE_FIRST_FREE,
        REFUSE_SECOND_FREE,
        REFUSE_FIRST_ROOM,
        REFUSE_SECOND_ROOM,
        REFUSE_PICKUP
    }

    /**
     * Live facts for both directions. The room flags must be computed on bags that already had the outgoing bundle
     * removed and the incoming bundle simulated in, so a swap that only fits after the other side gives is accepted.
     */
    public record Facts(
            boolean ownerOnline,
            boolean authorized,
            boolean firstBusy,
            boolean secondBusy,
            boolean firstHasGive,
            boolean secondHasReceive,
            boolean firstFreeGive,
            boolean secondFreeReceive,
            boolean firstHasRoom,
            boolean secondHasRoom,
            boolean firstPickupEligible,
            boolean secondPickupEligible) {}

    private HandoffSwap() {}

    public static Decision decide(Request request, Facts facts) {
        if (request == null || facts == null) return Decision.REFUSE_NOT_ALLOWED;
        if (!facts.ownerOnline()) return Decision.REFUSE_OWNER_OFFLINE;
        if (!facts.authorized()) return Decision.REFUSE_NOT_ALLOWED;
        if (facts.firstBusy()) return Decision.REFUSE_FIRST_BUSY;
        if (facts.secondBusy()) return Decision.REFUSE_SECOND_BUSY;
        if (!facts.firstHasGive()) return Decision.REFUSE_FIRST_STOCK;
        if (!facts.secondHasReceive()) return Decision.REFUSE_SECOND_STOCK;
        if (!facts.firstFreeGive()) return Decision.REFUSE_FIRST_FREE;
        if (!facts.secondFreeReceive()) return Decision.REFUSE_SECOND_FREE;
        if (!facts.firstHasRoom()) return Decision.REFUSE_FIRST_ROOM;
        if (!facts.secondHasRoom()) return Decision.REFUSE_SECOND_ROOM;
        if (!facts.firstPickupEligible() || !facts.secondPickupEligible()) return Decision.REFUSE_PICKUP;
        return Decision.ACCEPT;
    }

    public static Map<String, String> facts(Request request, Decision decision) {
        return Map.of(
                "first", request.first().toString(),
                "second", request.second().toString(),
                "give", HandoffBundle.summary(request.give()),
                "receive", HandoffBundle.summary(request.receive()),
                "decision", decision.name().toLowerCase(java.util.Locale.ROOT));
    }
}
