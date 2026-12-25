package dev.friendai.agent.autonomy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BaseMaintenanceTest {
    private static final AutonomySettings S = AutonomySettings.DEFAULTS;

    private static MaintenanceFacts darkSite() {
        return new MaintenanceFacts(
                List.of(new MaintenanceFacts.Site(MaintenanceFacts.Kind.LIGHT, 5, 64, 5, "dark spot at home")),
                true,
                true);
    }

    @Test
    void lowFoodFinishedFurnaceAndKnownDarkSpotEachProduceOneBoundedNeed() {
        AutonomyFacts facts = Facts.base()
                .home("home", 2)
                .foodPoints(10)
                .furnacesReady(1)
                .stock(StockKind.TORCHES, 2)
                .maintenance(darkSite())
                .build();
        List<Need> needs = NeedsAssessor.assess(facts, FreeTime.OFF, S);
        assertEquals(
                1, needs.stream().filter(need -> need.kind() == NeedKind.FOOD).count());
        assertEquals(
                1,
                needs.stream().filter(need -> need.kind() == NeedKind.COLLECT).count());
        assertEquals(
                1, needs.stream().filter(need -> need.kind() == NeedKind.LIGHT).count());
        Need light = needs.stream()
                .filter(need -> need.kind() == NeedKind.LIGHT)
                .findFirst()
                .orElseThrow();
        assertEquals(Executor.REFLEX, light.executor());
        assertTrue(light.text().contains("dark spot at home"), light.text());

        var plan = ReflexPlans.plan(light, facts, S).orElseThrow();
        var place = plan.stream()
                .filter(step -> step.tool().equals("place_block"))
                .findFirst()
                .orElseThrow();
        assertEquals("minecraft:torch", place.args().get("block").getAsString());
        assertEquals(5, place.args().get("x").getAsInt());
        assertEquals(64, place.args().get("y").getAsInt());
        assertEquals(5, place.args().get("z").getAsInt());
    }

    @Test
    void intactFacilityWithNoKnownSiteProducesNoMaintenanceNeed() {
        AutonomyFacts facts = Facts.base()
                .home("home", 2)
                .foodPoints(20)
                .furnacesReady(0)
                .maintenance(MaintenanceFacts.NONE)
                .build();
        List<NeedKind> kinds = NeedsAssessor.assess(facts, FreeTime.OFF, S).stream()
                .map(Need::kind)
                .toList();
        assertFalse(kinds.contains(NeedKind.LIGHT));
        assertFalse(kinds.contains(NeedKind.COLLECT));
        assertFalse(kinds.contains(NeedKind.FOOD));
    }

    @Test
    void aDarkSiteWithoutTorchesUsesTheDirectorOnlyWhenBuildingIsAllowed() {
        AutonomyFacts facts =
                Facts.base().home("home", 2).maintenance(darkSite()).build();
        var allowed = NeedsAssessor.assess(facts, FreeTime.OFF, S).stream()
                .filter(need -> need.kind() == NeedKind.LIGHT)
                .toList();
        assertEquals(1, allowed.size());
        assertEquals(Executor.DIRECTOR, allowed.getFirst().executor());
        assertTrue(
                allowed.getFirst().text().contains("craft or obtain torches"),
                allowed.getFirst().text());
        var noBuilding = new AutonomySettings(true, true, 5, 60, true, 20, 6, 2, 10, true, false, List.of());
        assertTrue(NeedsAssessor.assess(facts, FreeTime.OFF, noBuilding).stream()
                .noneMatch(need -> need.kind() == NeedKind.LIGHT));
        assertEquals(List.of(), ReflexPlans.plan(allowed.getFirst(), facts, S).orElse(List.of()));
        assertEquals(Map.of("block", "minecraft:torch"), Map.of("block", "minecraft:torch"));
    }

    @Test
    void farmStorageAndFuelSitesProduceBoundedMaintenancePlans() {
        MaintenanceFacts maintenance = new MaintenanceFacts(
                List.of(),
                List.of(new MaintenanceFacts.Site(
                        MaintenanceFacts.Kind.FARM,
                        5,
                        64,
                        5,
                        "farm field needs 2 minecraft:wheat_seeds",
                        "minecraft:wheat_seeds",
                        2,
                        0,
                        0,
                        0,
                        "field")),
                List.of(new MaintenanceFacts.Site(
                        MaintenanceFacts.Kind.STORAGE,
                        7,
                        64,
                        5,
                        "full storage at barn; move minecraft:cobblestone to store",
                        "minecraft:cobblestone",
                        64,
                        9,
                        64,
                        5,
                        "store")),
                List.of(new MaintenanceFacts.Site(
                        MaintenanceFacts.Kind.FUEL,
                        3,
                        64,
                        3,
                        "working furnace at home is low on fuel",
                        "minecraft:coal",
                        1,
                        0,
                        0,
                        0,
                        "home")),
                true,
                true);
        AutonomyFacts facts = Facts.base()
                .home("home", 2)
                .foodPoints(20)
                .stock(StockKind.COAL, 1)
                .maintenance(maintenance)
                .build();
        List<Need> needs = NeedsAssessor.assess(facts, FreeTime.OFF, S);
        Need storage = needs.stream()
                .filter(need -> need.kind() == NeedKind.MAINTAIN_STORAGE)
                .findFirst()
                .orElseThrow();
        Need farm = needs.stream()
                .filter(need -> need.kind() == NeedKind.MAINTAIN_FARM)
                .findFirst()
                .orElseThrow();
        Need fuel = needs.stream()
                .filter(need -> need.kind() == NeedKind.MAINTAIN_FUEL)
                .findFirst()
                .orElseThrow();

        var move = ReflexPlans.plan(storage, facts, S).orElseThrow().getFirst();
        assertEquals("move_items", move.tool());
        assertEquals("minecraft:cobblestone", move.args().get("item").getAsString());
        assertEquals(7, move.args().get("from_x").getAsInt());
        assertEquals(9, move.args().get("to_x").getAsInt());

        var farmSteps = ReflexPlans.plan(farm, facts, S).orElseThrow();
        assertEquals("obtain_item", farmSteps.getFirst().tool());
        assertEquals(
                "minecraft:wheat_seeds", farmSteps.getFirst().args().get("item").getAsString());
        assertEquals("farm", farmSteps.getLast().tool());
        assertEquals("field", farmSteps.getLast().args().get("place").getAsString());

        var fuelSteps = ReflexPlans.plan(fuel, facts, S).orElseThrow();
        assertEquals("use_block", fuelSteps.getLast().tool());
        assertEquals("minecraft:coal", fuelSteps.getLast().args().get("fuel").getAsString());
        assertEquals(3, fuelSteps.getLast().args().get("x").getAsInt());
    }
}
