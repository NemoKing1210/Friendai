package dev.friendai.agent.autonomy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.construction.blueprint.BlueprintParser;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReflexPlansTest {
    private static final AutonomySettings S = AutonomySettings.DEFAULTS;

    private static Need need(NeedKind kind) {
        return new Need(kind, 50, Executor.REFLEX, "");
    }

    private static List<String> tools(List<ReflexStep> steps) {
        return steps.stream().map(ReflexStep::tool).toList();
    }

    @Test
    void unloadGoesToStorageThenDeposits() {
        var steps = ReflexPlans.plan(
                        need(NeedKind.UNLOAD),
                        Facts.base().home("home", 9).storage("chests", 20).build(),
                        S)
                .orElseThrow();
        assertEquals(List.of("go_to_place", "deposit_items"), tools(steps));
        assertEquals("chests", steps.get(0).args().get("name").getAsString());
        assertEquals("chests", steps.get(1).args().get("place").getAsString());
    }

    @Test
    void unloadUsesHomeWithoutStorage() {
        var steps = ReflexPlans.plan(
                        need(NeedKind.UNLOAD), Facts.base().home("дом", 9).build(), S)
                .orElseThrow();
        assertEquals("дом", steps.get(1).args().get("place").getAsString());
    }

    @Test
    void shelterGoesHomeAndStays() {
        var steps = ReflexPlans.plan(
                        need(NeedKind.SHELTER), Facts.base().home("home", 40).build(), S)
                .orElseThrow();
        assertEquals(List.of("go_to_place", "stay"), tools(steps));
        assertEquals(
                List.of("go_to_place", "eat", "stay"),
                tools(ReflexPlans.plan(
                                need(NeedKind.SURVIVE),
                                Facts.base().home("home", 40).build(),
                                S)
                        .orElseThrow()));
    }

    @Test
    void shelterWithoutHomeNeverFollowsTheOwner() {
        assertTrue(ReflexPlans.plan(
                        need(NeedKind.SHELTER),
                        Facts.base().dark().home("home", 40).otherDimension().build(),
                        S)
                .isEmpty());
        assertEquals(
                List.of("light_area"),
                tools(ReflexPlans.plan(
                                need(NeedKind.SHELTER),
                                Facts.base()
                                        .underCover(true)
                                        .stock(StockKind.TORCHES, 1)
                                        .build(),
                                S)
                        .orElseThrow()));
        var survive = ReflexPlans.plan(
                        need(NeedKind.SURVIVE), Facts.base().ownerOffline().build(), S)
                .orElseThrow();
        assertEquals(List.of("eat", "stay"), tools(survive));
    }

    @Test
    void lowHealthWithoutHomeCanEatWithoutTorches() {
        var steps = ReflexPlans.plan(need(NeedKind.SURVIVE), Facts.base().dark().build(), S)
                .orElseThrow();
        assertEquals(List.of("eat", "stay"), tools(steps));
    }

    @Test
    void nightShelterBuildsIfMaterialsAreAvailable() {
        var steps = ReflexPlans.plan(
                        need(NeedKind.SHELTER),
                        Facts.base().dark().cobblestone(80).build(),
                        S)
                .orElseThrow();
        assertEquals(List.of("build_structure"), tools(steps));
        String spec = steps.getFirst().args().get("blueprint").getAsString();
        var blueprint = BlueprintParser.parse(spec, state -> true).blueprint().orElseThrow();
        var solids = blueprint.blocks().stream()
                .filter(block -> !block.state().equals("minecraft:air"))
                .toList();
        assertEquals(80, solids.size());
        assertEquals(4, blueprint.height());
        assertTrue(solids.stream().allMatch(block -> block.state().equals("minecraft:cobblestone")));
    }

    @Test
    void hungerEatsCarriedFoodOrGetsSome() {
        assertEquals(
                List.of("eat"),
                tools(ReflexPlans.plan(
                                need(NeedKind.HUNGER),
                                Facts.base().hunger(5).foodPoints(6).build(),
                                S)
                        .orElseThrow()));
        assertEquals(
                List.of("get_food"),
                tools(ReflexPlans.plan(
                                need(NeedKind.HUNGER),
                                Facts.base().hunger(5).foodPoints(0).build(),
                                S)
                        .orElseThrow()));
    }

    @Test
    void sleepGoesHome() {
        var steps = ReflexPlans.plan(
                        need(NeedKind.SLEEP),
                        Facts.base().home("home", 20).dark().bedAtHome().build(),
                        S)
                .orElseThrow();
        assertEquals(List.of("go_to_place", "sleep"), tools(steps));
        assertEquals("home", steps.get(0).args().get("name").getAsString());
    }

    @Test
    void farmCreationTillsAndSows() {
        var steps = ReflexPlans.plan(
                        need(NeedKind.FARM_CREATE), Facts.base().home("home", 8).build(), S)
                .orElseThrow();
        assertEquals(List.of("go_to_place", "farm"), tools(steps));
        assertEquals(true, steps.get(1).args().get("till").getAsBoolean());
        assertEquals("minecraft:wheat_seeds", steps.get(1).args().get("crop").getAsString());
    }

    @Test
    void aBeetrootOnlyBagPlansABeetrootFarm() {
        var steps = ReflexPlans.plan(
                        need(NeedKind.FARM_CREATE),
                        Facts.base()
                                .home("home", 8)
                                .seedItem("minecraft:beetroot_seeds")
                                .build(),
                        S)
                .orElseThrow();
        assertEquals(
                "minecraft:beetroot_seeds",
                steps.get(1).args().get("crop").getAsString(),
                "the pass sows the seed actually carried, not a hard-coded wheat seed");
    }

    @Test
    void mixedPlankFamiliesDoNotMakeOneShelter() {
        // Sixty oak plus sixty birch sums to a hundred and twenty planks, but no single family reaches the eighty a
        // shelter's one-family blueprint needs, so the fallback must gather material rather than build a shell it
        // cannot fill. ReflexPlans shelters only from one family; the sum alone would have passed the old check.
        AutonomyFacts facts = Facts.base().planks(120, 60).build();
        var steps = ReflexPlans.fallback(need(NeedKind.BUILD), facts).orElseThrow();
        assertTrue(
                steps.stream()
                        .filter(step -> step.tool().equals("build_structure"))
                        .allMatch(step -> step.args().has("gather")),
                "the build gathers the rest instead of assuming the sum is one usable family: " + steps);
        assertTrue(
                steps.stream()
                        .filter(step -> step.tool().equals("obtain_item"))
                        .anyMatch(step -> step.args().get("item").getAsString().equals("minecraft:oak_planks")),
                "a mixed bag gathers the selected family before it builds: " + steps);
    }

    @Test
    void onePlankFamilyReachingTheThresholdStillBuilds() {
        AutonomyFacts facts = Facts.base().oakPlanks(ReflexPlans.SHELTER_BLOCKS).build();
        var steps = ReflexPlans.fallback(need(NeedKind.BUILD), facts).orElseThrow();
        assertTrue(
                steps.stream().anyMatch(step -> step.tool().equals("build_structure")),
                "one family at the threshold is enough: " + steps);
    }

    @Test
    void collectGoesHome() {
        assertEquals(
                List.of("go_to_place", "collect_smelted"),
                tools(ReflexPlans.plan(
                                need(NeedKind.COLLECT),
                                Facts.base().home("home", 4).build(),
                                S)
                        .orElseThrow()));
    }

    @Test
    void directorNeedsHaveNoReflex() {
        assertTrue(
                ReflexPlans.plan(need(NeedKind.GEAR), Facts.base().build(), S).isEmpty());
        assertTrue(
                ReflexPlans.plan(need(NeedKind.UNLOAD), Facts.base().build(), S).isEmpty(),
                "unloading needs somewhere to go");
    }

    @Test
    void stoneStockFallbackGoesForTheMissingStone() {
        AutonomyFacts facts = Facts.base()
                .pickaxe(dev.friendai.foundation.item.Tier.WOOD)
                .craftingTable()
                .stock(StockKind.LOGS, 16)
                .stock(StockKind.COBBLE, 4)
                .build();
        var steps = ReflexPlans.fallback(need(NeedKind.STOCK), facts).orElseThrow();
        assertEquals(List.of("obtain_item", "obtain_item", "obtain_item"), tools(steps));
        assertEquals("minecraft:cobblestone", steps.get(0).args().get("item").getAsString());
        assertEquals(28, steps.get(0).args().get("count").getAsInt());
        assertEquals("minecraft:coal", steps.get(1).args().get("item").getAsString());
        assertEquals("minecraft:torch", steps.get(2).args().get("item").getAsString());
    }

    @Test
    void woodStockFallbackGathersScaffoldThenFellsATree() {
        var empty =
                ReflexPlans.fallback(need(NeedKind.STOCK), Facts.base().build()).orElseThrow();
        assertEquals(List.of("obtain_item", "fell_tree"), tools(empty));
        assertEquals("minecraft:dirt", empty.get(0).args().get("item").getAsString());
        assertEquals(8, empty.get(0).args().get("count").getAsInt());

        var carried = ReflexPlans.fallback(
                        need(NeedKind.STOCK), Facts.base().cobblestone(8).build())
                .orElseThrow();
        assertEquals(List.of("fell_tree"), tools(carried), "carried cobblestone needs no dirt");

        var partial = ReflexPlans.fallback(
                        need(NeedKind.STOCK), Facts.base().dirt(3).build())
                .orElseThrow();
        assertEquals(List.of("obtain_item", "fell_tree"), tools(partial));
        assertEquals(5, partial.get(0).args().get("count").getAsInt());
    }

    @Test
    void buildFallbackObtainsMissingMaterialBeforeBuildingWithinTheSchemaLimit() {
        var byHand =
                ReflexPlans.fallback(need(NeedKind.BUILD), Facts.base().build()).orElseThrow();
        assertEquals(List.of("obtain_item", "build_structure"), tools(byHand));
        assertEquals("minecraft:oak_planks", byHand.get(0).args().get("item").getAsString());
        assertEquals(
                ReflexPlans.MAX_OBTAIN_COUNT, byHand.get(0).args().get("count").getAsInt());
        assertTrue(byHand.get(1).args().get("gather").getAsBoolean(), "the build gathers the rest");

        var withPickaxe = ReflexPlans.fallback(
                        need(NeedKind.BUILD),
                        Facts.base()
                                .pickaxe(dev.friendai.foundation.item.Tier.WOOD)
                                .cobblestone(10)
                                .build())
                .orElseThrow();
        assertEquals(List.of("obtain_item", "build_structure"), tools(withPickaxe));
        assertEquals(
                "minecraft:cobblestone", withPickaxe.get(0).args().get("item").getAsString());
        assertEquals(
                ReflexPlans.MAX_OBTAIN_COUNT,
                withPickaxe.get(0).args().get("count").getAsInt());

        var mostlyCarried = ReflexPlans.fallback(
                        need(NeedKind.BUILD),
                        Facts.base()
                                .pickaxe(dev.friendai.foundation.item.Tier.WOOD)
                                .cobblestone(70)
                                .build())
                .orElseThrow();
        assertEquals(
                List.of("build_structure"),
                tools(mostlyCarried),
                "no queued obtain target can exceed the carried count");
        assertTrue(mostlyCarried.get(0).args().get("gather").getAsBoolean(), "the build gathers the last blocks");

        var ready = ReflexPlans.fallback(
                        need(NeedKind.BUILD), Facts.base().cobblestone(80).build())
                .orElseThrow();
        assertEquals(List.of("build_structure"), tools(ready));
        assertTrue(!ready.get(0).args().has("gather"), "ready material needs no gathering");
    }

    @Test
    void buildFallbackNeverQueuesAnObtainCountAboveSixtyFour() {
        for (int carried = 0; carried < ReflexPlans.SHELTER_BLOCKS; carried++) {
            for (boolean pickaxe : new boolean[] {false, true}) {
                Facts facts = Facts.base();
                if (pickaxe) {
                    facts.pickaxe(dev.friendai.foundation.item.Tier.WOOD).cobblestone(carried);
                } else {
                    facts.oakPlanks(carried);
                }
                var steps = ReflexPlans.fallback(need(NeedKind.BUILD), facts.build())
                        .orElseThrow();
                assertEquals("build_structure", steps.getLast().tool(), "carried " + carried);
                assertTrue(
                        steps.getLast().args().get("gather").getAsBoolean(),
                        "the build gathers the remainder for carried " + carried);
                for (ReflexStep step : steps) {
                    if (!"obtain_item".equals(step.tool())) continue;
                    int count = step.args().get("count").getAsInt();
                    assertTrue(count >= 1 && count <= 64, "count " + count + " for carried " + carried);
                }
            }
        }
    }

    @Test
    void storageFallbackObtainsChestAndPlacesItNearbyWithoutHome() {
        var steps = ReflexPlans.fallback(need(NeedKind.STORAGE), Facts.base().build())
                .orElseThrow();
        assertEquals(List.of("obtain_item", "place_block"), tools(steps));
        assertEquals("minecraft:chest", steps.get(0).args().get("item").getAsString());
        assertEquals("minecraft:chest", steps.get(1).args().get("block").getAsString());
        assertEquals(
                List.of("go_to_place", "obtain_item", "place_block"),
                tools(ReflexPlans.fallback(
                                need(NeedKind.STORAGE),
                                Facts.base().home("home", 9).build())
                        .orElseThrow()));
    }

    @Test
    void fallbackTemplates() {
        assertEquals(
                List.of("obtain_item", "fell_tree"),
                tools(ReflexPlans.fallback(need(NeedKind.STOCK), Facts.base().build())
                        .orElseThrow()));
        var farm = ReflexPlans.fallback(
                        need(NeedKind.FARM),
                        Facts.base().farm("wheat farm", "wheat", 20, 3_600_000).build())
                .orElseThrow();
        assertEquals(List.of("tend_farm"), tools(farm));
        assertEquals("wheat farm", farm.get(0).args().get("place").getAsString());
        assertEquals(
                List.of("smelt_items"),
                tools(ReflexPlans.fallback(need(NeedKind.PROCESS), Facts.base().build())
                        .orElseThrow()));
        assertTrue(ReflexPlans.fallback(need(NeedKind.EXPLORE), Facts.base().build())
                .isEmpty());
    }
}
