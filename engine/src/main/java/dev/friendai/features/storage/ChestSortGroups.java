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

    private static final class BucketStack {
        private final String itemId;
        private int count;
        private final int maxStack;

        private BucketStack(String itemId, int count, int maxStack) {
            this.itemId = itemId;
            this.count = count;
            this.maxStack = maxStack;
        }
    }

    private record Portion(Stack stack, String origin, Group group, int order) {}

    /**
     * Plans deterministic moves placing every stack in the declared group order; only sortable containers
     * participate and anything that does not fit stays in its source or in the carried leftovers (returned on stop).
     * Containers are assigned to groups in the declared order, so kinds stay in their own container while spare
     * containers remain, and a second pass over the resulting layout produces no moves. The layout names the
     * containers that hold each group.
     */
    public static Plan plan(List<Container> containers, List<Stack> carried) {
        List<Container> sortable = new ArrayList<>();
        if (containers != null) {
            for (Container c : containers) {
                if (c != null && c.sortable() && !c.id().isEmpty() && sortable.size() < MAX_CONTAINERS) sortable.add(c);
            }
        }
        sortable.sort(java.util.Comparator.comparing(Container::id));
        Map<Group, List<String>> layout = new LinkedHashMap<>();
        for (Group group : Group.values()) layout.put(group, new ArrayList<>());
        List<Move> moves = new ArrayList<>();
        List<Stack> leftovers = new ArrayList<>(carried == null ? List.of() : carried);
        if (sortable.isEmpty()) return new Plan(moves, layout, leftovers, true);

        List<Portion> portions = new ArrayList<>();
        int order = 0;
        for (Container container : sortable) {
            for (Stack stack : container.contents()) {
                if (stack.count() <= 0) continue;
                Group group = classify(stack.itemId());
                portions.add(new Portion(stack, container.id(), group, order++));
            }
        }
        // A stable order: the declared group order (STONE_EARTH first), ties by item id and source container.
        portions.sort(java.util.Comparator.<Portion, Integer>comparing(
                        portion -> portion.group().ordinal())
                .thenComparing(portion -> portion.stack().itemId())
                .thenComparing(portion -> portion.origin())
                .thenComparingInt(Portion::order));

        Map<String, List<BucketStack>> placed = new LinkedHashMap<>();
        for (Container container : sortable) placed.put(container.id(), new ArrayList<>());
        Map<String, Group> assigned = new LinkedHashMap<>();
        for (Portion portion : portions) {
            String itemId = portion.stack().itemId();
            int maxStack = portion.stack().maxStack();
            int left = portion.stack().count();
            String from = portion.origin();
            Group group = portion.group();
            while (left > 0) {
                String target = pickTarget(sortable, placed, assigned, group, itemId);
                if (target == null) {
                    leftovers.add(new Stack(itemId, left, maxStack));
                    break;
                }
                assigned.putIfAbsent(target, group);
                List<BucketStack> bucket = placed.get(target);
                int before = left;
                for (BucketStack existing : bucket) {
                    if (left <= 0) break;
                    if (!existing.itemId.equals(itemId) || existing.count >= existing.maxStack) continue;
                    int add = Math.min(left, existing.maxStack - existing.count);
                    existing.count += add;
                    left -= add;
                    if (!from.equals(target)) moves.add(new Move(itemId, add, from, target, group));
                }
                int free = freeSlots(sortable, target, placed);
                while (free > 0 && left > 0) {
                    int put = Math.min(left, maxStack);
                    bucket.add(new BucketStack(itemId, put, maxStack));
                    left -= put;
                    free--;
                    if (!from.equals(target)) moves.add(new Move(itemId, put, from, target, group));
                }
                if (left == before) {
                    leftovers.add(new Stack(itemId, left, maxStack));
                    break;
                }
            }
        }
        // One physical move per origin, destination and item: identical rows are coalesced by summing their
        // counts, not silently dropped, so the plan moves everything it counted.
        java.util.LinkedHashMap<String, Move> unique = new java.util.LinkedHashMap<>();
        for (Move move : moves) {
            String key = move.itemId() + "|" + move.fromContainer() + "|" + move.toContainer() + "|" + move.group();
            unique.merge(
                    key,
                    move,
                    (first, second) -> new Move(
                            first.itemId(),
                            first.count() + second.count(),
                            first.fromContainer(),
                            first.toContainer(),
                            first.group()));
        }
        List<Move> deduped = List.copyOf(unique.values());
        Map<Group, List<String>> containersByGroup = new LinkedHashMap<>();
        for (Group group : Group.values()) containersByGroup.put(group, new ArrayList<>());
        for (Container container : sortable) {
            for (BucketStack stack : placed.get(container.id())) {
                List<String> ids = containersByGroup.get(classify(stack.itemId));
                if (!ids.contains(container.id())) ids.add(container.id());
            }
        }
        return new Plan(deduped, containersByGroup, leftovers, deduped.isEmpty());
    }

    private static int freeSlots(List<Container> containers, String targetId, Map<String, List<BucketStack>> placed) {
        Container container = containers.stream()
                .filter(c -> c.id().equals(targetId))
                .findFirst()
                .orElse(null);
        if (container == null) return 0;
        int used = placed.getOrDefault(targetId, List.of()).size();
        return Math.max(0, container.slots() - used);
    }

    /**
     * Destination for one portion: a container already holding a stack of this item that still has room, then the
     * container assigned to this group while it has room, then an unassigned container while spare containers remain,
     * and only once every container belongs to a group does a full group spill into another container's free slots.
     */
    private static String pickTarget(
            List<Container> containers,
            Map<String, List<BucketStack>> placed,
            Map<String, Group> assigned,
            Group group,
            String itemId) {
        for (Container container : containers) {
            for (BucketStack stack : placed.get(container.id())) {
                if (stack.itemId.equals(itemId) && stack.count < stack.maxStack) return container.id();
            }
        }
        for (Container container : containers) {
            if (group.equals(assigned.get(container.id())) && freeSlots(containers, container.id(), placed) > 0) {
                return container.id();
            }
        }
        for (Container container : containers) {
            if (!assigned.containsKey(container.id()) && freeSlots(containers, container.id(), placed) > 0) {
                return container.id();
            }
        }
        for (Container container : containers) {
            if (freeSlots(containers, container.id(), placed) > 0) return container.id();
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
