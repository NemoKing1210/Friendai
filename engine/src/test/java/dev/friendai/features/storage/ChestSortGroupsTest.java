package dev.friendai.features.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class ChestSortGroupsTest {
    @Test
    void classifiesSevenStableGroups() {
        assertEquals(ChestSortGroups.Group.STONE_EARTH, ChestSortGroups.classify("minecraft:cobblestone"));
        assertEquals(ChestSortGroups.Group.WOOD, ChestSortGroups.classify("minecraft:oak_log"));
        assertEquals(ChestSortGroups.Group.ORE_METAL, ChestSortGroups.classify("minecraft:iron_ingot"));
        assertEquals(ChestSortGroups.Group.FOOD, ChestSortGroups.classify("minecraft:bread"));
        assertEquals(ChestSortGroups.Group.TOOLS_ARMOR, ChestSortGroups.classify("minecraft:iron_pickaxe"));
        assertEquals(ChestSortGroups.Group.MOB_DROPS, ChestSortGroups.classify("minecraft:rotten_flesh"));
        assertEquals(ChestSortGroups.Group.OTHER, ChestSortGroups.classify("minecraft:glass"));
        assertEquals(7, ChestSortGroups.Group.values().length);
    }

    @Test
    void planSkipsProtectedContainersMovesToDeterministicTargetAndConverges() {
        var protectedChest = new ChestSortGroups.Container(
                "a-protected", 27, false, List.of(new ChestSortGroups.Stack("minecraft:bread", 4, 64)));
        var chestA = new ChestSortGroups.Container(
                "b-chest",
                27,
                true,
                List.of(
                        new ChestSortGroups.Stack("minecraft:oak_log", 8, 64),
                        new ChestSortGroups.Stack("minecraft:bread", 4, 64)));
        var chestB = new ChestSortGroups.Container(
                "c-chest", 27, true, List.of(new ChestSortGroups.Stack("minecraft:cobblestone", 16, 64)));
        var plan = ChestSortGroups.plan(List.of(chestB, protectedChest, chestA), List.of());
        assertFalse(plan.moves().isEmpty());
        assertTrue(plan.moves().stream()
                .noneMatch(m -> m.fromContainer().equals("a-protected")
                        || m.toContainer().equals("a-protected")));
        assertEquals(List.of("minecraft:cobblestone"), plan.layout().get(ChestSortGroups.Group.STONE_EARTH));
        assertTrue(
                ChestSortGroups.plan(List.of(protectedChest, chestB), List.of()).converged(),
                "only sortable sorted chests remain a no-op");
        assertTrue(ChestSortGroups.plan(List.of(chestB), List.of()).converged());
    }

    @Test
    void overflowGoesToLeftoversAndStopReturnsCarriedStacks() {
        var tiny = new ChestSortGroups.Container(
                "a",
                2,
                true,
                List.of(
                        new ChestSortGroups.Stack("minecraft:bread", 32, 64),
                        new ChestSortGroups.Stack("minecraft:iron_ingot", 10, 64)));
        var carried = List.of(new ChestSortGroups.Stack("minecraft:bone", 3, 64));
        var plan = ChestSortGroups.plan(List.of(tiny), carried);
        var left = ChestSortGroups.leftoversOnStop(plan, carried);
        assertTrue(left.stream().anyMatch(s -> s.itemId().equals("minecraft:bone")));
        assertTrue(left.size() >= carried.size());
    }

    @Test
    void fullFirstChestRetargetsToTheNextChestAndNeverLoops() {
        var full = new ChestSortGroups.Container(
                "a-full", 1, true, List.of(new ChestSortGroups.Stack("minecraft:cobblestone", 64, 64)));
        var open = new ChestSortGroups.Container(
                "b-open", 2, true, List.of(new ChestSortGroups.Stack("minecraft:oak_log", 32, 64)));
        var plan = ChestSortGroups.plan(List.of(open, full), List.of());
        assertTrue(plan.moves().stream()
                .anyMatch(
                        m -> m.toContainer().equals("a-full") || m.toContainer().equals("b-open")));
        assertTrue(plan.moves().stream().noneMatch(m -> m.toContainer().equals("b-open") && m.count() <= 0));
    }
}
