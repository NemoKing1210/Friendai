package dev.friendai.agent.coordination;

import dev.friendai.foundation.companion.CompanionId;
import java.util.Map;

/**
 * Policy for one in-team resource request: the donor offers only surplus not reserved by its own active jobs, the
 * receiver must have room for the exact stack, and a request never moves items by itself. An accepted request becomes
 * a bounded handoff run through the ordinary toss and pickup path; the requester resumes only after a verified
 * receipt, and a refusal names the concrete reason.
 */
public final class TeamResourceRequest {
    public record Request(CompanionId requester, CompanionId donor, String item, int count) {
        public Request {
            if (requester == null || donor == null || requester.equals(donor)) {
                throw new IllegalArgumentException("two different companions are required");
            }
            if (item == null || item.isBlank()) throw new IllegalArgumentException("item is required");
            if (count < 1 || count > HandoffRequest.MAX_COUNT) throw new IllegalArgumentException("invalid count");
            item = item.strip();
        }
    }

    public enum Decision {
        ACCEPT,
        REFUSE_DONOR_BUSY,
        REFUSE_RECEIVER_BUSY,
        REFUSE_OWNER_OFFLINE,
        REFUSE_RESERVED,
        REFUSE_NO_ROOM,
        REFUSE_NOT_ALLOWED
    }

    public record Facts(
            int donorHeld,
            int donorReserved,
            boolean donorBusy,
            boolean receiverBusy,
            boolean ownerOnline,
            boolean receiverHasRoom,
            boolean authorized) {}

    private TeamResourceRequest() {}

    public static Decision decide(Request request, Facts facts) {
        if (request == null || facts == null) return Decision.REFUSE_NOT_ALLOWED;
        if (!facts.ownerOnline()) return Decision.REFUSE_OWNER_OFFLINE;
        if (!facts.authorized()) return Decision.REFUSE_NOT_ALLOWED;
        if (facts.donorBusy()) return Decision.REFUSE_DONOR_BUSY;
        if (facts.receiverBusy()) return Decision.REFUSE_RECEIVER_BUSY;
        int surplus = Math.max(0, facts.donorHeld() - facts.donorReserved());
        if (surplus < request.count()) return Decision.REFUSE_RESERVED;
        if (!facts.receiverHasRoom()) return Decision.REFUSE_NO_ROOM;
        return Decision.ACCEPT;
    }

    /** Whether a pending requester may resume work after an inventory delta: only the verified received count counts. */
    public static boolean unblocks(int requested, int received) {
        return requested > 0 && received >= requested;
    }

    public static Map<String, String> facts(Request request, Decision decision) {
        return Map.of(
                "requester", request.requester().toString(),
                "donor", request.donor().toString(),
                "item", request.item(),
                "count", Integer.toString(request.count()),
                "decision", decision.name().toLowerCase(java.util.Locale.ROOT));
    }
}
