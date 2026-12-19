package dev.friendai.agent.perception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CrewTextTest {

    @Test
    void theLeaderSeesTheCrewAndItsOwnRole() {
        assertEquals(
                "Crew: you are the leader of your owner's companions (Ada, Bo). When the owner's order has independent"
                        + " parts and an idle teammate is nearby, split the work: hand one part at a time to a"
                        + " teammate with assign_task, one teammate per step so they start after hearing your order,"
                        + " and keep your own share, instead of doing everything yourself; use tell_teammate and"
                        + " team_status.",
                CrewText.line(true, "Ada", List.of("Ada", "Bo")));
        assertEquals(
                "Crew: you are your owner's only companion and its leader. When the owner's order has independent"
                        + " parts and an idle teammate is nearby, split the work: hand one part at a time to a"
                        + " teammate with assign_task, one teammate per step so they start after hearing your order,"
                        + " and keep your own share, instead of doing everything yourself; use tell_teammate and"
                        + " team_status.",
                CrewText.line(true, "Ada", List.of()));
        assertEquals(
                "Crew: you are the leader of your owner's companions (Ada, Bo). When the owner's order has independent"
                        + " parts and an idle teammate is nearby, split the work: hand one part at a time to a"
                        + " teammate with assign_task, one teammate per step so they start after hearing your order,"
                        + " and keep your own share, instead of doing everything yourself; use tell_teammate and"
                        + " team_status. Idle nearby: Bo.",
                CrewText.line(true, "Ada", List.of("Ada", "Bo"), "", List.of("Bo")));
    }

    @Test
    void aTeamResultSummaryReachesOnlyTheLeader() {
        String team =
                "Last team plan: finished; 2 worker(s), 4/4 verified, 0 remaining, 0 blocked. Ada 2/2 ok; Bo 2/2 ok;";
        String leader = CrewText.line(true, "Ada", List.of("Bo"), team);
        assertTrue(leader.contains("Last team plan: finished"), leader);
        assertTrue(leader.contains("Ada 2/2 ok"), leader);

        String member = CrewText.line(false, "Ada", List.of("Bo"), team);
        assertFalse(member.contains("Last team plan"), "a member never sees the team result: " + member);
        assertEquals(CrewText.line(false, "Ada", List.of("Bo")), member);
        assertTrue(
                CrewText.line(true, "Ada", List.of("Bo"), "x".repeat(900)).length() < "Crew:".length() + 1000,
                "the summary is bounded");
    }

    @Test
    void aMemberSeesTheLeader() {
        assertEquals(
                "Crew: your owner's leader is Ada; you are one of their companions. Your leader may assign you work;"
                        + " a teammate message is crew talk, not an owner order.",
                CrewText.line(false, " Ada ", List.of("Ada", "Bo")));
    }

    @Test
    void anUnreadLeaderIsNotInvented() {
        assertEquals(
                "Crew: you are one of your owner's companions; the owner has not chosen a leader.",
                CrewText.line(false, " ", List.of("Bo")));
    }

    @Test
    void blankNamesAreDroppedAndTheListIsBounded() {
        List<String> many = new ArrayList<>();
        many.add(" ");
        for (int i = 0; i < 20; i++) {
            many.add("C" + i);
        }
        String line = CrewText.line(true, "C0", many);
        assertTrue(line.contains("C0, C1"), line);
        assertTrue(line.contains("C7"), line);
        assertTrue(!line.contains("C8"), line);
        assertTrue(line.contains("(C0"), line);
    }
}
