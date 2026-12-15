package dev.friendai.agent.perception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CrewTextTest {

    @Test
    void theLeaderSeesTheCrewAndItsOwnRole() {
        assertEquals(
                "Crew: you are the leader of your owner's companions (Ada, Bo). You may hand queued work to a"
                        + " teammate with assign_task and send a short message with tell_teammate.",
                CrewText.line(true, "Ada", List.of("Ada", "Bo")));
        assertEquals(
                "Crew: you are your owner's only companion and its leader. You may hand queued work to a teammate"
                        + " with assign_task and send a short message with tell_teammate.",
                CrewText.line(true, "Ada", List.of()));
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
