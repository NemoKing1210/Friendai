package dev.friendai.agent.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LocalControlIntentsTest {
    @Test
    void matchesShortAddressedControlPhrasesAndStripsNameOrPrefix() {
        assertEquals(
                LocalControlIntents.Intent.STOP,
                LocalControlIntents.parse("stop", "Ada", null).orElseThrow());
        assertEquals(
                LocalControlIntents.Intent.FOLLOW,
                LocalControlIntents.parse("@Ada, follow me!", "Ada", "@").orElseThrow());
        assertEquals(
                LocalControlIntents.Intent.STAY,
                LocalControlIntents.parse("Ada stay here", "Ada", null).orElseThrow());
        assertEquals(
                LocalControlIntents.Intent.COME,
                LocalControlIntents.parse("come here.", "Ada", null).orElseThrow());
        assertEquals(
                LocalControlIntents.Intent.SLEEP,
                LocalControlIntents.parse("иди спать", "Ada", null).orElseThrow());
        assertEquals(
                LocalControlIntents.Intent.WHERE,
                LocalControlIntents.parse("where are you", "Ada", null).orElseThrow());
        assertEquals(
                LocalControlIntents.Intent.CAPABILITIES,
                LocalControlIntents.parse("what can you do?", "Ada", null).orElseThrow());
        assertEquals(
                LocalControlIntents.Intent.STATUS,
                LocalControlIntents.parse("what are you doing?", "Ada", null).orElseThrow());
        assertEquals(
                LocalControlIntents.Intent.GOING,
                LocalControlIntents.parse("where are you going?", "Ada", null).orElseThrow());
        assertEquals(
                LocalControlIntents.Intent.CAPABILITIES,
                LocalControlIntents.parse("Ada, что ты умеешь?", "Ada", null).orElseThrow());
        assertEquals(9, LocalControlIntents.intents().size());
    }

    @Test
    void rejectsNegationOtherSubjectMultiClauseAndOpenDialogue() {
        assertTrue(LocalControlIntents.parse("don't stop", "Ada", null).isEmpty());
        assertTrue(LocalControlIntents.parse("do not follow me", "Ada", null).isEmpty());
        assertTrue(LocalControlIntents.parse("не стой", "Ada", null).isEmpty());
        assertTrue(LocalControlIntents.parse("tell him to stop", "Ada", null).isEmpty());
        assertTrue(LocalControlIntents.parse("stop and come here", "Ada", null).isEmpty());
        assertTrue(LocalControlIntents.parse("stop, then follow", "Ada", null).isEmpty());
        assertTrue(LocalControlIntents.parse("could you please explain why you stopped earlier", "Ada", null)
                .isEmpty());
        assertTrue(LocalControlIntents.parse("", "Ada", null).isEmpty());
        assertTrue(LocalControlIntents.parse("where are you?", "Ada", null).isEmpty(), "questions stay with the model");
        assertTrue(LocalControlIntents.parse("what do you think about this build", "Ada", null)
                .isEmpty());
        assertTrue(
                LocalControlIntents.parse("\"what can you do?\"", "Ada", null).isEmpty());
        assertTrue(LocalControlIntents.parse("what can you do and where are you going", "Ada", null)
                .isEmpty());
        assertTrue(LocalControlIntents.parse("what are you doing, then following", "Ada", null)
                .isEmpty());
        assertTrue(LocalControlIntents.parse("what are you doing?", "Ada", null).isPresent());
        assertTrue(LocalControlIntents.parse("what are you doing? stop", "Ada", null)
                .isEmpty());
    }
}
