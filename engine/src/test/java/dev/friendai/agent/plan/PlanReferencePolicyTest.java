package dev.friendai.agent.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PlanReferencePolicyTest {

    @Test
    void aReferenceNothingGroundsMustBeQuestioned() {
        assertTrue(PlanReferencePolicy.unresolved("build the second version there", "", false, false, false));
        assertTrue(PlanReferencePolicy.unresolved("Put it over there", "", false, false, false));
        assertTrue(PlanReferencePolicy.unresolved("make that one", "", false, false, false));
    }

    @Test
    void unrelatedChatterDoesNotGroundAReference() {
        assertTrue(PlanReferencePolicy.unresolved(
                "build the second version there", "hello, how are you today?", false, false, false));
        assertTrue(PlanReferencePolicy.unresolved("make that one", "the weather is nice", false, false, false));
        assertFalse(PlanReferencePolicy.unresolved("bring me 32 oak planks", "hello there", false, false, false));
    }

    @Test
    void explicitEarlierAlternativesGroundAnOrdinal() {
        assertFalse(PlanReferencePolicy.unresolved(
                "build the second one", "we can use oak or spruce", false, false, false));
        assertFalse(PlanReferencePolicy.unresolved(
                "build the second one", "the first version was too flat", false, false, false));
        assertTrue(
                PlanReferencePolicy.unresolved("build the second one", "build the second one", false, false, false),
                "the line cannot ground itself");
    }

    @Test
    void aDemonstrativeNeedsTheDiscussedNoun() {
        assertFalse(PlanReferencePolicy.unresolved(
                "use that design", "the design with the flat roof", false, false, false));
        assertTrue(PlanReferencePolicy.unresolved("use that design", "hello there", false, false, false));
    }

    @Test
    void aLocationNeedsAMatchingPlaceOrARealAim() {
        assertFalse(PlanReferencePolicy.unresolved("build over there", "", false, true, false), "matching place");
        assertFalse(PlanReferencePolicy.unresolved("build over there", "", false, false, true), "aimed target");
        assertTrue(PlanReferencePolicy.unresolved("build over there", "unrelated chat", false, false, false));
    }

    @Test
    void everyReferenceInTheLineNeedsItsOwnEvidence() {
        // The alternatives settle "the second", but nothing says where "there" is.
        assertTrue(PlanReferencePolicy.unresolved(
                "build the second version over there", "oak or spruce", false, false, false));
        // The place settles "there", but nothing says which version "the second" means.
        assertTrue(PlanReferencePolicy.unresolved(
                "build the second version over there", "unrelated chat", false, true, false));
        assertEquals(
                2,
                PlanReferencePolicy.kinds("build the second version over there").size());
    }

    @Test
    void aMemoryHitOrARealAimGroundsAnyReference() {
        String order = "build the second version there";
        assertFalse(PlanReferencePolicy.unresolved(order, "", true, false, false), "remembered");
        assertFalse(PlanReferencePolicy.unresolved(order, "", false, false, true), "pointed target");
    }

    @Test
    void matchingIsCaseAndPunctuationInsensitive() {
        assertTrue(PlanReferencePolicy.hasReference("Build the SECOND version, please."));
        assertTrue(PlanReferencePolicy.hasReference("\"That design\" again"));
        assertFalse(PlanReferencePolicy.hasReference("secondly, gather wood"));
    }

    @Test
    void russianReferencesAreRecognisedTheSameWay() {
        assertTrue(PlanReferencePolicy.unresolved("построй тот же дом", "", false, false, false));
        assertTrue(PlanReferencePolicy.unresolved("иди туда же, там строй", "", false, false, false));
        assertFalse(
                PlanReferencePolicy.unresolved("построй тот же дом", "первый дом или второй дом", false, false, false));
        assertFalse(PlanReferencePolicy.unresolved("принеси 32 доски", "", false, false, false));
    }
}
