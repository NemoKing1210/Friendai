package dev.friendai.features.social;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * A reaction to the raised subject is engagement, a request to drop it is a refusal, and an unrelated order in the
 * window teaches nothing about the subject.
 */
class SocialRelevanceTest {
    private static final String SUBJECT = "What would you like to build next?";

    @Test
    void aSharedWordIsEngagement() {
        assertEquals(SocialRelevance.Response.ENGAGED, SocialRelevance.response("let us build a big house", SUBJECT));
    }

    @Test
    void anAffirmativeIsEngagement() {
        assertEquals(SocialRelevance.Response.ENGAGED, SocialRelevance.response("yes please", "Tell me a story?"));
    }

    @Test
    void anUnrelatedWorkOrderIsNotEngagement() {
        // The classic failure: a joke is offered, and the owner answers with an unrelated mining order.
        assertEquals(
                SocialRelevance.Response.UNRELATED,
                SocialRelevance.response("stop chatting and mine some coal near the base", "Shall I tell you a joke?"));
    }

    @Test
    void anExplicitRefusalIsRejection() {
        assertEquals(
                SocialRelevance.Response.REJECTED,
                SocialRelevance.response("not now, later", "Shall I tell you a joke?"));
        assertEquals(
                SocialRelevance.Response.REJECTED, SocialRelevance.response("хватит болтать", "Рассказать анекдот?"));
    }

    @Test
    void contractionsAndMultiWordRefusalsAreNotCreditedAsTaste() {
        assertEquals(
                SocialRelevance.Response.REJECTED,
                SocialRelevance.response("I don't want to talk about jokes now", "Shall I tell you a joke?"));
        assertEquals(
                SocialRelevance.Response.REJECTED,
                SocialRelevance.response("no thanks, not interested in that story", "Tell me a story?"));
        assertEquals(
                SocialRelevance.Response.REJECTED,
                SocialRelevance.response("Не хочу об этом говорить", "Рассказать анекдот?"));
    }

    @Test
    void silenceYieldsNothing() {
        assertEquals(SocialRelevance.Response.UNRELATED, SocialRelevance.response("", SUBJECT));
        assertEquals(SocialRelevance.Response.UNRELATED, SocialRelevance.response(null, SUBJECT));
    }

    @Test
    void aMentionIsSeenEvenWithoutTheQuestionForm() {
        assertEquals(true, SocialRelevance.mentions("let's build a house tomorrow", SUBJECT));
        assertEquals(false, SocialRelevance.mentions("mine the coal here", SUBJECT));
    }
}
