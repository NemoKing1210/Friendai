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
        assertEquals(List.of("b-chest"), plan.layout().get(ChestSortGroups.Group.STONE_EARTH));
        assertTrue(
                ChestSortGroups.plan(List.of(protectedChest, chestB), List.of()).converged(),
                "only sortable sorted chests remain a no-op");
        assertTrue(ChestSortGroups.plan(List.of(chestB), List.of()).converged());
    }

    @Test
    void identicalMovesToTheSameTargetKeepEveryItem() {
        var target = new ChestSortGroups.Container("a", 27, true, List.of());
        var source = new ChestSortGroups.Container(
                "b",
                3,
                true,
                List.of(
                        new ChestSortGroups.Stack("minecraft:cobblestone", 16, 64),
                        new ChestSortGroups.Stack("minecraft:cobblestone", 16, 64)));

        var plan = ChestSortGroups.plan(List.of(target, source), List.of());

        int moved = plan.moves().stream()
                .filter(move -> move.itemId().equals("minecraft:cobblestone"))
                .mapToInt(ChestSortGroups.Move::count)
                .sum();
        assertEquals(32, moved, "two identical rows are coalesced, not dropped: " + plan.moves());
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
        // The declared group order is stone/earth first, so the cobblestone takes the first chest and the bread has to
        // move on to the second; the fit is retargeted instead of looping on the full chest.
        var first = new ChestSortGroups.Container(
                "a-first", 1, true, List.of(new ChestSortGroups.Stack("minecraft:bread", 4, 64)));
        var second = new ChestSortGroups.Container(
                "b-second", 1, true, List.of(new ChestSortGroups.Stack("minecraft:cobblestone", 16, 64)));
        var plan = ChestSortGroups.plan(List.of(second, first), List.of());
        assertTrue(
                plan.moves().stream()
                        .anyMatch(m -> m.itemId().equals("minecraft:cobblestone")
                                && m.toContainer().equals("a-first")),
                "the cobblestone takes the first chest: " + plan.moves());
        assertTrue(
                plan.moves().stream()
                        .anyMatch(m -> m.itemId().equals("minecraft:bread")
                                && m.toContainer().equals("b-second")),
                "the bread is retargeted to the second chest: " + plan.moves());
        assertTrue(plan.moves().stream().noneMatch(m -> m.count() <= 0));
    }

    @Test
    void layoutIsDeterministicAndASecondPassIsAConvergedNoOp() {
        var a = new ChestSortGroups.Container(
                "a",
                2,
                true,
                List.of(
                        new ChestSortGroups.Stack("minecraft:stone", 16, 64),
                        new ChestSortGroups.Stack("minecraft:oak_log", 8, 64)));
        var b = new ChestSortGroups.Container(
                "b",
                2,
                true,
                List.of(
                        new ChestSortGroups.Stack("minecraft:stone", 16, 64),
                        new ChestSortGroups.Stack("minecraft:bread", 4, 64)));
        var first = ChestSortGroups.plan(List.of(b, a), List.of());
        assertFalse(first.moves().isEmpty());
        assertTrue(first.moves().stream().allMatch(move -> !move.fromContainer().equals(move.toContainer())));

        var state = new java.util.LinkedHashMap<String, List<ChestSortGroups.Stack>>();
        for (var container : List.of(a, b)) {
            state.put(container.id(), new java.util.ArrayList<>(container.contents()));
        }
        for (var move : first.moves()) {
            removeFrom(state.get(move.fromContainer()), move.itemId(), move.count());
            addTo(state.get(move.toContainer()), move.itemId(), move.count());
        }
        var after = new java.util.ArrayList<ChestSortGroups.Container>();
        for (var container : List.of(a, b)) {
            after.add(
                    new ChestSortGroups.Container(container.id(), container.slots(), true, state.get(container.id())));
        }
        var second = ChestSortGroups.plan(after, List.of());
        assertTrue(second.converged(), "the second pass must move nothing: " + second.moves());
        assertEquals(
                first.moves(), ChestSortGroups.plan(List.of(b, a), List.of()).moves());
    }

    private static void removeFrom(java.util.List<ChestSortGroups.Stack> stacks, String itemId, int count) {
        int left = count;
        for (int i = 0; i < stacks.size() && left > 0; ) {
            var stack = stacks.get(i);
            if (!stack.itemId().equals(itemId)) {
                i++;
                continue;
            }
            int take = Math.min(left, stack.count());
            left -= take;
            if (take == stack.count()) {
                stacks.remove(i);
            } else {
                stacks.set(i, new ChestSortGroups.Stack(stack.itemId(), stack.count() - take, stack.maxStack()));
            }
        }
    }

    private static void addTo(java.util.List<ChestSortGroups.Stack> stacks, String itemId, int count) {
        int left = count;
        for (int i = 0; i < stacks.size() && left > 0; i++) {
            var stack = stacks.get(i);
            if (!stack.itemId().equals(itemId) || stack.count() >= stack.maxStack()) continue;
            int add = Math.min(left, stack.maxStack() - stack.count());
            stacks.set(i, new ChestSortGroups.Stack(itemId, stack.count() + add, stack.maxStack()));
            left -= add;
        }
        while (left > 0) {
            int put = Math.min(left, 64);
            stacks.add(new ChestSortGroups.Stack(itemId, put, 64));
            left -= put;
        }
    }

    @Test
    void partialStacksAcrossContainersAreMergedIntoTheEarliestChest() {
        var a = new ChestSortGroups.Container(
                "a", 27, true, List.of(new ChestSortGroups.Stack("minecraft:cobblestone", 10, 64)));
        var b = new ChestSortGroups.Container(
                "b", 27, true, List.of(new ChestSortGroups.Stack("minecraft:cobblestone", 10, 64)));
        var plan = ChestSortGroups.plan(List.of(b, a), List.of());
        assertEquals(1, plan.moves().size());
        var move = plan.moves().getFirst();
        assertEquals("minecraft:cobblestone", move.itemId());
        assertEquals(10, move.count());
        assertEquals("b", move.fromContainer());
        assertEquals("a", move.toContainer());
    }

    @Test
    void spareContainersGiveEachGroupItsOwnChestAndMovesFollowTheLayout() {
        var a = new ChestSortGroups.Container(
                "a",
                27,
                true,
                List.of(
                        new ChestSortGroups.Stack("minecraft:oak_log", 8, 64),
                        new ChestSortGroups.Stack("minecraft:bread", 4, 64)));
        var b = new ChestSortGroups.Container("b", 27, true, List.of());
        var c = new ChestSortGroups.Container(
                "c", 27, true, List.of(new ChestSortGroups.Stack("minecraft:cobblestone", 16, 64)));

        var plan = ChestSortGroups.plan(List.of(c, b, a), List.of());

        assertEquals(List.of("a"), plan.layout().get(ChestSortGroups.Group.STONE_EARTH));
        assertEquals(List.of("b"), plan.layout().get(ChestSortGroups.Group.WOOD));
        assertEquals(List.of("c"), plan.layout().get(ChestSortGroups.Group.FOOD));
        assertTrue(
                plan.moves().stream()
                        .allMatch(move -> plan.layout()
                                .getOrDefault(move.group(), List.of())
                                .contains(move.toContainer())),
                "every move lands in a container the layout assigns to its group: " + plan.moves());
        var state = new java.util.LinkedHashMap<String, java.util.List<ChestSortGroups.Stack>>();
        for (var container : List.of(a, b, c)) {
            state.put(container.id(), new java.util.ArrayList<>(container.contents()));
        }
        for (var move : plan.moves()) {
            removeFrom(state.get(move.fromContainer()), move.itemId(), move.count());
            addTo(state.get(move.toContainer()), move.itemId(), move.count());
        }
        for (var container : List.of(a, b, c)) {
            var groups = state.get(container.id()).stream()
                    .map(stack -> ChestSortGroups.classify(stack.itemId()))
                    .distinct()
                    .toList();
            assertTrue(groups.size() <= 1, container.id() + " holds one group: " + groups);
        }
        var after = new java.util.ArrayList<ChestSortGroups.Container>();
        for (var container : List.of(a, b, c)) {
            after.add(
                    new ChestSortGroups.Container(container.id(), container.slots(), true, state.get(container.id())));
        }
        assertTrue(
                ChestSortGroups.plan(after, List.of()).converged(),
                "a second pass over the sorted chests moves nothing");
    }

    @Test
    void itemsThatDoNotFitBecomeLeftoversWithoutMovingTheProtectedContainer() {
        var tiny = new ChestSortGroups.Container(
                "a",
                1,
                true,
                List.of(
                        new ChestSortGroups.Stack("minecraft:bread", 4, 64),
                        new ChestSortGroups.Stack("minecraft:cobblestone", 16, 64)));
        var plan = ChestSortGroups.plan(List.of(tiny), List.of(new ChestSortGroups.Stack("minecraft:bone", 3, 64)));
        assertTrue(plan.moves().isEmpty());
        assertTrue(plan.leftovers().stream().anyMatch(s -> s.itemId().equals("minecraft:bone")));
        // The cobblestone is first in the declared group order and takes the only slot; the bread is what does not fit.
        assertTrue(plan.leftovers().stream().anyMatch(s -> s.itemId().equals("minecraft:bread")));
    }
}
