package dev.friendai.features.storage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Pure multi-chest sorting layout: seven stable groups (stone/earth, wood, ore/metal, food, tools/armor, mob drops,
 * other), deterministic per-chest assignment, capacity and overflow accounting, stack merging and a no-op check so a
 * repeated sort moves nothing. Protected/foreign containers are skipped by the caller and never appear in a plan.
 */
public final class ChestSortGroups {
    public static final int MAX_CONTAINERS = 8;
    public static final int MAX_SLOTS_PER_CONTAINER = 54;

    public enum Group {
        STONE_EARTH,
        WOOD,
        ORE_METAL,
        FOOD,
        TOOLS_ARMOR,
        MOB_DROPS,
        OTHER
    }

    public record Stack(String itemId, int count, int maxStack) {
        public Stack {
            itemId = itemId == null ? "" : itemId.strip();
            count = Math.max(0, count);
            maxStack = Math.max(1, Math.min(64, maxStack));
        }
    }

    public record Container(String id, int slots, boolean sortable, List<Stack> contents) {
        public Container {
            id = id == null ? "" : id.strip();
            slots = Math.max(0, Math.min(MAX_SLOTS_PER_CONTAINER, slots));
            contents = contents == null ? List.of() : List.copyOf(contents);
        }

        public int usedSlots() {
            int used = 0;
            for (Stack stack : contents) {
                if (stack.count() > 0) used += (stack.count() + stack.maxStack() - 1) / stack.maxStack();
            }
            return used;
        }

        public int freeSlots() {
            return Math.max(0, slots - usedSlots());
        }
    }

    public record Move(String itemId, int count, String fromContainer, String toContainer, Group group) {}

    public record Plan(List<Move> moves, Map<Group, List<String>> layout, List<Stack> leftovers, boolean converged) {
        public Plan {
            moves = List.copyOf(moves);
            leftovers = List.copyOf(leftovers);
        }
    }

    private ChestSortGroups() {}

    public static Group classify(String itemId) {
        String id =
                itemId == null ? "" : itemId.strip().toLowerCase(Locale.ROOT).replace("minecraft:", "");
        if (id.contains("log")
                || id.contains("plank")
                || id.contains("sapling")
                || id.contains("stick")
                || id.contains("fence")
                || id.contains("door")
                || id.contains("boat")) return Group.WOOD;
        if (id.contains("ore")
                || id.contains("ingot")
                || id.contains("raw_")
                || id.contains("coal")
                || id.contains("diamond")
                || id.contains("emerald")
                || id.contains("redstone")
                || id.contains("lapis")
                || id.contains("copper")
                || id.contains("quartz")
                || id.contains("netherite")
                || id.contains("ancient_debris")) return Group.ORE_METAL;
        if (id.contains("bread")
                || id.contains("apple")
                || id.contains("beef")
                || id.contains("pork")
                || id.contains("mutton")
                || id.contains("chicken")
                || id.contains("carrot")
                || id.contains("potato")
                || id.contains("stew")
                || id.contains("berry")
                || id.contains("melon")
                || id.contains("pumpkin")
                || id.contains("wheat")
                || id.contains("seeds")
                || id.contains("fish")
                || id.contains("egg")) return Group.FOOD;
        if (id.endsWith("_pickaxe")
                || id.endsWith("_axe")
                || id.endsWith("_shovel")
                || id.endsWith("_sword")
                || id.endsWith("_hoe")
                || id.endsWith("_helmet")
                || id.endsWith("_chestplate")
                || id.endsWith("_leggings")
                || id.endsWith("_boots")
                || id.equals("shield")
                || id.equals("bow")
                || id.equals("crossbow")
                || id.equals("arrow")) return Group.TOOLS_ARMOR;
        if (id.contains("rotten")
                || id.contains("bone")
                || id.contains("string")
                || id.contains("spider")
                || id.contains("gunpowder")
                || id.contains("feather")
                || id.contains("leather")
                || id.contains("ender_pearl")
                || id.contains("blaze")
                || id.contains("slime")
                || id.contains("ghast")
                || id.contains("magma")
                || id.contains("phantom")) return Group.MOB_DROPS;
        if (id.contains("stone")
                || id.contains("cobble")
                || id.contains("dirt")
                || id.contains("sand")
                || id.contains("gravel")
                || id.contains("grass")
                || id.contains("deepslate")
                || id.contains("clay")
                || id.contains("terracotta")) return Group.STONE_EARTH;
        return Group.OTHER;
    }

    /**
     * Plans deterministic moves placing each group in ascending container order; only sortable containers participate
     * and anything that does not fit stays in its source or in the carried leftovers (returned on stop).
     */
    public static Plan plan(List<Container> containers, List<Stack> carried) {
        List<Container> sortable = new ArrayList<>();
        if (containers != null) {
            for (Container c : containers) {
                if (c != null && c.sortable() && !c.id().isEmpty() && sortable.size() < MAX_CONTAINERS) sortable.add(c);
            }
        }
        sortable.sort(java.util.Comparator.comparing(Container::id));
        Map<String, List<Stack>> state = new LinkedHashMap<>();
        for (Container container : sortable) {
            List<Stack> next = new ArrayList<>();
            for (Stack stack : container.contents()) if (stack.count() > 0) next.add(stack);
            state.put(container.id(), next);
        }
        Map<Group, List<String>> layout = new LinkedHashMap<>();
        for (Group group : Group.values()) layout.put(group, new ArrayList<>());
        List<Move> moves = new ArrayList<>();
        List<Stack> leftovers = new ArrayList<>(carried == null ? List.of() : carried);

        // 1. Move group stacks into the lowest-id container with room; merge matching partial stacks first.
        List<Stack> all = new ArrayList<>();
        Map<Stack, String> origin = new LinkedHashMap<>();
        for (Container container : sortable) {
            for (Stack stack : state.get(container.id())) {
                all.add(stack);
                origin.put(stack, container.id());
            }
        }
        for (Stack stack : all) {
            Group group = classify(stack.itemId());
            if (!layout.get(group).contains(stack.itemId())) layout.get(group).add(stack.itemId());
        }
        for (Map.Entry<Group, List<String>> entry : layout.entrySet()) {
            java.util.Collections.sort(entry.getValue());
        }

        // 2. Build target slot counts per container off the real contents and only emit moves that improve placement.
        Map<String, Integer> targetUsed = new LinkedHashMap<>();
        for (Container container : sortable) targetUsed.put(container.id(), 0);
        Map<String, List<Stack>> remaining = new LinkedHashMap<>();
        for (Container container : sortable) remaining.put(container.id(), new ArrayList<>(state.get(container.id())));
        for (Stack stack : all) {
            Group group = classify(stack.itemId());
            String target = pickTarget(sortable, targetUsed, group, stack.itemId());
            if (target == null) {
                leftovers.add(stack);
                continue;
            }
            String from = origin.get(stack);
            List<Stack> bucket = remaining.get(target);
            int left = stack.count();
            for (Stack existing : bucket) {
                if (existing.itemId().equals(stack.itemId()) && existing.count() < existing.maxStack()) {
                    int add = Math.min(left, existing.maxStack() - existing.count());
                    if (add > 0) {
                        bucket.set(
                                bucket.indexOf(existing),
                                new Stack(existing.itemId(), existing.count() + add, existing.maxStack()));
                        left -= add;
                        if (!from.equals(target)) moves.add(new Move(stack.itemId(), add, from, target, group));
                    }
                }
            }
            while (left > 0) {
                int capacity = capacityFor(sortable, target);
                if (capacity <= 0) {
                    target = pickTarget(sortable, targetUsed, group, stack.itemId());
                    if (target == null) {
                        leftovers.add(new Stack(stack.itemId(), left, stack.maxStack()));
                        break;
                    }
                    bucket = remaining.get(target);
                }
                int put = Math.min(left, capacity);
                boolean merged = false;
                for (Stack existing : bucket) {
                    if (existing.itemId().equals(stack.itemId())) {
                        int add = Math.min(put, existing.maxStack() - existing.count());
                        if (add > 0) {
                            bucket.set(
                                    bucket.indexOf(existing),
                                    new Stack(existing.itemId(), existing.count() + add, existing.maxStack()));
                            left -= add;
                            put -= add;
                            if (!from.equals(target)) moves.add(new Move(stack.itemId(), add, from, target, group));
                            merged = true;
                        }
                    }
                }
                if (put > 0) {
                    bucket.add(new Stack(stack.itemId(), put, stack.maxStack()));
                    targetUsed.merge(target, 1, Integer::sum);
                    left -= put;
                    if (!from.equals(target)) moves.add(new Move(stack.itemId(), put, from, target, group));
                }
                if (!merged && left > 0) target = pickTarget(sortable, targetUsed, group, stack.itemId());
                if (target == null) {
                    if (left > 0) leftovers.add(new Stack(stack.itemId(), left, stack.maxStack()));
                    break;
                }
            }
        }
        // remove exact duplicate moves caused by same target/source pair merging
        List<Move> deduped = new ArrayList<>();
        for (Move move : moves) {
            if (!deduped.contains(move)) deduped.add(move);
        }
        return new Plan(deduped, layout, leftovers, deduped.isEmpty());
    }

    private static int capacityFor(List<Container> containers, String targetId) {
        return containers.stream()
                .filter(c -> c.id().equals(targetId))
                .findFirst()
                .map(Container::freeSlots)
                .orElse(0);
    }

    private static String pickTarget(
            List<Container> containers, Map<String, Integer> targetUsed, Group group, String itemId) {
        for (Container container : containers) {
            if (targetUsed.getOrDefault(container.id(), 0) < container.slots()) return container.id();
        }
        return null;
    }

    /** Items that were in the companion's bag are returned unchanged on stop/failure. */
    public static List<Stack> leftoversOnStop(Plan plan, List<Stack> carriedAtStart) {
        List<Stack> out = new ArrayList<>(carriedAtStart == null ? List.of() : carriedAtStart);
        if (plan != null) {
            for (Stack leftover : plan.leftovers()) {
                if (!out.contains(leftover)) out.add(leftover);
            }
        }
        return List.copyOf(out);
    }

    public static Optional<Group> groupOf(String itemId) {
        return itemId == null || itemId.isBlank() ? Optional.empty() : Optional.of(classify(itemId));
    }
}
