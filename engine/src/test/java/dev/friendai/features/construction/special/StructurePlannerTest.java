package dev.friendai.features.construction.special;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class StructurePlannerTest {
    private static final StructureBook BOOK = StructureBook.withBuiltins();

    private static SpecialStructure s(String id) {
        return BOOK.get(id).orElseThrow();
    }

    /** A free, unprotected overworld site with an empty bag and room for four spawned mobs. */
    private static StructureSnapshot fresh() {
        return new StructureSnapshot(
                true,
                false,
                false,
                false,
                Set.of(),
                false,
                0,
                4,
                Map.of("minecraft:carved_pumpkin", 1, "minecraft:wither_skeleton_skull", 1),
                "");
    }

    @Test
    void aWitherNeedsThreeSkullsNotJustItsBodyCount() {
        // Two skulls sit in the body; the third wakes it. Two skulls are the body's share only, so the build
        // cannot be woken and must not pass the preflight.
        StructureSnapshot twoSkulls =
                with(fresh(), null, null, null, null, null, null, null, Map.of("minecraft:wither_skeleton_skull", 2));
        StructurePlan short_ = StructurePlanner.plan(s("wither"), twoSkulls);
        assertEquals(StructurePlan.Reason.MISSING_ITEM, blockedReason(short_));
        assertTrue(short_.describe().contains("minecraft:wither_skeleton_skull"), short_.describe());

        StructureSnapshot threeSkulls =
                with(fresh(), null, null, null, null, null, null, null, Map.of("minecraft:wither_skeleton_skull", 3));
        assertInstanceOf(StructurePlan.Ready.class, StructurePlanner.plan(s("wither"), threeSkulls));
    }

    @Test
    void aGolemNeedsItsPumpkinBeforeTheBodyIsBuilt() {
        StructureSnapshot emptyBag = with(fresh(), null, null, null, null, null, null, null, Map.of());
        StructurePlan plan = StructurePlanner.plan(s("snow_golem"), emptyBag);

        assertEquals(StructurePlan.Reason.MISSING_ITEM, blockedReason(plan));
        assertTrue(plan.describe().contains("minecraft:carved_pumpkin"), plan.describe());
    }

    private static StructureSnapshot with(
            StructureSnapshot b,
            Boolean footprintFree,
            Boolean entity,
            Boolean prot,
            Boolean inEnd,
            Set<Offset> correct,
            Boolean present,
            Integer nearby,
            Map<String, Integer> bag) {
        return new StructureSnapshot(
                footprintFree != null ? footprintFree : b.footprintFree(),
                entity != null ? entity : b.entityInFootprint(),
                prot != null ? prot : b.protectedArea(),
                inEnd != null ? inEnd : b.inEnd(),
                correct != null ? correct : b.correctBodyBlocks(),
                present != null ? present : b.outcomeAlreadyPresent(),
                nearby != null ? nearby : b.nearbySpawned(),
                b.maxNearbySpawned(),
                bag != null ? bag : b.bag(),
                b.blockers());
    }

    private static Set<Offset> bodyOffsets(SpecialStructure s) {
        return s.body().blocks().stream()
                .map(b -> new Offset(b.x(), b.y(), b.z()))
                .collect(Collectors.toSet());
    }

    private static StructurePlan.Reason blockedReason(StructurePlan plan) {
        return assertInstanceOf(StructurePlan.Blocked.class, plan).reason();
    }

    @Test
    void freshSiteGivesClearBuildFinishVerifyInOrder() {
        SpecialStructure snow = s("snow_golem");
        StructurePlan.Ready plan = assertInstanceOf(StructurePlan.Ready.class, StructurePlanner.plan(snow, fresh()));
        assertEquals(
                List.of(
                        new StructureStep.Clear(),
                        new StructureStep.BuildBody(bodyOffsets(snow)),
                        new StructureStep.Finish(snow.trigger()),
                        new StructureStep.Verify(snow.outcome())),
                plan.steps());
    }

    @Test
    void protectedAreaIsBlockedFirst() {
        StructureSnapshot snap = with(fresh(), false, true, true, true, null, null, 9, null);
        assertEquals(StructurePlan.Reason.PROTECTED, blockedReason(StructurePlanner.plan(s("nether_portal"), snap)));
    }

    @Test
    void entityInFootprintIsBlocked() {
        StructureSnapshot snap = with(fresh(), null, true, null, null, null, null, null, null);
        assertEquals(StructurePlan.Reason.ENTITY_IN_WAY, blockedReason(StructurePlanner.plan(s("iron_golem"), snap)));
    }

    @Test
    void theBlockerIsNamedInTheFailure() {
        StructureSnapshot snap =
                new StructureSnapshot(true, true, false, false, Set.of(), false, 0, 4, Map.of(), "minecraft:player");
        StructurePlan.Blocked blocked =
                assertInstanceOf(StructurePlan.Blocked.class, StructurePlanner.plan(s("iron_golem"), snap));
        assertTrue(blocked.detail().contains("minecraft:player"), blocked.detail());
    }

    @Test
    void endBlocksOnlyDisallowedStructures() {
        StructureSnapshot snap = with(
                fresh(),
                null,
                null,
                null,
                true,
                null,
                null,
                null,
                Map.of("minecraft:flint_and_steel", 1, "minecraft:carved_pumpkin", 1));
        assertEquals(
                StructurePlan.Reason.WRONG_DIMENSION, blockedReason(StructurePlanner.plan(s("nether_portal"), snap)));
        assertInstanceOf(StructurePlan.Ready.class, StructurePlanner.plan(s("iron_golem"), snap));
    }

    @Test
    void missingFinishingItemIsBlockedAndNamed() {
        StructurePlan plan = StructurePlanner.plan(s("nether_portal"), fresh());
        assertEquals(StructurePlan.Reason.MISSING_ITEM, blockedReason(plan));
        assertTrue(plan.describe().contains("minecraft:flint_and_steel"), plan.describe());
    }

    @Test
    void presentFinishingItemLetsThePortalPlanProceed() {
        StructureSnapshot snap =
                with(fresh(), null, null, null, null, null, null, null, Map.of("minecraft:flint_and_steel", 1));
        assertInstanceOf(StructurePlan.Ready.class, StructurePlanner.plan(s("nether_portal"), snap));
    }

    @Test
    void limitReachedIsBlockedForSpawnedMobsOnly() {
        StructureSnapshot snap =
                with(fresh(), null, null, null, null, null, null, 4, Map.of("minecraft:flint_and_steel", 1));
        assertEquals(StructurePlan.Reason.LIMIT_REACHED, blockedReason(StructurePlanner.plan(s("iron_golem"), snap)));
        assertInstanceOf(StructurePlan.Ready.class, StructurePlanner.plan(s("nether_portal"), snap));
    }

    @Test
    void occupiedFootprintWithoutRoomIsBlocked() {
        StructureSnapshot snap = with(fresh(), false, null, null, null, null, null, null, null);
        assertEquals(StructurePlan.Reason.NO_ROOM, blockedReason(StructurePlanner.plan(s("snow_golem"), snap)));
    }

    @Test
    void existingBodyIsSkipped() {
        SpecialStructure iron = s("iron_golem");
        StructureSnapshot all = with(fresh(), null, null, null, null, bodyOffsets(iron), null, null, null);
        StructurePlan.Ready ready = assertInstanceOf(StructurePlan.Ready.class, StructurePlanner.plan(iron, all));
        assertEquals(
                List.of(new StructureStep.Finish(iron.trigger()), new StructureStep.Verify(iron.outcome())),
                ready.steps());

        Set<Offset> partial = new HashSet<>(bodyOffsets(iron));
        partial.remove(new Offset(2, 1, 0));
        StructureSnapshot some = with(fresh(), null, null, null, null, partial, null, null, null);
        StructurePlan.Ready rest = assertInstanceOf(StructurePlan.Ready.class, StructurePlanner.plan(iron, some));
        assertEquals(
                new StructureStep.BuildBody(Set.of(new Offset(2, 1, 0))),
                rest.steps().get(1));
    }

    @Test
    void finishedStructureIsDone() {
        StructureSnapshot snap = with(fresh(), null, null, null, null, null, true, null, null);
        assertInstanceOf(StructurePlan.Done.class, StructurePlanner.plan(s("nether_portal"), snap));
    }

    @Test
    void describeSummarisesAReadyPlan() {
        String line = StructurePlanner.plan(s("snow_golem"), fresh()).describe();
        assertTrue(line.contains("snow_golem") && line.contains("2"), line);
    }
}
