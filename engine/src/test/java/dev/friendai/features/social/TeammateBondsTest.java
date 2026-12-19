package dev.friendai.features.social;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.companion.CompanionId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TeammateBondsTest {
    private static final CompanionId A = CompanionId.create();
    private static final CompanionId B = CompanionId.create();
    private static final CompanionId C = CompanionId.create();

    @Test
    void verifiedDeedsCreditOncePerReceiptAndLeaveOtherPairsUntouched() {
        TeammateBonds bonds = new TeammateBonds();
        assertTrue(bonds.credit(A, B, "handoff:1", "received a handoff", 3, 1));
        assertFalse(bonds.credit(A, B, "handoff:1", "received a handoff", 3, 1), "the same receipt pays once");
        assertFalse(bonds.credit(B, A, "handoff:1", "received a handoff", 3, 1), "the pair is unordered");
        assertTrue(bonds.credit(B, A, "team:9", "shared team work", 2, 1));
        assertEquals(5, bonds.score(A, B));
        assertEquals(5, bonds.score(B, A), "both directions share one relationship");
        assertEquals(0, bonds.score(A, C), "unrelated teammate stays neutral");
        assertEquals(List.of("received a handoff", "shared team work"), bonds.reasons(A, B));
    }

    @Test
    void promisesAndBlankOrSelfDeedsChangeNothing() {
        TeammateBonds bonds = new TeammateBonds();
        assertFalse(bonds.credit(A, B, "", "promised to help", 3, 1));
        assertFalse(bonds.credit(A, B, "x", "", 3, 1));
        assertFalse(bonds.credit(A, A, "self", "shared team work", 3, 1));
        assertFalse(bonds.credit(null, B, "x", "shared team work", 3, 1));
        assertFalse(bonds.credit(A, B, "x", "shared team work", 0, 1));
        assertEquals(0, bonds.score(A, B));
    }

    @Test
    void dailyCapAndDecayKeepTheRelationshipModestAndEvolving() {
        TeammateBonds bonds = new TeammateBonds();
        assertTrue(bonds.credit(A, B, "r1", "shared team work", 4, 1));
        assertTrue(bonds.credit(A, B, "r2", "shared team work", 2, 1));
        assertFalse(bonds.credit(A, B, "r3", "shared team work", 2, 1), "daily cap stops farming");
        assertEquals(6, bonds.score(A, B));
        assertTrue(bonds.credit(A, B, "r4", "received a handoff", 4, 3));
        assertEquals(4 + 4, bonds.score(A, B), "two elapsed days decay two points before the new deed");
        assertTrue(bonds.credit(A, B, "r5", "shared team work", 2, 4));
        assertEquals(9, bonds.score(A, B));
        assertTrue(bonds.credit(A, B, "r6", "shared team work", 2, 5));
        assertEquals(10, bonds.score(A, B));
        assertEquals(BondLedger.Tier.ACQUAINTANCE, bonds.tier(A, B));
        String line = BondPrompt.teammateLine(bonds.tier(A, B), bonds.reasons(A, B));
        assertTrue(line.contains("teammate"), line);
        assertFalse(line.contains("10"), "no score is exposed to the model: " + line);
    }

    @Test
    void advanceDayDecaysEveryPairAndResetsItsDailyCounter() {
        TeammateBonds bonds = new TeammateBonds();
        assertTrue(bonds.credit(A, B, "r1", "shared team work", 5, 1));
        assertTrue(bonds.credit(A, B, "r2", "shared team work", 1, 1));
        assertFalse(bonds.credit(A, B, "r3", "shared team work", 1, 1), "the daily cap is full");
        assertEquals(6, bonds.score(A, B));

        assertTrue(bonds.advanceDay(3), "two elapsed days decay every pair");
        assertEquals(4, bonds.score(A, B), "two elapsed days drop two points");
        assertTrue(bonds.credit(A, B, "r4", "shared team work", 2, 3), "the new day resets the daily cap");
        assertEquals(6, bonds.score(A, B));

        assertFalse(bonds.advanceDay(3), "the same day changes nothing");
        assertFalse(bonds.advanceDay(2), "an earlier clock moves nothing back");
        assertEquals(6, bonds.score(A, B));
        assertTrue(bonds.advanceDay(1_000), "a far day clamps the score at zero");
        assertEquals(0, bonds.score(A, B));
    }

    @Test
    void snapshotRestoresTheSamePairState() {
        TeammateBonds bonds = new TeammateBonds();
        bonds.credit(A, B, "r1", "shared team work", 3, 1);
        Map<String, TeammateBonds.PairState> snapshot = bonds.snapshot();
        TeammateBonds restored = new TeammateBonds(snapshot);
        assertEquals(3, restored.score(A, B));
        assertFalse(restored.credit(A, B, "r1", "shared team work", 3, 1), "consumed receipt survives restore");
        assertTrue(restored.credit(A, B, "r2", "shared team work", 2, 1));
    }
}
