package dev.friendai.features.acquisition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import dev.friendai.features.crafting.FakeRecipeBook;
import dev.friendai.features.crafting.Ingredient;
import dev.friendai.features.crafting.Recipe;
import dev.friendai.features.crafting.Station;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * A recipe that accepts four interchangeable ingredients lists them in an arbitrary order. The batch plans the
 * preferred slice and widens it only while none of it can be supplied where the companion stands, so the fourth member
 * of the tag gets planned when it is the one growing here.
 */
class CandidateWindowTest {
    private static final String TARGET = "test:panel";
    private static final List<String> LOGS = List.of(
            "minecraft:oak_log",
            "minecraft:birch_log",
            "minecraft:acacia_log",
            "minecraft:jungle_log",
            "minecraft:spruce_log",
            "minecraft:dark_oak_log",
            "minecraft:mangrove_log");

    private static FakeRecipeBook book() {
        return new FakeRecipeBook()
                .add(new Recipe(
                        "test:panel",
                        TARGET,
                        1,
                        List.of(new Ingredient(new java.util.LinkedHashSet<>(LOGS), LOGS.get(0) + " or …")),
                        Station.INVENTORY));
    }

    private static WorldFacts world(Map<String, Integer> blocks) {
        return new WorldFacts(blocks, Map.of(), Map.of(), Map.of(), Set.of(), false, true);
    }

    /** Notes which candidates the window asked about, in order. */
    private static List<String> asked(List<String> candidates, CandidateWindow.CandidatePlanner planner) {
        List<String> asked = new java.util.ArrayList<>();
        CandidateWindow.plan(candidates, item -> {
            asked.add(item);
            return planner.plan(item);
        });
        return asked;
    }

    @Test
    void aLocalFourthMemberOfATagIsPlannedInsteadOfThePreferredTrip() {
        FakeRecipeBook book = book();
        FakeSourceBook sources = FakeSourceBook.vanillaLike()
                .add("minecraft:jungle_log", new Source.Mine("minecraft:jungle_log", ToolNeed.HAND, 1, true, 0));
        // Only the fourth tag member exists around the companion; the three preferred ones would need a trip.
        WorldFacts world = world(Map.of("minecraft:jungle_log", 4));

        List<NeedAllocation.Candidate> planned =
                CandidateWindow.plan(LOGS, item -> ObtainPlanner.plan(item, 1, Map.of(), book, sources, world, null));

        assertEquals(
                LOGS.subList(0, 4),
                planned.stream().map(NeedAllocation.Candidate::item).toList(),
                "the window widens to the member that is here");
        List<NeedAllocation.Leg> legs = NeedAllocation.allocate(1, planned);
        assertEquals(List.of(new NeedAllocation.Leg("minecraft:jungle_log", 1)), legs, "the local source is chosen");
    }

    @Test
    void aConclusivePreferenceSliceIsNotWidened() {
        FakeRecipeBook book = book();
        FakeSourceBook sources = FakeSourceBook.vanillaLike()
                .add("minecraft:birch_log", new Source.Mine("minecraft:birch_log", ToolNeed.HAND, 1, true, 0));
        WorldFacts world = world(Map.of("minecraft:birch_log", 4));

        assertEquals(
                LOGS.subList(0, CandidateWindow.PREFERENCE),
                asked(LOGS, item -> ObtainPlanner.plan(item, 1, Map.of(), book, sources, world, null)),
                "the slice already holds a local source, so the rest of the tag costs nothing");
    }

    @Test
    void wideningStopsAtTheBound() {
        // Nothing is here and no site is remembered: every candidate is unobtainable, so only the bound stops it.
        List<String> asked = asked(LOGS, CandidateWindowTest::noSupply);

        assertEquals(LOGS.subList(0, CandidateWindow.LOCAL), asked, "the window never plans past its bound");
    }

    @Test
    void anAllowanceThatCannotPayStopsTheWideningWithoutBlame() {
        List<String> asked = new java.util.ArrayList<>();
        List<NeedAllocation.Candidate> planned = CandidateWindow.plan(LOGS, item -> {
            if (asked.size() == CandidateWindow.PREFERENCE) return null;
            asked.add(item);
            return noSupply(item);
        });

        assertEquals(CandidateWindow.PREFERENCE, planned.size(), "the slice is all the allowance paid for");
        assertFalse(NeedAllocation.anyLocal(planned), "nothing here was local, so nothing was assumed about it");
    }

    @Test
    void aCandidateTheAllowanceSkippedDoesNotStopTheWindow() {
        List<NeedAllocation.Candidate> planned =
                CandidateWindow.plan(LOGS, item -> item.equals(LOGS.get(1)) ? null : noSupply(item));

        List<String> expected = new java.util.ArrayList<>(LOGS.subList(0, CandidateWindow.LOCAL));
        expected.remove(LOGS.get(1));
        assertEquals(
                expected,
                planned.stream().map(NeedAllocation.Candidate::item).toList(),
                "one unpriced candidate is skipped, not read as the last one");
    }

    @Test
    void aSliceWithoutAnyLocalSupplyIsWidenedToTheBound() {
        List<String> asked = asked(LOGS, CandidateWindowTest::noSupply);
        assertEquals(CandidateWindow.LOCAL, asked.size(), "no local supply in the slice means the window widens");
        assertFalse(asked.subList(0, CandidateWindow.PREFERENCE).isEmpty(), "the slice was asked first");
        assertEquals(LOGS.subList(0, CandidateWindow.LOCAL), asked, "in preference order");
    }

    private static ObtainPlan noSupply(String item) {
        return new ObtainPlan(List.of(), Map.of(item, 1), 0);
    }
}
