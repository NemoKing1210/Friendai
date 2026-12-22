package dev.friendai.features.navigation.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/**
 * Reads one carried navigation item into bounded, truthful facts: a compass points toward the world spawn in the
 * overworld (and spins in other dimensions), a clock reports day or night, a spyglass is reported as carried for a
 * {@code look_at}, and a filled map is only reported as carried because its drawing is the owner's own map data.
 */
public final class ReadNavigationItemTask implements Task {
    private final @Nullable Item wanted;
    private boolean done;
    private TaskStatus status = TaskStatus.RUNNING;
    private String summary = "";

    public ReadNavigationItemTask(@Nullable String item) {
        if (item == null || item.isBlank()) {
            this.wanted = null;
        } else {
            this.wanted = switch (item.strip().toLowerCase(java.util.Locale.ROOT)) {
                case "compass", "minecraft:compass" -> Items.COMPASS;
                case "clock", "minecraft:clock" -> Items.CLOCK;
                case "spyglass", "minecraft:spyglass" -> Items.SPYGLASS;
                case "filled_map", "minecraft:filled_map" -> Items.FILLED_MAP;
                default -> throw new IllegalArgumentException("not a navigation item: " + item);
            };
        }
    }

    @Override
    public String type() {
        return "read_navigation_item";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public void stop(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) return status;
        CompanionEntity companion = c.companion();
        Item target = wanted != null ? wanted : firstCarried(companion);
        if (target == null) {
            return finish(TaskStatus.FAILED, "I don't carry a compass, clock, spyglass or filled map");
        }
        if (wanted != null && InventoryOps.count(companion.inventory(), matcher(wanted)) == 0) {
            return finish(TaskStatus.FAILED, "I don't have " + id(wanted));
        }
        String dim = c.level().dimension().identifier().toString();
        boolean overworld = Level.OVERWORLD.identifier().toString().equals(dim);
        if (target == Items.COMPASS) {
            if (!overworld) {
                return finish(
                        TaskStatus.SUCCESS,
                        "compass spins us about; it points to the world spawn only in the overworld");
            }
            BlockPos spawn = c.level().getRespawnData().pos();
            int dx = spawn.getX() - companion.blockPosition().getX();
            int dz = spawn.getZ() - companion.blockPosition().getZ();
            String direction =
                    Math.abs(dx) >= Math.abs(dz) ? (dx >= 0 ? "east" : "west") : (dz >= 0 ? "south" : "north");
            int distance = (int) Math.round(Math.sqrt((double) dx * dx + (double) dz * dz));
            return finish(
                    TaskStatus.SUCCESS,
                    "compass points " + direction + " about " + distance + " blocks toward the world spawn at "
                            + spawn.getX() + " " + spawn.getZ());
        }
        if (target == Items.CLOCK) {
            if (!overworld) {
                return finish(TaskStatus.SUCCESS, "clock spins without meaning outside the overworld");
            }
            long time = c.level().getOverworldClockTime() % 24000L;
            boolean day = time < 12000L;
            return finish(TaskStatus.SUCCESS, "clock shows " + (day ? "day" : "night") + " (day time " + time + ")");
        }
        if (target == Items.SPYGLASS) {
            return finish(TaskStatus.SUCCESS, "carrying a spyglass; use look_at to inspect something far away");
        }
        ItemStack map = carriedMap(companion);
        if (map == null) {
            return finish(TaskStatus.FAILED, "I don't have a readable filled map");
        }
        var data = net.minecraft.world.item.MapItem.getSavedData(map, c.level());
        if (data == null) {
            return finish(
                    TaskStatus.SUCCESS,
                    "carrying a filled map with no readable data here; it may be from another world");
        }
        String mapDimension = data.dimension.identifier().toString();
        String where =
                mapDimension.equals(dim) ? "drawn for this dimension" : "drawn for " + mapDimension + ", not here";
        return finish(
                TaskStatus.SUCCESS,
                "filled map centered at " + data.centerX + " " + data.centerZ + " scale 1:" + (1 << data.scale) + " ("
                        + where + (data.locked ? ", locked" : "") + ")");
    }

    private static @Nullable ItemStack carriedMap(CompanionEntity companion) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && stack.is(Items.FILLED_MAP)) return stack;
        }
        return null;
    }

    private static @Nullable Item firstCarried(CompanionEntity companion) {
        for (Item item : new Item[] {Items.COMPASS, Items.CLOCK, Items.SPYGLASS, Items.FILLED_MAP}) {
            if (InventoryOps.count(companion.inventory(), matcher(item)) > 0) return item;
        }
        return null;
    }

    private static ItemMatcher matcher(Item item) {
        return ItemMatcher.parse(id(item)).orElseThrow();
    }

    private static String id(Item item) {
        return net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item).toString();
    }

    private TaskStatus finish(TaskStatus status, String summary) {
        this.status = status;
        this.summary = summary;
        this.done = true;
        return status;
    }

    @Override
    public String describe() {
        return wanted == null ? "reading a carried navigation item" : "reading " + id(wanted);
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
