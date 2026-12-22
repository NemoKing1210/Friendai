package dev.friendai.features.cooking.minecraft.task;

import dev.friendai.features.cooking.minecraft.CookingWait;
import dev.friendai.features.crafting.Station;
import dev.friendai.features.crafting.StationPolicy;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskState;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;

/**
 * Checkpoint decoding for {@link SmeltTask}, contributed beside its definition in {@code CookingTools}. Only a
 * waiting batch restores: its inputs are already committed to the stations, so repeating the request would load a
 * second batch. Everything before the wait is planned again from the world.
 */
public final class CookingCheckpoints {
    private static final String VERSION = "v2";
    /** The format a build before the saved cooking time wrote; its last field does not exist. */
    private static final String OLD_VERSION = "v1";

    private static final int OLD_FIELDS = 20;
    private static final int FIELDS = 21;

    private CookingCheckpoints() {}

    /**
     * One id or {@code #tag} becomes the same matcher the tool built; a comma list is a multi-item batch (cooked food)
     * and is rebuilt as the set it was saved from.
     */
    private static Optional<ItemMatcher> parseInput(String saved) {
        if (saved.isEmpty()) return Optional.empty();
        if (!saved.contains(",")) return ItemMatcher.parse(saved);
        Set<String> ids = new LinkedHashSet<>();
        for (String id : saved.split(",", -1)) {
            if (id.isEmpty()
                    || Identifier.tryParse(id) == null
                    || !BuiltInRegistries.ITEM.containsKey(Identifier.parse(id))) {
                return Optional.empty();
            }
            ids.add(id);
        }
        return ids.isEmpty() ? Optional.empty() : Optional.of(new SmeltTask.SetMatcher(Set.copyOf(ids)));
    }

    /** @param factory the runtime's ingredient source, so a restored batch can still place a station it needs */
    public static Optional<Task> smelt(TaskState state, TaskContext context) {
        return smelt(state, context, CraftingTaskFactory.UNAVAILABLE);
    }

    /**
     * A {@code cook_food} checkpoint wraps the same waiting smelt data. The inner batch is restored exactly as a
     * standalone smelt would be, then wrapped so the outer task continues collecting the same batch.
     */
    public static Optional<Task> cookFood(TaskState state, TaskContext context, CraftingTaskFactory factory) {
        String data = state == null ? "" : state.data();
        String prefix = "cook_food-v1|";
        if (data == null || !data.startsWith(prefix)) return Optional.empty();
        String[] head = data.substring(prefix.length()).split("\\|", 5);
        if (head.length != 5) return Optional.empty();
        try {
            int count = Integer.parseInt(head[0]);
            CookingWait wait = CookingWait.valueOf(head[1]);
            StationPolicy policy = StationPolicy.valueOf(head[2]);
            int waitLimit = Integer.parseInt(head[3]);
            String inner = head[4];
            if (count < 1) return Optional.empty();
            Task innerTask =
                    smelt(new TaskState("smelt_items", inner), context, factory).orElse(null);
            if (!(innerTask instanceof SmeltTask smelt)) return Optional.empty();
            return Optional.of(CookFoodTask.restored(count, wait, policy, waitLimit, factory, smelt));
        } catch (RuntimeException malformed) {
            return Optional.empty();
        }
    }

    public static Optional<Task> smelt(TaskState state, TaskContext context, CraftingTaskFactory factory) {
        try {
            String[] parts = state.data().split("\\|", -1);
            boolean current = VERSION.equals(parts[0]) && parts.length == FIELDS;
            // A checkpoint from the older build still restores: it simply has no saved cooking time, which was the
            // case it always ran with anyway.
            boolean legacy = OLD_VERSION.equals(parts[0]) && parts.length == OLD_FIELDS;
            if (!current && !legacy) {
                return Optional.empty();
            }
            Optional<ItemMatcher> input = parseInput(parts[1]);
            int count = Integer.parseInt(parts[2]);
            CookingWait waitRequest = CookingWait.valueOf(parts[3]);
            int requested = Integer.parseInt(parts[4]);
            int loaded = Integer.parseInt(parts[5]);
            int stations = Integer.parseInt(parts[6]);
            int collected = Integer.parseInt(parts[7]);
            int waitTicks = Integer.parseInt(parts[8]);
            int unstarted = Integer.parseInt(parts[9]);
            Station kind = Station.valueOf(parts[10]);
            StationPolicy policy = StationPolicy.valueOf(parts[11]);
            int waitLimit = Integer.parseInt(parts[12]);
            int cookTicks = legacy ? 0 : Integer.parseInt(parts[13]);
            int base = legacy ? 13 : 14;
            Optional<ItemMatcher> fuel = parts[base].isEmpty() ? Optional.empty() : ItemMatcher.parse(parts[base]);
            String unstartedReason = parts[base + 1].isEmpty() ? null : parts[base + 1];
            String fuelNote = parts[base + 2].isEmpty() ? null : parts[base + 2];
            String outputId = parts[base + 3].isEmpty() ? null : parts[base + 3];
            // A waiting batch has already chosen its station and loaded its inputs, so the result is fixed by what
            // is in the furnace; the expected output only guides planning and is not restored.
            // saveData only writes a batch that is really waiting, whether the caller asked for WAIT or AUTO decided
            // to wait; requiring WAIT here rejected every AUTO batch (and every campfire one) on reload.
            if (input.isEmpty()
                    || (parts[base].isEmpty() != fuel.isEmpty())
                    || (waitRequest != CookingWait.WAIT && waitRequest != CookingWait.AUTO)
                    || !kind.isCooking()
                    || count < 1
                    || requested < 1
                    || loaded < 0
                    || loaded > requested
                    || stations < 1
                    || stations > SmeltTask.MAX_FURNACES
                    || collected < 0
                    || waitTicks < 0
                    || unstarted < 0) {
                return Optional.empty();
            }
            Set<String> expected = new LinkedHashSet<>();
            if (!parts[base + 4].isEmpty()) {
                for (String id : parts[base + 4].split(";")) {
                    if (Identifier.tryParse(id) == null) return Optional.empty();
                    expected.add(id);
                }
            }
            List<ItemStack> waiting = new ArrayList<>();
            if (!parts[base + 5].isEmpty()) {
                for (String entry : parts[base + 5].split(";")) {
                    String[] fields = entry.split(",", -1);
                    if (fields.length != 2 || Identifier.tryParse(fields[0]) == null) return Optional.empty();
                    Identifier id = Identifier.parse(fields[0]);
                    if (!BuiltInRegistries.ITEM.containsKey(id)) return Optional.empty();
                    int amount = Integer.parseInt(fields[1]);
                    if (amount < 1) return Optional.empty();
                    waiting.add(new ItemStack(BuiltInRegistries.ITEM.getValue(id), amount));
                }
            }
            List<SmeltTask.Target> targets = new ArrayList<>();
            if (!parts[base + 6].isEmpty()) {
                for (String entry : parts[base + 6].split(";")) {
                    String[] fields = entry.split(",", -1);
                    if (fields.length != 2) return Optional.empty();
                    BlockPos pos = BlockPos.of(Long.parseLong(fields[0]));
                    if (!"true".equals(fields[1]) && !"false".equals(fields[1])) return Optional.empty();
                    boolean placedByMe = Boolean.parseBoolean(fields[1]);
                    // A campfire is a waiting station too; requiring a furnace here made every campfire batch fail to
                    // restore after a reload.
                    if (context.level().getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity furnace) {
                        targets.add(new SmeltTask.Target(pos, furnace, placedByMe));
                    } else if (context.level().getBlockEntity(pos)
                            instanceof net.minecraft.world.level.block.entity.CampfireBlockEntity) {
                        targets.add(new SmeltTask.Target(pos, null, placedByMe));
                    } else {
                        return Optional.empty();
                    }
                }
            }
            // A batch saved with a zero-loaded target restores the stations that still hold it; the count the task
            // waits with is the number of stations it actually has, not the number it originally claimed.
            if (targets.isEmpty()) return Optional.empty();
            return Optional.of(SmeltTask.resumed(
                    input.get(),
                    count,
                    waitRequest,
                    fuel.orElse(null),
                    policy,
                    waitLimit,
                    factory,
                    kind,
                    requested,
                    loaded,
                    Math.min(stations, targets.size()),
                    collected,
                    waitTicks,
                    unstarted,
                    unstartedReason,
                    fuelNote,
                    outputId,
                    List.copyOf(expected),
                    waiting,
                    targets,
                    cookTicks));
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }
}
