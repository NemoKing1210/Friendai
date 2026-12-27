package dev.friendai.agent.autonomy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.companion.CompanionId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DevelopmentPlanTest {
    private static BaseAgenda.Facilities completeBase() {
        return new BaseAgenda.Facilities(true, 2, 2, 6, 2, 12, 2);
    }

    private static DevelopmentPlan.Facts facts(
            BaseAgenda.Facilities facilities, int crew, String gearStage, List<String> missingGear, boolean allow) {
        return new DevelopmentPlan.Facts(facilities, crew, gearStage, missingGear, allow, true, true, 1000L);
    }

    @Test
    void aBareBaseStartsWithShelterAndKeepsConcreteCompletionAndMaterialTarget() {
        var bare = new BaseAgenda.Facilities(false, 0, 1, 0, 0, 0, 0);
        var facts = facts(bare, 1, "WOOD", List.of("minecraft:wooden_pickaxe"), true);
        var result = DevelopmentPlan.resolve(facts, null, Set.of(), Set.of());

        assertEquals("SHELTER", result.state().milestoneId());
        assertEquals(NeedKind.BUILD, result.milestone().need());
        assertEquals(1000L, result.state().startedMillis());
        assertTrue(result.milestone().criteria().stream().anyMatch(line -> line.contains("house")));
        assertEquals("minecraft:oak_planks", result.milestone().targetItem());
        assertEquals(24, result.milestone().targetCount());
        assertTrue(result.milestone().sharedFacility());
        assertFalse(result.completed());
        assertTrue(result.nextStep().contains("build_structure"), result.nextStep());
    }

    @Test
    void protectedHomeDefersStorageAndWorkshopWithANonRetryingBlocker() {
        var onlyStorage = new BaseAgenda.Facilities(true, 2, 2, 6, 2, 0, 2);
        String blocker = "home is inside the protected place \"home\"; autonomous placement there is refused";
        var blocked = new DevelopmentPlan.Facts(
                onlyStorage, 2, "DIAMOND", List.of(), true, true, true, 1000L, FreeTimePriority.NONE, blocker);
        var stored = new DevelopmentPlan.State("STORAGE", 500L, "craft and place a chest at home", "");
        var resolution = DevelopmentPlan.resolve(blocked, stored, Set.of(), Set.of());
        assertEquals("STORAGE", resolution.state().milestoneId());
        assertEquals(500L, resolution.state().startedMillis());
        assertTrue(resolution.state().nextStep().isEmpty());
        assertEquals(blocker, resolution.blocker());
        assertTrue(resolution.nextStep().isEmpty());
        assertEquals(
                blocker,
                DevelopmentPlan.resolve(blocked, resolution.state(), Set.of(), Set.of())
                        .blocker());

        var fresh = DevelopmentPlan.resolve(blocked, null, Set.of(), Set.of());
        assertNotNull(fresh.milestone());
        assertEquals("STORAGE", fresh.state().milestoneId());
        assertEquals(1000L, fresh.state().startedMillis());
        assertEquals(blocker, fresh.blocker());
        assertTrue(fresh.state().active());
        var freshAgain = DevelopmentPlan.resolve(blocked, fresh.state(), Set.of(), Set.of());
        assertEquals("STORAGE", freshAgain.state().milestoneId());
        assertEquals(1000L, freshAgain.state().startedMillis());
        assertEquals(blocker, freshAgain.blocker());

        var workshop = new BaseAgenda.Facilities(true, 2, 2, 6, 2, 12, 0);
        var blockedWorkshop = new DevelopmentPlan.Facts(
                workshop, 2, "DIAMOND", List.of(), true, false, false, 1000L, FreeTimePriority.NONE, blocker);
        var workshopResolution = DevelopmentPlan.resolve(blockedWorkshop, null, Set.of(), Set.of());
        assertEquals(blocker, workshopResolution.blocker());

        var permitted = new DevelopmentPlan.Facts(
                onlyStorage, 2, "DIAMOND", List.of(), true, true, true, 1000L, FreeTimePriority.NONE, "");
        var resumed = DevelopmentPlan.resolve(permitted, resolution.state(), Set.of(), Set.of());
        assertEquals("STORAGE", resumed.state().milestoneId());
        assertTrue(resumed.nextStep().contains("place a chest at home"), resumed.nextStep());
    }

    @Test
    void roadmapShowsTheActiveMilestoneThenTheNextUsefulSteps() {
        var bare = new BaseAgenda.Facilities(false, 0, 1, 0, 0, 0, 0);
        var facts = facts(bare, 1, "WOOD", List.of("minecraft:wooden_pickaxe"), true);
        var active = new DevelopmentPlan.State("BEDS", 500L, "place a bed", "");

        var roadmap = DevelopmentPlan.roadmap(facts, active);

        assertEquals("place beds for the whole crew", roadmap.getFirst(), "the active commitment comes first");
        assertTrue(roadmap.size() <= DevelopmentPlan.MAX_ROADMAP, roadmap.toString());
        assertEquals(roadmap.size(), Set.copyOf(roadmap).size(), "no repeated milestones: " + roadmap);
        assertTrue(roadmap.contains("build a safe roofed shelter"), roadmap.toString());
        assertTrue(DevelopmentPlan.roadmapLine(facts, active).startsWith("Development roadmap: "));
        assertTrue(DevelopmentPlan.roadmapLine(facts, active).contains(" -> "));
    }

    @Test
    void roadmapSkipsBuildingWhenConstructionIsDisabledAndHomePlacementWhenBlocked() {
        var bare = new BaseAgenda.Facilities(false, 0, 1, 0, 0, 0, 0);
        var noBuild = facts(bare, 1, "DIAMOND", List.of("minecraft:diamond_pickaxe"), false);
        var roadmap = DevelopmentPlan.roadmap(noBuild, null);
        assertFalse(roadmap.contains("build a safe roofed shelter"), roadmap.toString());
        assertFalse(roadmap.contains("place beds for the whole crew"), roadmap.toString());
        assertTrue(roadmap.contains("improve personal gear to DIAMOND"), roadmap.toString());

        var homeFacilities = new BaseAgenda.Facilities(true, 2, 2, 6, 2, 0, 2);
        var blockedHome = new DevelopmentPlan.Facts(
                homeFacilities,
                2,
                "DIAMOND",
                List.of(),
                true,
                true,
                true,
                1000L,
                FreeTimePriority.NONE,
                "home is inside the protected place \"home\"; autonomous placement there is refused");
        assertFalse(
                DevelopmentPlan.roadmap(blockedHome, null).contains("add storage for shared stock"),
                "blocked home placement is not promised on the roadmap");
    }

    @Test
    void anAlreadyEquippedCompanionWithACompleteBaseHasNoMilestoneLeft() {
        var facts = facts(completeBase(), 2, "DIAMOND", List.of(), true);
        var result = DevelopmentPlan.resolve(facts, null, Set.of(), Set.of());

        assertNull(result.state());
        assertNull(result.milestone());
        assertTrue(result.blocker().contains("complete"), result.blocker());
        assertFalse(result.completed());
    }

    @Test
    void partialVerifiedProgressKeepsTheMilestoneAndItsNextStepTracksTheLiveGap() {
        var oneBedShort = new BaseAgenda.Facilities(true, 1, 2, 6, 2, 12, 2);
        var facts = facts(oneBedShort, 2, "WOOD", List.of("minecraft:wooden_pickaxe"), true);
        var started = DevelopmentPlan.resolve(facts, null, Set.of(), Set.of());
        assertEquals("BEDS", started.state().milestoneId());
        assertEquals(1, started.milestone().targetCount());
        assertEquals("minecraft:white_bed", started.milestone().targetItem());
        assertTrue(started.nextStep().contains("1 bed"), started.nextStep());

        // A sibling claim on an unrelated milestone leaves the stored bed commitment untouched.
        var again = DevelopmentPlan.resolve(facts, started.state(), Set.of("LIGHTING"), Set.of());
        assertEquals("BEDS", again.state().milestoneId());
        assertEquals(started.state().startedMillis(), again.state().startedMillis());

        // Once the world confirms the second bed, the milestone completes and the next one is chosen.
        var finishedFacts = facts(completeBase(), 2, "DIAMOND", List.of(), true);
        var advanced = DevelopmentPlan.resolve(finishedFacts, started.state(), Set.of(), Set.of());
        assertTrue(advanced.completed(), "the stored milestone was verified complete");
        assertNull(advanced.state(), "a complete base and gear need no more milestones");

        var gearFacts = facts(completeBase(), 1, "WOOD", List.of("minecraft:wooden_pickaxe"), true);
        var gearStarted = DevelopmentPlan.resolve(gearFacts, null, Set.of(), Set.of());
        assertEquals("GEAR_WOOD", gearStarted.state().milestoneId());
        assertTrue(gearStarted.nextStep().contains("wooden_pickaxe"), gearStarted.nextStep());
        var gearAdvanced = DevelopmentPlan.resolve(
                facts(completeBase(), 1, "STONE", List.of("minecraft:stone_pickaxe"), true),
                gearStarted.state(),
                Set.of(),
                Set.of());
        assertTrue(gearAdvanced.completed(), "the wood stage gear is complete when the ladder moves on");
        assertEquals("GEAR_STONE", gearAdvanced.state().milestoneId());
    }

    @Test
    void aClaimedOrUnavailablePrerequisiteIsSkippedForIndependentUsefulWork() {
        var bare = new BaseAgenda.Facilities(false, 0, 1, 0, 0, 0, 0);
        var facts = facts(bare, 1, "DIAMOND", List.of(), true);
        var claimed = DevelopmentPlan.resolve(facts, null, Set.of("SHELTER"), Set.of());
        assertNotNull(claimed.milestone());
        assertEquals(
                "BEDS", claimed.state().milestoneId(), "a shared facility claimed by a sibling is not claimed twice");

        var blocked = DevelopmentPlan.resolve(facts, null, Set.of(), Set.of("SHELTER", "BEDS"));
        assertNotNull(blocked.milestone());
        assertFalse(blocked.state().milestoneId().equals("SHELTER")
                || blocked.state().milestoneId().equals("BEDS"));
        assertEquals("FOOD", blocked.state().milestoneId(), "the next unblocked milestone is selected");

        var current = new DevelopmentPlan.State("SHELTER", 500, "build a house", "");
        var storedBlocked = DevelopmentPlan.resolve(facts, current, Set.of(), Set.of("SHELTER"));
        assertFalse(
                "SHELTER".equals(storedBlocked.state().milestoneId()),
                "a blocked active milestone is parked for another eligible one: " + storedBlocked.state());
        var woke = DevelopmentPlan.resolve(facts, current, Set.of(), Set.of());
        assertEquals("SHELTER", woke.state().milestoneId(), "clearing the blocker resumes the parked milestone");
        assertEquals(500, woke.state().startedMillis(), "the original commitment and start survive the park");
    }

    @Test
    void aBlockedMilestoneFallsBackAndWakesOnlyWhenItsRelevantEvidenceChanges() {
        var base = new BaseAgenda.Facilities(true, 1, 1, 2, 0, 4, 0);
        var facts = facts(base, 1, "DIAMOND", List.of(), true);
        var current = new DevelopmentPlan.State("WORKSHOP", 500, "place a crafting table", "");

        var fallback = DevelopmentPlan.resolve(facts, current, Set.of(), Set.of("WORKSHOP"));
        assertNotNull(fallback.milestone());
        assertFalse("WORKSHOP".equals(fallback.state().milestoneId()), "the blocked workshop is parked: " + fallback);
        assertEquals("LIGHTING", fallback.state().milestoneId(), "the eligible alternative runs instead");

        var workshopEvidence = DevelopmentPlan.relevantEvidence("WORKSHOP", facts);
        var brighter = facts(new BaseAgenda.Facilities(true, 1, 1, 2, 4, 4, 0), 1, "DIAMOND", List.of(), true);
        assertEquals(
                workshopEvidence,
                DevelopmentPlan.relevantEvidence("WORKSHOP", brighter),
                "unrelated lighting progress does not wake the parked workshop");
        var withStation = facts(new BaseAgenda.Facilities(true, 1, 1, 2, 0, 4, 1), 1, "DIAMOND", List.of(), true);
        assertFalse(
                workshopEvidence.equals(DevelopmentPlan.relevantEvidence("WORKSHOP", withStation)),
                "a supplied station changes the workshop prerequisite evidence");
        var woke = DevelopmentPlan.resolve(withStation, current, Set.of(), Set.of());
        assertEquals("WORKSHOP", woke.state().milestoneId(), "the supplied station wakes the parked milestone");
    }

    @Test
    void disabledConstructionSelectsPermissibleWorkOrWaitsWithAConcreteReason() {
        var bare = new BaseAgenda.Facilities(false, 0, 1, 0, 0, 0, 0);
        var foodFirst = facts(bare, 1, "DIAMOND", List.of(), false);
        var picked = DevelopmentPlan.resolve(foodFirst, null, Set.of(), Set.of());
        assertEquals("FOOD", picked.state().milestoneId(), "non-building food work is still permissible");

        var fed = facts(new BaseAgenda.Facilities(false, 0, 1, 2, 0, 0, 0), 1, "DIAMOND", List.of(), false);
        var waiting = DevelopmentPlan.resolve(fed, null, Set.of(), Set.of());
        assertNull(waiting.state(), "only construction work remains");
        assertEquals("construction is disabled", waiting.blocker());

        var stored = new DevelopmentPlan.State("SHELTER", 100, "build a house", "");
        var blocked = DevelopmentPlan.resolve(fed, stored, Set.of(), Set.of());
        assertEquals("SHELTER", blocked.state().milestoneId(), "the stored building milestone waits to resume");
        assertEquals("construction is disabled", blocked.blocker());
        assertTrue(blocked.nextStep().isEmpty());
    }

    @Test
    void theMilestoneStateRoundTripsThroughTheOwnerSaveAndStatus() {
        CompanionId companion = CompanionId.create();
        var state = new DevelopmentPlan.State("LIGHTING", 1234L, "craft torches and place 1 around home", "");
        FreeTime saved = new FreeTime(
                        true,
                        FreeTime.Origin.COMMAND,
                        "",
                        0,
                        null,
                        false,
                        5L,
                        List.of(),
                        List.of(),
                        Map.of(),
                        List.of(),
                        Map.of(),
                        Set.of(),
                        Map.of(),
                        Map.of(companion, state))
                .forCompanion(companion);
        Optional<FreeTime> decoded = FreeTimeSave.decode(FreeTimeSave.encode(saved));
        assertTrue(decoded.isPresent());
        assertEquals(state, decoded.get().developmentFor(companion));
        FreeTimeStatus status = FreeTimeStatus.of(decoded.get(), "director", 0, 6, 0);
        assertEquals("light the base and its paths", status.milestone());
        assertEquals(state.nextStep(), status.developmentNext());
        assertTrue(
                FreeTimeText.statusLine(status).contains("improving: light the base"), FreeTimeText.statusLine(status));

        // An older payload without the development field still loads with no milestone.
        String legacy = FreeTimeSave.encode(FreeTime.OFF);
        assertTrue(FreeTimeSave.decode(legacy).isPresent());
        assertTrue(FreeTimeSave.decode(legacy).get().development().isEmpty());
    }
}
