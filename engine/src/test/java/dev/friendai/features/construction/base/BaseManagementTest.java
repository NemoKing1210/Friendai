package dev.friendai.features.construction.base;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.spatial.Pos;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BaseManagementTest {
    private static BasePlan base() {
        return new BasePlan(
                1,
                "Riverside",
                "minecraft:overworld",
                new Pos(0, 64, 0),
                100,
                4,
                16,
                "oak",
                "oak_stairs",
                "oak_log",
                java.util.List.of(),
                java.util.List.of(),
                1);
    }

    @Test
    void expansionSupports100BlocksAndPreservesRules() {
        BasePlan expanded = base().withManager("Mira")
                .withZone(new BasePlan.Zone("grove", new Pos(-5, 60, -5), new Pos(5, 70, 5), Set.of("harvest")), false)
                .withActivity(new BasePlan.ActivityPolicy(Set.of("construction"), 100, 2, 64))
                .expanded(20);
        assertEquals(120, expanded.radius());
        assertEquals("Mira", expanded.manager());
        assertEquals(1, expanded.zones().size());
        assertEquals(64, expanded.travelLimit());
        assertEquals("", expanded.activityRefusal(new Pos(10, 64, 10), "farming"));
        assertTrue(expanded.activityRefusal(new Pos(10, 64, 10), "construction").contains("paused"));
        assertTrue(expanded.activityRefusal(new Pos(0, 64, 0), "farming").contains("zone grove"));
        assertTrue(expanded.activityRefusal(new Pos(130, 64, 0), "farming").contains("outside base"));
    }

    @Test
    void routesAndPreserveZonesAreStoredAndRemovedByName() {
        BasePlan plan = base().withRoute(
                        new BasePlan.Route(
                                "quarry road",
                                "minecraft:overworld",
                                new Pos(1, 64, 1),
                                "minecraft:the_nether",
                                new Pos(2, 70, 2),
                                java.util.List.of(new Pos(1, 64, 0)),
                                false),
                        false)
                .withZone(new BasePlan.Zone("grove", new Pos(0, 60, 0), new Pos(10, 70, 10), Set.of()), false);
        assertTrue(plan.route("Quarry road").isPresent());
        assertTrue(plan.zones().get(0).contains(new Pos(5, 64, 5)));
        assertTrue(plan.zones().get(0).allowed().isEmpty(), "an empty zone preserves the area");
        assertTrue(plan.activityRefusal(new Pos(5, 64, 5), "mining").contains("preserve")
                || plan.activityRefusal(new Pos(5, 64, 5), "mining").contains("does not allow"));
        BasePlan removed = plan.withRoute(plan.route("quarry road").orElseThrow(), true)
                .withZone(new BasePlan.Zone("grove", new Pos(0, 60, 0), new Pos(10, 70, 10), Set.of()), true);
        assertTrue(removed.routes().isEmpty());
        assertTrue(removed.zones().isEmpty());
    }

    @Test
    void baseLandscapeIsPreservedUnlessAZoneOrTheMineAllowsExtraction() {
        BasePlan plan = base().withFacility(new BasePlan.Facility(
                "Riverside mine",
                BasePlan.FacilityKind.MINE,
                new Pos(10, 64, 0),
                3,
                3,
                4,
                "west",
                BasePlan.Stage.PLANNED,
                "mine_entrance",
                ""));
        assertTrue(plan.activityRefusal(new Pos(0, 64, 0), "mining").contains("preserved"));
        assertTrue(plan.activityRefusal(new Pos(0, 64, 0), "gathering").contains("preserved"));
        assertEquals("", plan.activityRefusal(new Pos(0, 64, 0), "construction"));
        assertEquals("", plan.activityRefusal(new Pos(0, 64, 0), "farming"));
        assertEquals(new Pos(9, 64, 1), plan.mineApproach().orElseThrow());
        assertEquals("", plan.activityRefusal(new Pos(10, 64, 0), "mining"));
        assertEquals("", plan.activityRefusal(new Pos(16, 64, 6), "mining"));
        assertTrue(plan.activityRefusal(new Pos(17, 64, 0), "mining").contains("preserved"));
        assertTrue(plan.activityRefusal(new Pos(10, 64, 0), "gathering").contains("preserved"));
        BasePlan zoned = plan.withZone(
                new BasePlan.Zone("grove", new Pos(-5, 60, -5), new Pos(5, 70, 5), Set.of("mining", "gathering")),
                false);
        assertEquals("", zoned.activityRefusal(new Pos(0, 64, 0), "mining"));
        assertEquals("", zoned.activityRefusal(new Pos(0, 64, 0), "gathering"));
        assertEquals("outside base Riverside", plan.activityRefusal(new Pos(130, 64, 0), "mining"));
    }
}
