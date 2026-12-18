package dev.friendai.features.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class RaidVerdictTest {
    @Test
    void onlyAnObservedAndJoinedRaidVictoryIsCredited() {
        assertEquals(RaidVerdict.Outcome.VICTORY, RaidVerdict.decide(true, true, false, false, true));
        assertEquals(RaidVerdict.Outcome.NOT_ATTRIBUTED, RaidVerdict.decide(true, true, false, false, false));
        assertEquals(RaidVerdict.Outcome.NOT_ATTRIBUTED, RaidVerdict.decide(false, true, false, false, true));
    }

    @Test
    void lossStoppedAndWaitingStayDistinct() {
        assertEquals(RaidVerdict.Outcome.LOST, RaidVerdict.decide(true, false, true, false, true));
        assertEquals(RaidVerdict.Outcome.STOPPED, RaidVerdict.decide(true, false, false, true, true));
        assertEquals(RaidVerdict.Outcome.WAITING, RaidVerdict.decide(true, false, false, false, true));
    }
}
