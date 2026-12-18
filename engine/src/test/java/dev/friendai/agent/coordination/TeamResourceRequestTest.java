package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.companion.CompanionId;
import org.junit.jupiter.api.Test;

class TeamResourceRequestTest {
    private static final CompanionId A = CompanionId.create();
    private static final CompanionId B = CompanionId.create();

    @Test
    void reservedSurplusAndBusyStatesAreRefusedConcretely() {
        var request = new TeamResourceRequest.Request(A, B, "minecraft:stone_pickaxe", 1);
        var ok = new TeamResourceRequest.Facts(2, 1, false, false, true, true, true);
        assertEquals(TeamResourceRequest.Decision.ACCEPT, TeamResourceRequest.decide(request, ok));
        assertEquals(
                TeamResourceRequest.Decision.REFUSE_RESERVED,
                TeamResourceRequest.decide(
                        request, new TeamResourceRequest.Facts(2, 2, false, false, true, true, true)));
        assertEquals(
                TeamResourceRequest.Decision.REFUSE_DONOR_BUSY,
                TeamResourceRequest.decide(
                        request, new TeamResourceRequest.Facts(2, 0, true, false, true, true, true)));
        assertEquals(
                TeamResourceRequest.Decision.REFUSE_NO_ROOM,
                TeamResourceRequest.decide(
                        request, new TeamResourceRequest.Facts(2, 0, false, false, true, false, true)));
        assertEquals(
                TeamResourceRequest.Decision.REFUSE_OWNER_OFFLINE,
                TeamResourceRequest.decide(
                        request, new TeamResourceRequest.Facts(2, 0, false, false, false, true, true)));
    }

    @Test
    void aPromiseOrLostDropNeverUnblocksTheRequester() {
        assertFalse(TeamResourceRequest.unblocks(1, 0));
        assertTrue(TeamResourceRequest.unblocks(1, 1));
    }
}
