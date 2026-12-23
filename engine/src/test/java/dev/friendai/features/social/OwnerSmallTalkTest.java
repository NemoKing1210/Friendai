package dev.friendai.features.social;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class OwnerSmallTalkTest {
    private static List<OwnerSmallTalk.Opener> openersOfKind(
            List<OwnerSmallTalk.Opener> openers, OwnerConversation.Kind kind) {
        return openers.stream().filter(opener -> opener.kind() == kind).toList();
    }

    @Test
    void withoutActivityOrItemsNoTipOrQuestionIsOffered() {
        OwnerSmallTalk.Facts idle = new OwnerSmallTalk.Facts("", false, false, "", "", "", false);
        List<OwnerSmallTalk.Opener> openers = OwnerSmallTalk.candidates(idle);
        assertTrue(openersOfKind(openers, OwnerConversation.Kind.USEFUL_TIP).isEmpty());
        assertTrue(openersOfKind(openers, OwnerConversation.Kind.QUESTION).isEmpty());
        OwnerSmallTalk.Opener joke = openersOfKind(openers, OwnerConversation.Kind.LIGHT_JOKE_OR_STORY)
                .getFirst();
        assertTrue(
                joke.candidate().text().contains("claim no memory or place"),
                "a playful line must not claim shared experience");
        assertTrue(openersOfKind(openers, OwnerConversation.Kind.SMALL_OBSERVATION).stream()
                .anyMatch(opener -> opener.candidate().text().contains("day")));
        assertTrue(OwnerSmallTalk.candidates(null).isEmpty());
    }

    @Test
    void sceneFactsGroundObservationAndRemarkOnly() {
        OwnerSmallTalk.Facts facts = new OwnerSmallTalk.Facts("plains", true, true, "overworld", "", "", false);
        List<OwnerSmallTalk.Opener> openers = OwnerSmallTalk.candidates(facts);

        String observation = openersOfKind(openers, OwnerConversation.Kind.SMALL_OBSERVATION)
                .getFirst()
                .candidate()
                .text();
        assertTrue(observation.contains("plains biome"), observation);
        assertTrue(observation.contains("night"), observation);
        assertTrue(observation.contains("raining"), observation);
        assertTrue(observation.contains("in overworld"), observation);

        String remark = openersOfKind(openers, OwnerConversation.Kind.CASUAL_REMARK)
                .getFirst()
                .candidate()
                .text();
        assertTrue(remark.contains("plains biome"), remark);
        assertFalse(remark.contains("day"), "the night flag must not also claim day: " + remark);
        assertTrue(openersOfKind(openers, OwnerConversation.Kind.USEFUL_TIP).isEmpty());
        assertTrue(openersOfKind(openers, OwnerConversation.Kind.QUESTION).isEmpty());
    }

    @Test
    void activityAndCarriedFactsGroundTipsQuestionsAndPlayfulLines() {
        OwnerSmallTalk.Facts facts =
                new OwnerSmallTalk.Facts("forest", false, false, "overworld", "mine blocks", "oak log", true);
        List<OwnerSmallTalk.Opener> openers = OwnerSmallTalk.candidates(facts);

        OwnerSmallTalk.Opener tip = openersOfKind(openers, OwnerConversation.Kind.USEFUL_TIP).stream()
                .filter(opener -> opener.candidate().id().equals("open:tip:activity"))
                .findFirst()
                .orElseThrow();
        assertTrue(
                tip.candidate().text().contains("mine blocks"), tip.candidate().text());

        OwnerSmallTalk.Opener carriedTip = openersOfKind(openers, OwnerConversation.Kind.USEFUL_TIP).stream()
                .filter(opener -> opener.candidate().id().equals("open:tip:carried"))
                .findFirst()
                .orElseThrow();
        assertTrue(
                carriedTip.candidate().text().contains("oak log"),
                carriedTip.candidate().text());

        OwnerSmallTalk.Opener question =
                openersOfKind(openers, OwnerConversation.Kind.QUESTION).getFirst();
        assertTrue(question.candidate().asks(), "a question candidate must carry the question flag");
        assertTrue(
                question.candidate().text().contains("mine blocks"),
                question.candidate().text());

        OwnerSmallTalk.Opener joke = openersOfKind(openers, OwnerConversation.Kind.LIGHT_JOKE_OR_STORY)
                .getFirst();
        assertTrue(
                joke.candidate().text().contains("mine blocks"),
                joke.candidate().text());
        assertTrue(
                joke.candidate().text().contains("claim no memory or place"),
                joke.candidate().text());

        for (OwnerSmallTalk.Opener opener : openers) {
            assertTrue(
                    opener.candidate().text().length() <= TopicBank.MAX_LENGTH,
                    "descriptor too long: " + opener.candidate().text());
            assertFalse(opener.candidate().id().isEmpty());
        }
    }

    @Test
    void freeTimeIsGroundedOnlyForRemarksNotForTipsOrQuestions() {
        OwnerSmallTalk.Facts facts = new OwnerSmallTalk.Facts("", false, false, "overworld", "", "", true);
        List<OwnerSmallTalk.Opener> openers = OwnerSmallTalk.candidates(facts);
        assertTrue(openersOfKind(openers, OwnerConversation.Kind.USEFUL_TIP).isEmpty());
        assertTrue(openersOfKind(openers, OwnerConversation.Kind.QUESTION).isEmpty());
        assertTrue(openersOfKind(openers, OwnerConversation.Kind.CASUAL_REMARK).stream()
                .anyMatch(opener -> opener.candidate().text().contains("free time")));
    }

    @Test
    void longOrMessyFieldsStayBoundedAndReadable() {
        OwnerSmallTalk.Facts facts = new OwnerSmallTalk.Facts(
                "  MUSHROOM_FIELDS_with_an_extremely_long_suffix  ",
                false,
                false,
                "the_nether",
                "craft   oak_stairs_with_a_very_long_tool_name",
                "very_long_item_identifier_that_exceeds_every_bound",
                false);
        assertEquals("mushroom fields with an", facts.biome());
        assertTrue(!facts.activity().isEmpty() && facts.activity().length() <= OwnerSmallTalk.MAX_FIELD_CHARS);
        for (OwnerSmallTalk.Opener opener : OwnerSmallTalk.candidates(facts)) {
            assertTrue(opener.candidate().text().length() <= TopicBank.MAX_LENGTH);
            assertFalse(
                    opener.candidate().text().contains("_"), opener.candidate().text());
            assertFalse(
                    opener.candidate().text().contains("  "), opener.candidate().text());
        }
    }
}
