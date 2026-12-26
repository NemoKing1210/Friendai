package dev.friendai.agent.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class BoatCruiseIntentsTest {
    private static BoatCruiseIntents.Command parse(String text) {
        return BoatCruiseIntents.parse(text, "Mira", "@").orElseThrow();
    }

    @Test
    void parsesShortSteeringCommands() {
        assertEquals(new BoatCruiseIntents.Command(BoatCruiseIntents.Type.LEFT, 15), parse("@ left"));
        assertEquals(new BoatCruiseIntents.Command(BoatCruiseIntents.Type.LEFT, 30), parse("left 30"));
        assertEquals(new BoatCruiseIntents.Command(BoatCruiseIntents.Type.LEFT, 30), parse("Mira, left 30 degrees"));
        assertEquals(new BoatCruiseIntents.Command(BoatCruiseIntents.Type.RIGHT, 20), parse("@ turn right 20 deg"));
        assertEquals(new BoatCruiseIntents.Command(BoatCruiseIntents.Type.HARD_LEFT, 45), parse("hard left"));
        assertEquals(new BoatCruiseIntents.Command(BoatCruiseIntents.Type.HARD_RIGHT, 45), parse("@ hard right"));
        assertEquals(
                new BoatCruiseIntents.Command(BoatCruiseIntents.Type.FOLLOW_COAST, 3), parse("@ follow this coast"));
        assertEquals(
                new BoatCruiseIntents.Command(BoatCruiseIntents.Type.FOLLOW_COAST, 2),
                parse("follow the coast at offset 2"));
        assertEquals(new BoatCruiseIntents.Command(BoatCruiseIntents.Type.PAUSE, 0), parse("@ pause"));
        assertEquals(new BoatCruiseIntents.Command(BoatCruiseIntents.Type.CONTINUE, 0), parse("Mira continue"));
        assertEquals(new BoatCruiseIntents.Command(BoatCruiseIntents.Type.DOCK, 0), parse("@ dock here"));
    }

    @Test
    void leavesAmbiguousMultiClauseAndQuestionLinesToTheModel() {
        assertTrue(
                BoatCruiseIntents.parse("@ left and right maybe", "Mira", "@").isEmpty());
        assertTrue(BoatCruiseIntents.parse("what is left to do?", "Mira", "@").isEmpty());
        assertTrue(BoatCruiseIntents.parse("@ follow this coast at offset 20", "Mira", "@")
                .isEmpty());
        assertTrue(BoatCruiseIntents.parse("@ don't turn left", "Mira", "@").isEmpty());
        assertTrue(BoatCruiseIntents.parse("@ turn toward the village please", "Mira", "@")
                .isEmpty());
    }
}
