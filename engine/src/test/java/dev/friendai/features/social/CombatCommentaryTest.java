package dev.friendai.features.social;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class CombatCommentaryTest {
    @Test
    void groupsNearbyHostilesIntoOneBoundedSentence() {
        assertEquals("I see a zombie very close to me.", CombatCommentary.dangerLine(List.of("zombie")));
        assertEquals(
                "I see 2 zombies and a skeleton very close to me.",
                CombatCommentary.dangerLine(List.of("zombie", "skeleton", "zombie")));
        assertEquals(
                "I see 2 creepers, 2 spiders and 2 zombies (+1 more) very close to me.",
                CombatCommentary.dangerLine(
                        List.of("zombie", "skeleton", "zombie", "creeper", "creeper", "spider", "spider")));
        assertEquals("", CombatCommentary.dangerLine(List.of()));
        assertEquals("", CombatCommentary.dangerLine(null));
    }

    @Test
    void classifiesNoticesIntoRoutineAndUrgent() {
        assertTrue(CombatCommentary.isCombatNotice("a zombie attacked me; fighting back"));
        assertTrue(CombatCommentary.isCombatNotice("a skeleton attacked Steve; defending"));
        assertTrue(CombatCommentary.isCombatNotice("a zombie is attacking a teammate; defending them"));
        assertTrue(CombatCommentary.isCombatNotice("guarding: attacking a zombie"));
        assertTrue(CombatCommentary.isCombatNotice("fight over: killed 1 zombie, health 20/20"));
        assertTrue(CombatCommentary.isCombatNotice("out of arrows; switching to melee"));
        assertTrue(CombatCommentary.isCombatNotice("retreating: health 4/20"));
        assertFalse(CombatCommentary.isCombatNotice("task finished: mined 3 stone"));
        assertEquals(CombatCommentary.Urgency.URGENT, CombatCommentary.noticeUrgency("retreating: health 4/20"));
        assertEquals(
                CombatCommentary.Urgency.ROUTINE,
                CombatCommentary.noticeUrgency("fight over: killed 1 zombie, health 20/20"));
    }

    @Test
    void allowsOneRoutineLinePerWindowAndUrgentSooner() {
        CombatCommentary policy = new CombatCommentary();
        assertTrue(policy.allowed(CombatCommentary.Urgency.ROUTINE, 1_000));
        policy.record(CombatCommentary.Urgency.ROUTINE, 1_000);
        assertFalse(policy.allowed(CombatCommentary.Urgency.ROUTINE, 1_200));
        assertFalse(policy.allowed(CombatCommentary.Urgency.ROUTINE, 1_599));
        assertTrue(policy.allowed(CombatCommentary.Urgency.ROUTINE, 1_600));
        assertTrue(policy.allowed(CombatCommentary.Urgency.URGENT, 1_050));
        policy.record(CombatCommentary.Urgency.URGENT, 1_050);
        assertFalse(policy.allowed(CombatCommentary.Urgency.URGENT, 1_120));
        assertTrue(policy.allowed(CombatCommentary.Urgency.URGENT, 1_150));
    }
}
