package dev.friendai.features.acquisition;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.crafting.FakeRecipeBook;
import dev.friendai.features.crafting.Ingredient;
import dev.friendai.features.crafting.Recipe;
import dev.friendai.features.crafting.Station;
import dev.friendai.foundation.spatial.Pos;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * A local-only comparison asks whether an ingredient is obtainable where the companion stands. The tool and station
 * it needs must be planned under the same policy, or a chain that actually needs a trip is dressed up as local.
 */
class ObtainPlannerLocalComparisonTest {
    private static final String COBBLESTONE = "minecraft:cobblestone";
    private static final String RAW_IRON = "minecraft:raw_iron";
    private static final String IRON_ORE = "minecraft:iron_ore";
    private static final String GRAVEL = "minecraft:gravel";
    private static final String PLANKS = "minecraft:oak_planks";
    private static final String LATH = "test:lathe";
    private static final String TARGET = "test:choice";

    /**
     * A target with two possible ingredients. {@code minecraft:raw_iron} is cheaper in work but needs a stone
     * pickaxe whose handle is only obtainable by exploring for logs; {@code minecraft:gravel} is a slower but
     * verified local source.
     */
    private static FakeRecipeBook toolBook() {
        return FakeRecipeBook.vanillaLike()
                .add(new Recipe(
                        "test:stone_pickaxe",
                        "minecraft:stone_pickaxe",
                        1,
                        List.of(
                                Ingredient.of(COBBLESTONE),
                                Ingredient.of(COBBLESTONE),
                                Ingredient.of(COBBLESTONE),
                                Ingredient.of("minecraft:stick"),
                                Ingredient.of("minecraft:stick")),
                        Station.CRAFTING_TABLE))
                .add(new Recipe("test:choice", TARGET, 1, List.of(choice(RAW_IRON, GRAVEL)), Station.INVENTORY));
    }

    /**
     * The same shape, but the cheap ingredient is a craft at a table the companion does not have: the table is only
     * obtainable by exploring for logs, while the gravel stays local.
     */
    private static FakeRecipeBook stationBook() {
        return FakeRecipeBook.vanillaLike()
                .add(new Recipe("test:lathe", LATH, 1, List.of(Ingredient.of(PLANKS)), Station.CRAFTING_TABLE))
                .add(new Recipe("test:choice", TARGET, 1, List.of(choice(LATH, GRAVEL)), Station.INVENTORY));
    }

    /** One slot with two item alternatives, in the order the planner should compare them. */
    private static Ingredient choice(String first, String second) {
        return new Ingredient(new java.util.LinkedHashSet<>(List.of(first, second)), first);
    }

    private static FakeSourceBook sources() {
        return FakeSourceBook.vanillaLike().add(GRAVEL, new Source.Mine(GRAVEL, ToolNeed.HAND, 0.1, true, 0));
    }

    private static WorldFacts world(Map<String, Integer> blocks, Set<String> stations) {
        return new WorldFacts(blocks, Map.of(), Map.of(), Map.of(), stations, true, true);
    }

    private static boolean explores(ObtainPlan plan) {
        return plan.steps().stream().anyMatch(ObtainStep.Explore.class::isInstance);
    }

    private static boolean mines(ObtainPlan plan, String block) {
        return plan.steps().stream()
                .filter(ObtainStep.Mine.class::isInstance)
                .map(ObtainStep.Mine.class::cast)
                .anyMatch(mine -> mine.block().equals(block));
    }

    @Test
    void aLocalComparisonDoesNotBootstrapAToolThroughExploration() {
        ObtainPlan plan = ObtainPlanner.plan(
                TARGET,
                1,
                Map.of(COBBLESTONE, 3),
                toolBook(),
                sources(),
                world(Map.of(IRON_ORE, 32, GRAVEL, 64), Set.of(Station.CRAFTING_TABLE.noun())));

        assertTrue(plan.ok(), plan.missing().toString());
        assertFalse(
                explores(plan),
                "a tool chain that needs a trip must not make the ingredient look local: " + plan.steps());
        assertTrue(mines(plan, GRAVEL), "the verified local source wins: " + plan.steps());
    }

    @Test
    void aLocalComparisonDoesNotCraftAStationThroughExploration() {
        ObtainPlan plan = ObtainPlanner.plan(
                TARGET, 1, Map.of(PLANKS, 1), stationBook(), sources(), world(Map.of(GRAVEL, 64), Set.of()));

        assertTrue(plan.ok(), plan.missing().toString());
        assertFalse(
                explores(plan), "a station that needs a trip must not make the ingredient look local: " + plan.steps());
        assertTrue(mines(plan, GRAVEL), "the verified local source wins: " + plan.steps());
    }

    private static final String TORCH = "minecraft:torch";
    private static final String COAL = "minecraft:coal";
    private static final String CHARCOAL = "minecraft:charcoal";
    private static final String STICK = "minecraft:stick";
    private static final String OAK_LOG = "minecraft:oak_log";
    private static final String OAK_PLANKS = "minecraft:oak_planks";
    private static final String WOODEN_PICKAXE = "minecraft:wooden_pickaxe";

    /** A torch order that can be served by carried coal, local charcoal or a remembered coal vein. */
    private static FakeRecipeBook torchBook() {
        return FakeRecipeBook.vanillaLike()
                .add(new Recipe(
                        "test:torch_coal",
                        TORCH,
                        4,
                        List.of(Ingredient.of(STICK), Ingredient.of(COAL), Ingredient.of(COAL)),
                        Station.INVENTORY))
                .add(new Recipe(
                        "test:torch_charcoal",
                        TORCH,
                        4,
                        List.of(Ingredient.of(STICK), Ingredient.of(CHARCOAL)),
                        Station.INVENTORY))
                .add(new Recipe("test:charcoal", CHARCOAL, 2, List.of(Ingredient.of(OAK_LOG)), Station.FURNACE, 200));
    }

    private static WorldFacts torchWorld(boolean dark, boolean remembered) {
        List<ResourceCandidate> candidates = remembered
                ? List.of(new ResourceCandidate(
                        41,
                        "minecraft:coal_ore",
                        "minecraft:overworld",
                        new Pos(70, 48, 0),
                        new Pos(69, 48, 0),
                        4,
                        120,
                        false,
                        false,
                        90.0,
                        ResourceCandidate.ToolReadiness.READY,
                        ResourceCandidate.ApproachEvidence.VERIFIED,
                        60.0))
                : List.of();
        return new WorldFacts(
                        Map.of(),
                        Map.of(),
                        Map.of(OAK_PLANKS, 1),
                        Map.of(),
                        Set.of(Station.FURNACE.noun()),
                        true,
                        true,
                        candidates)
                .withDark(dark);
    }

    private static boolean visits(ObtainPlan plan) {
        return plan.steps().stream().anyMatch(ObtainStep.VisitResource.class::isInstance);
    }

    private static boolean smelts(ObtainPlan plan) {
        return plan.steps().stream().anyMatch(ObtainStep.Smelt.class::isInstance);
    }

    @Test
    void carriedCoalServesATorchOrderWithoutASupplyTrip() {
        ObtainPlan plan = ObtainPlanner.plan(
                TORCH,
                8,
                Map.of(COAL, 4, STICK, 2, OAK_LOG, 1, WOODEN_PICKAXE, 1),
                torchBook(),
                sources(),
                torchWorld(false, true));

        assertTrue(plan.ok(), plan.missing().toString());
        assertFalse(visits(plan), "carried coal needs no remembered-vein trip: " + plan.steps());
        assertFalse(smelts(plan), "carried coal needs no charcoal smelt: " + plan.steps());
        assertTrue(
                plan.steps().stream()
                        .anyMatch(step -> step instanceof ObtainStep.Craft craft
                                && craft.item().equals(TORCH)),
                plan.steps().toString());
    }

    @Test
    void duskPushesATorchOrderFromTheRememberedVeinToLocalCharcoal() {
        Map<String, Integer> inventory = Map.of(STICK, 2, OAK_LOG, 1, WOODEN_PICKAXE, 1);
        ObtainPlan day = ObtainPlanner.plan(TORCH, 8, inventory, torchBook(), sources(), torchWorld(false, true));
        ObtainPlan dusk = ObtainPlanner.plan(TORCH, 8, inventory, torchBook(), sources(), torchWorld(true, true));

        assertTrue(day.actionable(), day.missing().toString());
        assertTrue(visits(day), "in daylight the nearer remembered vein is the cheaper supply: " + day.steps());
        assertTrue(dusk.ok(), "dusk steps=" + dusk.steps() + " missing=" + dusk.missing());
        assertFalse(visits(dusk), "night travel risk makes the local charcoal route win: " + dusk.steps());
        assertTrue(smelts(dusk), "the dusk plan smelts carried logs into charcoal: " + dusk.steps());
    }

    @Test
    void wornPickaxePushesATorchOrderFromTheVeinToLocalCharcoal() {
        WorldFacts fresh = torchWorld(false, true).withToolBlocks(Map.of(WOODEN_PICKAXE, 100));
        WorldFacts worn = torchWorld(false, true).withToolBlocks(Map.of(WOODEN_PICKAXE, 1));
        Map<String, Integer> inventory = Map.of(STICK, 2, OAK_LOG, 1, WOODEN_PICKAXE, 1);

        ObtainPlan freshPlan = ObtainPlanner.plan(TORCH, 8, inventory, torchBook(), sources(), fresh);
        ObtainPlan wornPlan = ObtainPlanner.plan(TORCH, 8, inventory, torchBook(), sources(), worn);

        assertTrue(freshPlan.actionable(), freshPlan.missing().toString());
        assertTrue(visits(freshPlan), "a ready pickaxe makes the remembered vein usable: " + freshPlan.steps());
        assertTrue(wornPlan.ok(), "worn steps=" + wornPlan.steps() + " missing=" + wornPlan.missing());
        assertFalse(visits(wornPlan), "a pickaxe without durability makes the local smelt win: " + wornPlan.steps());
        assertTrue(smelts(wornPlan), wornPlan.steps().toString());
    }
}
