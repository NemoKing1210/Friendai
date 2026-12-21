package dev.friendai.features.construction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CobbleGenPlanTest {
    private static CobbleGenPlan.SiteFacts ok() {
        return new CobbleGenPlan.SiteFacts(
                "minecraft:overworld", true, false, false, false, true, true, false, 4, true);
    }

    @Test
    void plansCompactGeneratorWithAllRolesAndRequiredWalls() {
        var planned = assertInstanceOf(CobbleGenPlan.Planned.class, CobbleGenPlan.plan(ok()));
        assertEquals(CobbleGenPlan.REQUIRED_WALLS, planned.plan().wallBlocksNeeded());
        assertEquals(4, CobbleGenPlan.leakWalls(planned.plan()).size());
        assertTrue(planned.plan().cells().stream().anyMatch(c -> c.role() == CobbleGenPlan.Role.OUTPUT));
        assertTrue(planned.plan().cells().stream().anyMatch(c -> c.role() == CobbleGenPlan.Role.LAVA_CELL));
        assertTrue(planned.plan().cells().stream().anyMatch(c -> c.role() == CobbleGenPlan.Role.WATER_SOURCE));
    }

    @Test
    void refusesNetherSlopeWaterProtectionAndMissingMaterials() {
        assertEquals(
                CobbleGenPlan.Refusal.NETHER,
                ref(new CobbleGenPlan.SiteFacts(
                        "minecraft:the_nether", true, false, false, false, true, true, false, 4, true)));
        assertEquals(
                CobbleGenPlan.Refusal.NOT_FLAT,
                ref(new CobbleGenPlan.SiteFacts(
                        "minecraft:overworld", false, false, false, false, true, true, false, 4, true)));
        assertEquals(
                CobbleGenPlan.Refusal.WATER_AT_SITE,
                ref(new CobbleGenPlan.SiteFacts(
                        "minecraft:overworld", true, true, false, false, true, true, false, 4, true)));
        assertEquals(
                CobbleGenPlan.Refusal.PROTECTED_OR_FOREIGN,
                ref(new CobbleGenPlan.SiteFacts(
                        "minecraft:overworld", true, false, true, false, true, true, false, 4, true)));
        assertEquals(
                CobbleGenPlan.Refusal.MISSING_LAVA,
                ref(new CobbleGenPlan.SiteFacts(
                        "minecraft:overworld", true, false, false, false, false, true, false, 4, true)));
        assertEquals(
                CobbleGenPlan.Refusal.MISSING_WATER_OR_ICE,
                ref(new CobbleGenPlan.SiteFacts(
                        "minecraft:overworld", true, false, false, false, true, false, false, 4, true)));
        assertEquals(
                CobbleGenPlan.Refusal.MISSING_WALLS,
                ref(new CobbleGenPlan.SiteFacts(
                        "minecraft:overworld", true, false, false, false, true, true, false, 3, true)));
        assertEquals(
                CobbleGenPlan.Refusal.MISSING_TOOL,
                ref(new CobbleGenPlan.SiteFacts(
                        "minecraft:overworld", true, false, false, false, true, true, false, 4, false)));
        assertTrue(
                CobbleGenPlan.plan(new CobbleGenPlan.SiteFacts(
                                "minecraft:overworld", true, false, false, false, true, false, true, 4, true))
                        instanceof CobbleGenPlan.Planned);
    }

    @Test
    void reconstructsInterruptedStateAdvancesWithoutDuplicatesAndReturnsBuckets() {
        var state = CobbleGenPlan.State.empty();
        for (int i = 0; i < 4; i++) state = CobbleGenPlan.nextStep(state).orElseThrow();
        assertTrue(state.channelDug() && state.wallsBuilt() && state.waterPlaced() && state.lavaPlaced());
        assertTrue(CobbleGenPlan.nextStep(state).isEmpty());
        var resumed = CobbleGenPlan.reconstruct(true, true, false, false, 2);
        assertTrue(resumed.channelDug());
        assertTrue(resumed.wallsBuilt());
        assertFalse(resumed.waterPlaced());
        assertEquals(2, resumed.collected());
        var water = CobbleGenPlan.accounting(false, 4);
        assertTrue(water.lavaConsumed());
        assertTrue(water.waterOrIceConsumed());
        assertEquals(2, water.emptyBucketsReturned(), "lava and water buckets both come back");
        assertEquals(4, water.wallsUsed());
        var ice = CobbleGenPlan.accounting(true, 4);
        assertTrue(ice.lavaConsumed());
        assertFalse(ice.waterOrIceConsumed(), "an ice build pours no water bucket");
        assertEquals(1, ice.emptyBucketsReturned(), "only the lava bucket comes back");
        var collected = new CobbleGenPlan.State(true, true, true, true, 2);
        assertTrue(CobbleGenPlan.finished(collected, true, 1));
        assertFalse(CobbleGenPlan.finished(collected, false, 1), "no cobblestone at the output means not finished");
        assertFalse(CobbleGenPlan.finished(collected, true, 3));
    }

    private static CobbleGenPlan.Refusal ref(CobbleGenPlan.SiteFacts facts) {
        return ((CobbleGenPlan.Refused) CobbleGenPlan.plan(facts)).reason();
    }
}
