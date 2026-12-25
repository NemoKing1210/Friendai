package dev.friendai.features.crafting.minecraft.task;

import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.interact.MenuBlockTask;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.CartographyTableMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.jetbrains.annotations.Nullable;

/** Copies, expands or locks one selected carried filled map at a reachable cartography table through its menu. */
public final class MapOperationTask extends MenuBlockTask {
    public enum Operation {
        COPY,
        EXPAND,
        LOCK
    }

    private final Operation operation;
    private final @Nullable ItemMatcher mapItem;
    private final @Nullable Integer mapId;

    public MapOperationTask(
            String operation, @Nullable ItemMatcher mapItem, @Nullable Integer mapId, @Nullable BlockPos table) {
        super(net.minecraft.world.level.block.Blocks.CARTOGRAPHY_TABLE, "cartography table", table);
        if (operation == null || operation.isBlank()) throw new IllegalArgumentException("an operation is required");
        String normalized = operation.strip().toLowerCase(Locale.ROOT);
        this.operation = switch (normalized) {
            case "copy", "duplicate" -> Operation.COPY;
            case "expand", "scale", "zoom" -> Operation.EXPAND;
            case "lock" -> Operation.LOCK;
            default -> throw new IllegalArgumentException("map operation must be copy, expand or lock: " + operation);
        };
        this.mapItem = mapItem;
        this.mapId = mapId;
    }

    @Override
    public String type() {
        return "map_operation";
    }

    @Override
    public String describe() {
        return operation.name().toLowerCase(Locale.ROOT) + "ing a filled map at a cartography table";
    }

    @Override
    protected TaskStatus operate(TaskContext c, BlockPos pos) {
        var companion = c.companion();
        int mapSlot = findMap(c);
        if (mapSlot < 0) return fail("I'm not carrying the selected filled map");
        ItemStack mapStack = companion.inventory().getItem(mapSlot);
        MapItemSavedData before = MapItem.getSavedData(mapStack, c.level());
        if (before == null) return fail("the carried filled map has no readable map data here");
        Item secondItem = switch (operation) {
            case COPY -> Items.MAP;
            case EXPAND -> Items.PAPER;
            case LOCK -> Items.GLASS_PANE;
        };
        int secondSlot = findItem(companion, secondItem, mapSlot);
        if (secondSlot < 0) {
            return fail("I need " + net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(secondItem) + " to "
                    + operation.name().toLowerCase(Locale.ROOT) + " the map");
        }
        if (operation == Operation.EXPAND) {
            if (before.locked) return fail("the filled map is locked and cannot be expanded");
            if (before.scale >= 4) return fail("the filled map is already at its maximum scale");
        }
        if (operation == Operation.LOCK && before.locked) return fail("the filled map is already locked");

        if (!(companion.hands().openMenu(pos) instanceof CartographyTableMenu menu)) {
            return fail("the cartography table at " + coords(pos) + " would not open");
        }
        ServerPlayer player = companion.hands().player();
        ItemStack placedMap = mapStack.copyWithCount(1);
        ItemStack placedSecond = companion.inventory().getItem(secondSlot).copyWithCount(1);
        companion.inventory().removeItem(mapSlot, 1);
        companion.inventory().removeItem(secondSlot, 1);
        companion.inventory().setChanged();
        menu.getSlot(CartographyTableMenu.MAP_SLOT).set(placedMap);
        menu.getSlot(CartographyTableMenu.ADDITIONAL_SLOT).set(placedSecond);

        ItemStack result = menu.getSlot(CartographyTableMenu.RESULT_SLOT).getItem();
        if (result.isEmpty()) {
            return fail("the cartography table cannot " + operation.name().toLowerCase(Locale.ROOT) + " this map");
        }
        if (operation == Operation.COPY && result.getCount() < 2) {
            return fail("the cartography table did not produce a map copy");
        }
        var originalId = mapStack.get(DataComponents.MAP_ID);
        ItemStack collected = menu.quickMoveStack(player, CartographyTableMenu.RESULT_SLOT);
        if (collected.isEmpty()) return fail("the cartography result could not be collected");

        ItemStack produced = findProduced(player, originalId);
        if (produced == null) return fail("the cartography result did not reach the companion");
        if (operation == Operation.COPY) {
            if (produced.getCount() < 2) return fail("the map copy did not preserve both map items");
            if (originalId == null || !originalId.equals(produced.get(DataComponents.MAP_ID))) {
                return fail("the map copy does not share the original map identity");
            }
        } else {
            MapItemSavedData after = MapItem.getSavedData(produced, c.level());
            if (after == null) return fail("the produced map has no readable data");
            if (operation == Operation.EXPAND) {
                if (after.scale != before.scale + 1) {
                    return fail("the map did not expand from scale " + before.scale + " to " + (before.scale + 1)
                            + " (got " + after.scale + ")");
                }
                if (after.locked) return fail("the expanded map unexpectedly became locked");
            } else {
                if (!after.locked) return fail("the map was not locked");
                if (after.scale != before.scale) return fail("locking changed the map scale");
            }
        }
        companion.inventory().setChanged();
        summary = operation.name().toLowerCase(Locale.ROOT) + "ed the filled map at " + coords(pos);
        return TaskStatus.SUCCESS;
    }

    private @Nullable ItemStack findProduced(ServerPlayer player, Object originalId) {
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.isEmpty() || !stack.is(Items.FILLED_MAP)) continue;
            if (operation == Operation.COPY) {
                if (stack.getCount() >= 2 && originalId != null && originalId.equals(stack.get(DataComponents.MAP_ID)))
                    return stack;
            } else if (MapItem.getSavedData(stack, player.level()) != null
                    && (originalId == null || !originalId.equals(stack.get(DataComponents.MAP_ID)))) {
                // Expand and lock assign a new map identity; the original id belongs to the consumed map.
                return stack;
            }
        }
        return null;
    }

    private int findMap(TaskContext c) {
        var inventory = c.companion().inventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack.isEmpty() || !stack.is(Items.FILLED_MAP) || !stack.has(DataComponents.MAP_ID)) continue;
            if (mapItem != null && !mapItem.test(stack)) continue;
            if (mapId != null) {
                Integer id =
                        stack.get(DataComponents.MAP_ID) instanceof net.minecraft.world.level.saveddata.maps.MapId value
                                ? value.id()
                                : null;
                if (id == null || !id.equals(mapId)) continue;
            }
            return i;
        }
        return -1;
    }

    private static int findItem(dev.friendai.entity.CompanionEntity companion, Item item, int exclude) {
        var inventory = companion.inventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (i == exclude) continue;
            ItemStack stack = inventory.getItem(i);
            if (!stack.isEmpty() && stack.is(item)) return i;
        }
        return -1;
    }

    private TaskStatus fail(String reason) {
        summary = reason;
        return TaskStatus.FAILED;
    }
}
