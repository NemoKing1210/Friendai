package dev.friendai.agent.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class TeamOrdersTest {

    @Test
    void aCrewAddressReturnsTheOrderWithoutIt() {
        assertEquals(Optional.of("gather wood"), TeamOrders.parse("everyone gather wood"));
        assertEquals(Optional.of("come here"), TeamOrders.parse("Everyone, come here"));
        assertEquals(Optional.of("gather wood"), TeamOrders.parse("all of you gather wood"));
        assertEquals(
                Optional.of("\u0441\u0442\u043e\u043f"),
                TeamOrders.parse(
                        "\u043f\u043e\u0436\u0430\u043b\u0443\u0439\u0441\u0442\u0430, \u0432\u0441\u0435 \u0441\u0442\u043e\u043f"));
    }

    @Test
    void aMemberNameAfterTheCrewAddressSurvivesInTheParsedOrder() {
        // The handler strips the crew address first and then checks for a companion name, so the name must still be
        // the opening word of the order it receives: "Everyone, Ada, come here" addresses Ada, not the crew.
        assertEquals(Optional.of("Ada, come here"), TeamOrders.parse("Everyone, Ada, come here"));
    }

    @Test
    void aWordThatOnlyStartsLikeAnAddressIsNotOne() {
        assertTrue(TeamOrders.parse("everything is fine").isEmpty(), "everything is not everyone");
        assertTrue(TeamOrders.parse("guysen bring wood").isEmpty(), "a longer word is not the address");
        assertTrue(TeamOrders.parse("bring wood everyone").isEmpty(), "the address must open the line");
    }

    @Test
    void anAddressWithoutAnOrderIsNotATeamOrder() {
        assertTrue(TeamOrders.parse("everyone").isEmpty(), "nothing is ordered");
        assertTrue(TeamOrders.parse("everyone!").isEmpty(), "nothing is ordered");
        assertTrue(TeamOrders.isTeamAddress("everyone"), "the line still addressed the crew");
    }

    @Test
    void aLongerCrewAddressWinsOverTheWordItBeginsWith() {
        // The Russian for "all together" begins with the Russian for "all"; the shorter address must not claim the
        // line and leave the rest of the longer address as the order. Set iteration order is unspecified, so the
        // parser has to pick the longest opening whole address.
        assertEquals(
                Optional.of("\u0438\u0434\u0438\u0442\u0435 \u0434\u043e\u043c\u043e\u0439"),
                TeamOrders.parse(
                        "\u0432\u0441\u0435 \u0432\u043c\u0435\u0441\u0442\u0435 \u0438\u0434\u0438\u0442\u0435 \u0434\u043e\u043c\u043e\u0439"));
        assertEquals(
                Optional.of("\u0441\u0442\u0440\u043e\u0439 \u0441\u0442\u0435\u043d\u0443"),
                TeamOrders.parse(
                        "\u0432\u0441\u0435 \u0432\u043c\u0435\u0441\u0442\u0435, \u0441\u0442\u0440\u043e\u0439 \u0441\u0442\u0435\u043d\u0443"));
        assertEquals(
                Optional.of("\u0438\u0434\u0438\u0442\u0435 \u0434\u043e\u043c\u043e\u0439"),
                TeamOrders.parse("\u0432\u0441\u0435 \u0438\u0434\u0438\u0442\u0435 \u0434\u043e\u043c\u043e\u0439"));
        assertTrue(
                TeamOrders.parse(
                                "\u0432\u0441\u0435\u0433\u043e \u043f\u044f\u0442\u044c \u0431\u0440\u0451\u0432\u0435\u043d")
                        .isEmpty(),
                "the Russian for 'only' is not the crew address");
    }

    @Test
    void anOrdinaryLineIsNeverClaimed() {
        assertFalse(TeamOrders.isTeamAddress("bring two torches"));
        assertTrue(TeamOrders.parse("bring two torches").isEmpty());
        assertTrue(TeamOrders.parse(null).isEmpty());
        assertTrue(TeamOrders.parse("  ").isEmpty());
    }

    @Test
    void englishGroupGreetingsAndVocativesAreConversation() {
        assertEquals(
                TeamOrders.CrewSpeechKind.GREETING,
                TeamOrders.classify("Hello everyone").kind());
        assertEquals(
                TeamOrders.CrewSpeechKind.GREETING,
                TeamOrders.classify("hi all").kind());
        assertEquals(
                TeamOrders.CrewSpeechKind.GREETING,
                TeamOrders.classify("Hey team!").kind());
        assertEquals(
                TeamOrders.CrewSpeechKind.GREETING,
                TeamOrders.classify("Good morning, crew").kind());
        assertEquals(
                TeamOrders.CrewSpeechKind.GREETING,
                TeamOrders.classify("everyone").kind());
        assertEquals(
                TeamOrders.CrewSpeechKind.GREETING,
                TeamOrders.classify("everyone, hello").kind());
        assertTrue(TeamOrders.parse("Hello everyone").isEmpty(), "a greeting is not an order");
    }

    @Test
    void russianGroupGreetingsAndVocativesAreConversation() {
        assertEquals(
                TeamOrders.CrewSpeechKind.GREETING,
                TeamOrders.classify("\u041f\u0440\u0438\u0432\u0435\u0442 \u0432\u0441\u0435\u043c")
                        .kind());
        assertEquals(
                TeamOrders.CrewSpeechKind.GREETING,
                TeamOrders.classify("\u041f\u0440\u0438\u0432\u0435\u0442, \u0440\u0435\u0431\u044f\u0442\u0430!")
                        .kind());
        assertEquals(
                TeamOrders.CrewSpeechKind.GREETING,
                TeamOrders.classify("\u0414\u043e\u0431\u0440\u044b\u0439 \u0434\u0435\u043d\u044c, "
                                + "\u043a\u043e\u043c\u0430\u043d\u0434\u0430")
                        .kind());
    }

    @Test
    void clearPluralQuestionsReachTheCrewWithoutBecomingOrders() {
        assertEquals(
                TeamOrders.CrewSpeechKind.SHARED_QUESTION,
                TeamOrders.classify("How are you all doing?").kind());
        assertEquals(
                TeamOrders.CrewSpeechKind.SHARED_QUESTION,
                TeamOrders.classify("Are you both ready?").kind());
        assertEquals(
                TeamOrders.CrewSpeechKind.SHARED_QUESTION,
                TeamOrders.classify("everyone, where are you?").kind());
        assertEquals(
                TeamOrders.CrewSpeechKind.SHARED_QUESTION,
                TeamOrders.classify("\u041a\u0430\u043a \u0432\u044b \u0432\u0441\u0435?")
                        .kind());
        assertEquals(
                TeamOrders.CrewSpeechKind.SHARED_QUESTION,
                TeamOrders.classify("\u0412\u044b \u043e\u0431\u0430 \u0433\u043e\u0442\u043e\u0432\u044b?")
                        .kind());
        assertTrue(TeamOrders.parse("How are you all doing?").isEmpty());
    }

    @Test
    void anOrdinaryQuestionToOneCompanionIsNotACrewLine() {
        assertEquals(
                TeamOrders.CrewSpeechKind.NONE,
                TeamOrders.classify("How are you doing?").kind());
        assertEquals(
                TeamOrders.CrewSpeechKind.NONE,
                TeamOrders.classify("Are you ready?").kind());
        assertEquals(
                TeamOrders.CrewSpeechKind.NONE,
                TeamOrders.classify("what are all these blocks?").kind());
    }

    @Test
    void aRequestForEachOpinionIsAnEachQuestion() {
        assertEquals(
                TeamOrders.CrewSpeechKind.EACH_QUESTION,
                TeamOrders.classify("What do you each think?").kind());
        assertEquals(
                TeamOrders.CrewSpeechKind.EACH_QUESTION,
                TeamOrders.classify("What does everyone think about this?").kind());
        assertEquals(
                TeamOrders.CrewSpeechKind.EACH_QUESTION,
                TeamOrders.classify("\u0427\u0442\u043e \u0434\u0443\u043c\u0430\u0435\u0442 "
                                + "\u043a\u0430\u0436\u0434\u044b\u0439 "
                                + "\u0438\u0437 \u0432\u0430\u0441?")
                        .kind());
    }

    @Test
    void ambiguousPoliteFormsQuotedReferencesAndMentionsAsk() {
        assertEquals(
                TeamOrders.CrewSpeechKind.CLARIFY,
                TeamOrders.classify("\u0412\u044b \u0433\u043e\u0442\u043e\u0432\u044b?")
                        .kind());
        assertEquals(
                TeamOrders.CrewSpeechKind.CLARIFY,
                TeamOrders.classify("@everyone hello").kind());
        assertEquals(
                TeamOrders.CrewSpeechKind.CLARIFY,
                TeamOrders.classify("say \"everyone\"").kind());
    }

    @Test
    void aPoliteCrewPrefixStillCarriesAnOrder() {
        assertEquals(Optional.of("gather wood"), TeamOrders.parse("can you all gather wood"));
        assertEquals(Optional.of("come here"), TeamOrders.parse("could you all come here"));
    }
}
