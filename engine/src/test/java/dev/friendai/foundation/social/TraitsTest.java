package dev.friendai.foundation.social;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TraitsTest {
    @Test
    void aStepRaisesOneTraitAndNeverPastTheCap() {
        Traits traits = Traits.NEUTRAL.step(Traits.Kind.WARMTH);
        assertEquals(1, traits.of(Traits.Kind.WARMTH));
        assertEquals(0, traits.of(Traits.Kind.HUMOUR));
        for (int i = 0; i < 10; i++) {
            traits = traits.step(Traits.Kind.WARMTH);
        }
        assertEquals(Traits.MAX, traits.of(Traits.Kind.WARMTH));
    }

    @Test
    void theNextStepAlwaysGrowsTheSmallestTrait() {
        Traits uneven = new Traits(3, 1, 2, 0, 1);
        assertEquals(Traits.Kind.ENERGY, uneven.next());
        assertEquals(Traits.Kind.HUMOUR, Traits.NEUTRAL.next());
    }

    @Test
    void aDropReturnsTheTraitToNeutralImmediately() {
        Traits traits = new Traits(2, 1, 0, 0, 0).drop(Traits.Kind.HUMOUR);
        assertEquals(0, traits.of(Traits.Kind.HUMOUR));
        assertEquals(1, traits.of(Traits.Kind.WARMTH));
    }

    @Test
    void theToneLineIsEmptyAtNeutralAndCarriesNoNumbers() {
        assertEquals("", Traits.NEUTRAL.toneLine());
        String line = new Traits(3, 1, 0, 0, 0).toneLine();
        assertTrue(line.contains("humour"), line);
        assertTrue(line.chars().noneMatch(Character::isDigit), "no score may reach the prompt: " + line);
    }

    @Test
    void aCorruptValueIsClampedOnConstruction() {
        assertEquals(0, new Traits(-5, 99, 0, 0, 0).of(Traits.Kind.HUMOUR));
        assertEquals(Traits.MAX, new Traits(-5, 99, 0, 0, 0).of(Traits.Kind.WARMTH));
    }

    @Test
    void aRejectedTraitIsDroppedAtOnceAndNeverChosenAgain() {
        Traits drifted = new Traits(2, 1, 0, 0, 0);
        Traits dropped = drifted.drop(Traits.Kind.HUMOUR);
        assertEquals(0, dropped.of(Traits.Kind.HUMOUR), "a rejected trait drops at once");

        var rejected = java.util.Set.of(Traits.Kind.HUMOUR);
        for (int i = 0; i < 8; i++) {
            var next = dropped.nextAllowed(rejected);
            assertTrue(next.isPresent(), "other traits may still grow");
            assertFalse(next.get() == Traits.Kind.HUMOUR, "a rejected trait is never chosen again");
            dropped = dropped.step(next.get());
        }
    }

    @Test
    void droppingEverythingReturnsToNeutral() {
        Traits drifted = new Traits(3, 2, 1, 1, 3);
        assertEquals(Traits.NEUTRAL, drifted.dropAll());
        assertTrue(drifted.dropAll().toneLine().isEmpty());
    }

    @Test
    void generatedCompanionsGetDistinctStableModestStartingTemperaments() {
        var a = dev.friendai.foundation.companion.CompanionId.create();
        var b = dev.friendai.foundation.companion.CompanionId.create();
        var c = dev.friendai.foundation.companion.CompanionId.create();
        Traits ta = Traits.initialFor(a, 0);
        Traits tb = Traits.initialFor(b, 1);
        Traits tc = Traits.initialFor(c, 2);
        assertFalse(ta.neutral());
        assertFalse(ta.equals(tb) || tb.equals(tc) || ta.equals(tc), "siblings differ: " + ta + tb + tc);
        assertEquals(ta, Traits.initialFor(a, 0), "stable across reload and rename");
        for (Traits t : new Traits[] {ta, tb, tc}) {
            int sum = 0;
            for (Traits.Kind kind : Traits.Kind.values()) sum += t.of(kind);
            assertTrue(sum <= 2, "modest: " + t);
        }
        assertEquals(Traits.initialFor(a, 0), Traits.initialFor(a, 12), "order wraps stably");
    }

    @Test
    void anAdaptationBatchDropsRejectedMannersAndGrowsAtMostOneTrait() {
        Traits adaptive = new Traits(2, 1, 0, 0, 1);
        Traits dropped = adaptive.adapt(java.util.Set.of(), java.util.List.of(Traits.Kind.HUMOUR), java.util.List.of());
        assertEquals(0, dropped.of(Traits.Kind.HUMOUR), "a softened manner drops at once");
        Traits rejected = adaptive.adapt(
                java.util.Set.of(Traits.Kind.TEASING), java.util.List.of(), java.util.List.of(Traits.Kind.TEASING));
        assertEquals(0, rejected.of(Traits.Kind.TEASING), "a rejected manner never grows");
        Traits grown = Traits.NEUTRAL.adapt(
                java.util.Set.of(), java.util.List.of(), java.util.List.of(Traits.Kind.WARMTH, Traits.Kind.CURIOSITY));
        assertEquals(1, grown.of(Traits.Kind.WARMTH), "the first requested trait grows");
        assertEquals(0, grown.of(Traits.Kind.CURIOSITY), "a batch grows at most one trait");
        Traits capped = new Traits(Traits.MAX, 0, 0, 0, 0)
                .adapt(
                        java.util.Set.of(),
                        java.util.List.of(),
                        java.util.List.of(Traits.Kind.HUMOUR, Traits.Kind.ENERGY));
        assertEquals(1, capped.of(Traits.Kind.ENERGY), "a full trait lets the next request grow once");
        assertEquals(Traits.MAX, capped.of(Traits.Kind.HUMOUR));
    }

    @Test
    void nothingMayGrowWhenEveryTraitIsRejected() {
        assertTrue(Traits.NEUTRAL
                .nextAllowed(java.util.EnumSet.allOf(Traits.Kind.class))
                .isEmpty());
    }
}
