package dev.friendai.features.speech;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class VoiceUncertaintyTest {
    private static final Set<String> IDS = Set.of(
            "minecraft:iron_ore", "minecraft:iron_ingot", "minecraft:gold_ore", "minecraft:coal", "minecraft:oak_log");

    @Test
    void aWordThatCouldBeTwoItemsIsAmbiguous() {
        // "iro" is one edit from neither exactly, but "iron" is a prefix shared by iron_ore and iron_ingot via the
        // fuzzy rule only when the words match; use a real ambiguity: "ore" names no item, but "gold" vs "coal" are
        // distinct items — a genuine ambiguity is a word one edit from two different names.
        // "irn" is one edit ("o" deleted) from "iron" (both iron items)
        var ambiguity = VoiceUncertainty.ambiguousItem("mine one irn ingot now", IDS);
        assertTrue(ambiguity.isPresent(), "a near-miss shared by two items is ambiguous");
        assertTrue(ambiguity.get().candidates().size() >= 2, ambiguity.toString());
    }

    @Test
    void aWordThatNamesExactlyOneItemIsNotAmbiguous() {
        // "coal" and "oak" each belong to exactly one item here.
        assertFalse(VoiceUncertainty.ambiguousItem("get some coal please", IDS).isPresent());
        assertFalse(VoiceUncertainty.ambiguousItem("mine oak log", IDS).isPresent());
    }

    @Test
    void aLineWithNoItemWordIsNeverAmbiguous() {
        assertFalse(VoiceUncertainty.ambiguousItem("come here now", IDS).isPresent());
        assertFalse(VoiceUncertainty.ambiguousItem("", IDS).isPresent());
        assertFalse(VoiceUncertainty.ambiguousItem(null, IDS).isPresent());
        assertFalse(VoiceUncertainty.ambiguousItem("mine coal", Set.of()).isPresent());
    }

    @Test
    void theQuestionOffersTheTwoShortNamesAndAWayOut() {
        var ambiguity =
                new VoiceUncertainty.Ambiguity("irn", java.util.List.of("minecraft:iron_ore", "minecraft:iron_ingot"));
        String question = VoiceUncertainty.question(ambiguity);
        assertTrue(question.contains("iron ore"), question);
        assertTrue(question.contains("iron ingot"), question);
        assertTrue(question.contains("type it"), question);
    }

    @Test
    void oneEditMatchesOnlyASingleSlippedLetter() {
        assertTrue(VoiceUncertainty.oneEdit("iron", "irn"), "one deletion");
        assertTrue(VoiceUncertainty.oneEdit("coal", "coa"), "one deletion at the end");
        assertTrue(VoiceUncertainty.oneEdit("gold", "gild"), "one substitution");
        assertFalse(VoiceUncertainty.oneEdit("iron", "gold"), "unrelated words do not match");
        assertTrue(VoiceUncertainty.oneEdit("coal", "coals"), "one insertion is allowed");
    }

    @Test
    void aSpokenNameOneSlipFromTwoCompanionsIsAmbiguous() {
        Set<String> names = Set.of("Ada", "Ado", "Rex");
        var ambiguity = VoiceUncertainty.ambiguousCompanion("Ad come here", names);
        assertTrue(ambiguity.isPresent(), "a name one slip from two companions must be asked about");
        assertEquals(2, ambiguity.get().candidates().size(), ambiguity.toString());
        assertFalse(ambiguity.get().candidates().contains("Rex"), "an unrelated name is not a candidate");
    }

    @Test
    void anExactOrUniqueSpokenNameIsNotAmbiguous() {
        Set<String> names = Set.of("Ada", "Adam", "Rex");
        assertFalse(
                VoiceUncertainty.ambiguousCompanion("Ada, follow me", names).isPresent(),
                "a clearly spoken exact name wins over a near miss");
        assertFalse(
                VoiceUncertainty.ambiguousCompanion("Rex mine stone", names).isPresent(),
                "a name matched by only one companion is clear");
        assertFalse(
                VoiceUncertainty.ambiguousCompanion("dig straight down", names).isPresent(),
                "a line that names nobody is not an ambiguity");
    }

    @Test
    void aCountThatCouldBeMisheardIsAskedAbout() {
        // "20" and "22" are one transcription slip apart, as are "100" and "10"; an order for twenty must not silently
        // become twenty-two.
        var twenty = VoiceUncertainty.ambiguousCount("bring twenty logs");
        assertTrue(twenty.isPresent(), "a count with a one-slip neighbour is asked about before the order runs");
        assertTrue(twenty.get().candidates().contains("20"), twenty.toString());
        assertTrue(twenty.get().candidates().contains("21"), twenty.toString());
        var hundred = VoiceUncertainty.ambiguousCount("bring 100 logs");
        assertTrue(hundred.isPresent(), "digits are read the same way");
        assertTrue(hundred.get().candidates().contains("110"), hundred.toString());
        assertFalse(
                VoiceUncertainty.ambiguousCount("bring a hundred logs").isPresent(),
                "a count with no confusable neighbour is clear");
        assertFalse(VoiceUncertainty.ambiguousCount("come here").isPresent(), "a line with no count is not a count");
    }
}
