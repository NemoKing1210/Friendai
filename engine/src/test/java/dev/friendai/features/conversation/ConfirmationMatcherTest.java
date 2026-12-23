package dev.friendai.features.conversation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.conversation.ConfirmationMatcher.Answer;
import org.junit.jupiter.api.Test;

class ConfirmationMatcherTest {
    private static final String NAME = "Friendai";

    private static Answer match(String text) {
        return ConfirmationMatcher.match(text, NAME);
    }

    @Test
    void englishYes() {
        for (String text : new String[] {"yes", "Yeah", "OK", "confirm", "do it"}) {
            assertEquals(Answer.YES, match(text), text);
        }
    }

    @Test
    void russianYes() {
        for (String text : new String[] {"да", "Ага", "конечно", "подтверждаю", "давай"}) {
            assertEquals(Answer.YES, match(text), text);
        }
    }

    @Test
    void englishNo() {
        for (String text : new String[] {"no", "Nope", "cancel", "don't", "do not"}) {
            assertEquals(Answer.NO, match(text), text);
        }
    }

    @Test
    void russianNo() {
        for (String text : new String[] {"нет", "отмена", "не надо"}) {
            assertEquals(Answer.NO, match(text), text);
        }
    }

    @Test
    void leadingNameAndPunctuation() {
        assertEquals(Answer.YES, match("Friendai, да."));
        assertEquals(Answer.NO, match("friendai: нет!"));
    }

    @Test
    void chatPrefixAndName() {
        assertEquals(Answer.YES, ConfirmationMatcher.match("@ да", NAME, "@"));
        assertEquals(Answer.NO, ConfirmationMatcher.match("@Friendai, нет.", NAME, "@"));
        assertEquals(Answer.YES, ConfirmationMatcher.match("да", NAME, "@"));
    }

    @Test
    void sentencesAreNone() {
        assertEquals(Answer.NONE, match("да, и принеси дерево"));
        assertEquals(Answer.NONE, match("yes please bring wood"));
    }

    @Test
    void conversationRecognizesConfirmationsWithoutTranscribedPunctuation() {
        assertTrue(ConfirmationMatcher.startsWithAnswer("yes do that"));
        assertTrue(ConfirmationMatcher.startsWithAnswer("нет, не это"));
        assertFalse(ConfirmationMatcher.startsWithAnswer("what are you doing?"));
    }

    @Test
    void emptyIsNone() {
        assertEquals(Answer.NONE, match(""));
        assertEquals(Answer.NONE, match("   "));
        assertEquals(Answer.NONE, match(null));
    }
}
