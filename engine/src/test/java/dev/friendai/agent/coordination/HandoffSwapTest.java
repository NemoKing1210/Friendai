package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.friendai.foundation.companion.CompanionId;
import java.util.List;
import org.junit.jupiter.api.Test;

class HandoffSwapTest {
    private static final CompanionId FIRST = CompanionId.create();
    private static final CompanionId SECOND = CompanionId.create();

    private static HandoffSwap.Request request() {
        return new HandoffSwap.Request(
                FIRST,
                SECOND,
                List.of(new HandoffEntry("minecraft:oak_log", 2)),
                List.of(new HandoffEntry("minecraft:stone", 3)));
    }

    private static HandoffSwap.Facts allGood() {
        return new HandoffSwap.Facts(true, true, false, false, true, true, true, true, true, true, true, true);
    }

    @Test
    void bothDirectionsMustPassEveryCheckBeforeTheSwapStarts() {
        assertEquals(HandoffSwap.Decision.ACCEPT, HandoffSwap.decide(request(), allGood()));

        var facts = allGood();
        assertEquals(
                HandoffSwap.Decision.REFUSE_OWNER_OFFLINE,
                HandoffSwap.decide(
                        request(),
                        new HandoffSwap.Facts(
                                false, true, false, false, true, true, true, true, true, true, true, true)));
        assertEquals(
                HandoffSwap.Decision.REFUSE_FIRST_STOCK,
                HandoffSwap.decide(
                        request(),
                        new HandoffSwap.Facts(
                                true, true, false, false, false, true, true, true, true, true, true, true)));
        assertEquals(
                HandoffSwap.Decision.REFUSE_SECOND_FREE,
                HandoffSwap.decide(
                        request(),
                        new HandoffSwap.Facts(
                                true, true, false, false, true, true, true, false, true, true, true, true)));
        assertEquals(
                HandoffSwap.Decision.REFUSE_FIRST_ROOM,
                HandoffSwap.decide(
                        request(),
                        new HandoffSwap.Facts(
                                true, true, false, false, true, true, true, true, false, true, true, true)));
        assertEquals(
                HandoffSwap.Decision.REFUSE_SECOND_ROOM,
                HandoffSwap.decide(
                        request(),
                        new HandoffSwap.Facts(
                                true, true, false, false, true, true, true, true, true, false, true, true)));
        assertEquals(
                HandoffSwap.Decision.REFUSE_PICKUP,
                HandoffSwap.decide(
                        request(),
                        new HandoffSwap.Facts(
                                true, true, false, false, true, true, true, true, true, true, false, true)));
    }

    @Test
    void aSingleBadDirectionRefusesTheWholeExchange() {
        assertEquals(
                HandoffSwap.Decision.REFUSE_SECOND_BUSY,
                HandoffSwap.decide(
                        request(),
                        new HandoffSwap.Facts(
                                true, true, false, true, true, true, true, true, true, true, true, true)));
        assertEquals(
                HandoffSwap.Decision.REFUSE_FIRST_FREE,
                HandoffSwap.decide(
                        request(),
                        new HandoffSwap.Facts(
                                true, true, false, false, true, true, false, true, true, true, true, true)));
    }
}
