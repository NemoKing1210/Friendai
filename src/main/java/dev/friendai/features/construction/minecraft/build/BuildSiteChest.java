package dev.friendai.features.construction.minecraft.build;

import dev.friendai.features.construction.blueprint.Blueprint;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/** Filtering and row arithmetic for a site chest that supplies one unfinished build. */
public final class BuildSiteChest {
    /** Hard chest size; a double chest is still bounded to one 27-slot site chest. */
    public static final int SLOTS = 27;

    private BuildSiteChest() {}

    /** Item types the blueprint still expects, from every non-air cell of its remaining plan. */
    public static Set<Item> neededTypes(BlueprintStore.InProgress record) {
        return neededTypes(record, List.of());
    }

    /** The same types plus the foundation fill cells the site still needs. */
    public static Set<Item> neededTypes(BlueprintStore.InProgress record, List<Placement.PlacedSpec> foundation) {
        Set<Item> types = new LinkedHashSet<>();
        Blueprint blueprint = record.blueprint();
        List<Placement.PlacedSpec> all =
                Placement.at(blueprint, record.origin(), record.rotation()).specs();
        Set<net.minecraft.core.BlockPos> remaining = new LinkedHashSet<>(record.remaining());
        for (Placement.PlacedSpec spec : all) {
            if (spec.wanted().isAir()) continue;
            if (!remaining.isEmpty() && !remaining.contains(spec.pos())) continue;
            types.add(Materials.itemFor(spec.wanted()));
        }
        if (foundation != null) {
            for (Placement.PlacedSpec spec : foundation) {
                if (!spec.wanted().isAir()) types.add(Materials.itemFor(spec.wanted()));
            }
        }
        return Set.copyOf(types);
    }

    /**
     * Removes every stack whose item is not in {@code needed}, handing each removed stack to {@code overflow} and
     * returning how many slots were cleared. Needed stacks stay untouched, including any surplus left after the
     * build consumed what it needed, so completion can leave them in the chest.
     */
    public static int filter(Container container, Set<Item> needed, Consumer<ItemStack> overflow) {
        int removed = 0;
        int slots = Math.min(Math.max(0, container.getContainerSize()), SLOTS);
        for (int slot = 0; slot < slots; slot++) {
            ItemStack stack = container.getItem(slot);
            if (stack.isEmpty() || needed.contains(stack.getItem())) {
                continue;
            }
            overflow.accept(stack.copy());
            container.setItem(slot, ItemStack.EMPTY);
            removed++;
        }
        if (removed > 0 && container instanceof net.minecraft.world.level.block.entity.BaseContainerBlockEntity) {
            container.setChanged();
        }
        return removed;
    }

    /** Needed, carried and stored counts for each needed item, sorted by item id. */
    public static List<Row> rows(Map<Item, Integer> needed, Map<Item, Integer> carried, Container chest) {
        List<Row> rows = new ArrayList<>();
        List<Map.Entry<Item, Integer>> entries = new ArrayList<>(needed.entrySet());
        entries.sort(java.util.Comparator.comparing(
                entry -> BuiltInRegistries.ITEM.getKey(entry.getKey()).toString()));
        for (Map.Entry<Item, Integer> entry : entries) {
            String id = BuiltInRegistries.ITEM.getKey(entry.getKey()).toString();
            rows.add(new Row(
                    id, entry.getValue(), carried.getOrDefault(entry.getKey(), 0), count(chest, entry.getKey())));
        }
        return List.copyOf(rows);
    }

    public static int count(Container container, Item item) {
        int total = 0;
        int slots = Math.min(Math.max(0, container.getContainerSize()), SLOTS);
        for (int slot = 0; slot < slots; slot++) {
            ItemStack stack = container.getItem(slot);
            if (!stack.isEmpty() && stack.getItem() == item) total += stack.getCount();
        }
        return total;
    }

    /** One material row shown by the board. */
    public record Row(String itemId, int needed, int carried, int stored) {}
}
