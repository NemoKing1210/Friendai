package dev.friendai.features.social;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SocialMemorySaveTest {
    @Test
    void encodeDecodeKeepsRaisedOrderAndTasteWeights() {
        List<String> raised = List.of("first subject", "second subject", "third subject");
        Map<String, Integer> taste = new LinkedHashMap<>();
        taste.put("second subject", 3);
        taste.put("first subject", 1);
        String encoded = new SocialMemorySave(raised, taste).encode();
        SocialMemorySave decoded = SocialMemorySave.decode(encoded).orElseThrow();
        assertEquals(raised, decoded.raised());
        assertEquals(taste, decoded.taste());
    }

    @Test
    void quietPreferenceRoundTripsAndOldRecordsDefaultToConversation() {
        var quiet = new SocialMemorySave(List.of("a subject"), Map.of("a subject", 2), false);
        assertEquals(quiet, SocialMemorySave.decode(quiet.encode()).orElseThrow());

        var old = SocialMemorySave.decode("{\"raised\":[],\"taste\":{}}").orElseThrow();
        assertTrue(old.routineSpeech());
        assertTrue(SocialMemorySave.decode("{\"raised\":[],\"taste\":{},\"routineSpeech\":1}")
                .isEmpty());
    }

    @Test
    void teammatePairBondsRoundTripAndOldRecordsStartEmpty() {
        TeammateBonds bonds = new TeammateBonds();
        var a = dev.friendai.foundation.companion.CompanionId.create();
        var b = dev.friendai.foundation.companion.CompanionId.create();
        bonds.credit(a, b, "handoff:1", "received a handoff", 4, 2);
        SocialMemorySave saved =
                new SocialMemorySave(List.of("a subject"), Map.of("a subject", 1), true, bonds.snapshot());

        SocialMemorySave decoded = SocialMemorySave.decode(saved.encode()).orElseThrow();

        assertEquals(saved, decoded);
        TeammateBonds restored = new TeammateBonds(decoded.teammates());
        assertEquals(4, restored.score(a, b));
        assertFalse(restored.credit(a, b, "handoff:1", "received a handoff", 4, 2));
        assertTrue(SocialMemorySave.decode("{\"raised\":[],\"taste\":{}}")
                .orElseThrow()
                .teammates()
                .isEmpty());
        assertTrue(SocialMemorySave.decode(
                        "{\"raised\":[],\"taste\":{},\"teammates\":{\"k\":{\"points\":-1,\"day\":0,\"awarded\":0,\"reasons\":[],\"receipts\":[]}}}")
                .isEmpty());
    }

    @Test
    void unknownFieldsAreIgnoredRatherThanRejected() {
        String saved = "{\"raised\":[\"a subject\"],\"taste\":{\"a subject\":2},\"future\":{\"x\":[1,2]}}";
        SocialMemorySave decoded = SocialMemorySave.decode(saved).orElseThrow();
        assertEquals(List.of("a subject"), decoded.raised());
        assertEquals(Map.of("a subject", 2), decoded.taste());
    }

    @Test
    void brokenOrMissingTextIsEmptyInsteadOfThrowing() {
        String oversized = "x".repeat(SocialMemorySave.MAX_INPUT + 1);
        assertTrue(SocialMemorySave.decode(null).isEmpty());
        assertTrue(SocialMemorySave.decode("").isEmpty());
        assertTrue(SocialMemorySave.decode("{").isEmpty());
        assertTrue(SocialMemorySave.decode("[]").isEmpty());
        assertTrue(SocialMemorySave.decode("{\"raised\":[1]}").isEmpty());
        assertTrue(SocialMemorySave.decode("{\"raised\":[\"   \"]}").isEmpty());
        assertTrue(SocialMemorySave.decode("{\"taste\":{\"a\":\"heavy\"}}").isEmpty());
        assertTrue(SocialMemorySave.decode(oversized).isEmpty());
    }

    @Test
    void onlyTheBoundedNumberOfEntriesAndKnownValuesDecode() {
        List<String> tooManyRaised = new ArrayList<>();
        for (int i = 0; i <= SocialMemorySave.MAX_RAISED; i++) {
            tooManyRaised.add("subject " + i);
        }
        String overRing = encode(tooManyRaised, Map.of());
        String repeated = encode(List.of("twice", "twice"), Map.of());

        Map<String, Integer> tooManyWeights = new LinkedHashMap<>();
        for (int i = 0; i <= SocialMemorySave.MAX_TASTE; i++) {
            tooManyWeights.put("liked " + i, 1);
        }
        String overTaste = encode(List.of(), tooManyWeights);
        String unanswered = encode(List.of(), Map.of("never answered", 0));
        String tooHeavy = encode(List.of(), Map.of("loved", SocialMemorySave.MAX_WEIGHT + 1));
        String tooLong = encode(List.of("x".repeat(SocialMemorySave.MAX_TOPIC_CHARS + 1)), Map.of());

        assertTrue(SocialMemorySave.decode(overRing).isEmpty());
        assertTrue(SocialMemorySave.decode(repeated).isEmpty());
        assertTrue(SocialMemorySave.decode(overTaste).isEmpty());
        assertTrue(SocialMemorySave.decode(tooLong).isEmpty());
        // A numeric weight outside the accepted range is clamped, not a reason to lose the raised ring beside it.
        assertEquals(
                Map.of("never answered", 1),
                SocialMemorySave.decode(unanswered).orElseThrow().taste());
        assertEquals(
                Map.of("loved", SocialMemorySave.MAX_WEIGHT),
                SocialMemorySave.decode(tooHeavy).orElseThrow().taste());
    }

    @Test
    void aRestoredRingAndTasteBehaveLikeTheLiveOnes() {
        TopicRing ring = new TopicRing();
        TopicTaste taste = new TopicTaste();
        ring.remember("Mining deeper next time?");
        ring.remember("The trees by the river");
        taste.answered("Mining deeper next time?");
        taste.answered("Mining deeper next time?");

        String encoded = new SocialMemorySave(ring.entries(), taste.weights()).encode();
        SocialMemorySave decoded = SocialMemorySave.decode(encoded).orElseThrow();
        TopicRing restoredRing = TopicRing.of(decoded.raised());
        TopicTaste restoredTaste = TopicTaste.of(decoded.taste());

        assertFalse(restoredRing.allows("  mining deeper NEXT time? "));
        assertEquals(2, restoredRing.size());
        assertEquals(1, restoredTaste.weight("mining deeper next time?"));
        String best = restoredTaste.best(List.of("The trees by the river", "Mining deeper next time?"));
        assertEquals("Mining deeper next time?", best);
        assertNull(restoredTaste.best(List.of("The trees by the river")));
    }

    @Test
    void aMaxBoundsRecordEncodesWithinWhatDecodeAccepts() {
        List<String> raised = new java.util.ArrayList<>();
        for (int i = 0; i < SocialMemorySave.MAX_RAISED; i++) {
            raised.add(("t" + i + ":" + "x".repeat(SocialMemorySave.MAX_TOPIC_CHARS))
                    .substring(0, SocialMemorySave.MAX_TOPIC_CHARS));
        }
        Map<String, Integer> taste = new LinkedHashMap<>();
        for (int i = 0; i < SocialMemorySave.MAX_TASTE; i++) {
            taste.put(
                    ("w" + i + ":" + "y".repeat(SocialMemorySave.MAX_TOPIC_CHARS))
                            .substring(0, SocialMemorySave.MAX_TOPIC_CHARS),
                    SocialMemorySave.MAX_WEIGHT);
        }
        String encoded = new SocialMemorySave(raised, taste).encode();

        assertTrue(encoded.length() <= 32 * 1024, "a max-bounds record must fit the decode cap: " + encoded.length());
        assertTrue(SocialMemorySave.decode(encoded).isPresent(), "an encoded max record must decode");
    }

    private static String encode(List<String> raised, Map<String, Integer> taste) {
        return new SocialMemorySave(raised, taste).encode();
    }
}
