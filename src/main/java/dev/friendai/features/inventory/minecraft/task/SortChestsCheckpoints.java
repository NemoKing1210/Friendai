package dev.friendai.features.inventory.minecraft.task;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskState;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.RegistryOps;
import net.minecraft.world.item.ItemStack;

/**
 * Versioned checkpoint for {@link SortChestsTask}. With nothing withdrawn a reload resumes sorting from the same
 * radius (the layout pass is idempotent); with items held from an interrupted transfer the restore returns them to
 * their source instead of replaying a move.
 */
public final class SortChestsCheckpoints {
    private static final String VERSION = "v1";
    private static final String HELD_VERSION = "v2";
    private static final int MAX_HELD_STACKS = 54;
    private static final int MAX_HELD_CHARS = 5_000;

    private SortChestsCheckpoints() {}

    static String encode(int radius, BlockPos source, List<ItemStack> held, HolderLookup.Provider registries) {
        int bounded = Math.clamp(radius, 1, SortChestsTask.MAX_RADIUS);
        List<ItemStack> stacks = new ArrayList<>();
        if (held != null) {
            for (ItemStack stack : held) {
                if (stack != null && !stack.isEmpty()) stacks.add(stack);
            }
        }
        if (stacks.isEmpty()) return VERSION + "|" + bounded;
        if (source == null || registries == null || stacks.size() > MAX_HELD_STACKS) return null;
        JsonArray encoded = new JsonArray();
        for (ItemStack stack : stacks) {
            DataResult<JsonElement> json = ItemStack.CODEC.encodeStart(ops(registries), stack);
            JsonElement value = json.result().orElse(null);
            if (value == null) return null;
            encoded.add(value);
        }
        String text = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(encoded.toString().getBytes(StandardCharsets.UTF_8));
        if (text.length() > MAX_HELD_CHARS) return null;
        return HELD_VERSION + "|" + bounded + "|" + source.asLong() + "|" + text;
    }

    public static Optional<Task> sort(TaskState state, TaskContext context) {
        if (state == null
                || !SortChestsTask.TYPE.equals(state.type())
                || state.data() == null
                || state.data().isBlank()) {
            return Optional.empty();
        }
        try {
            String[] parts = state.data().split("\\|", -1);
            if (parts.length == 2 && VERSION.equals(parts[0])) {
                int radius = Integer.parseInt(parts[1]);
                if (radius < 1 || radius > SortChestsTask.MAX_RADIUS) return Optional.empty();
                return Optional.of(new SortChestsTask(radius));
            }
            if (parts.length == 4 && HELD_VERSION.equals(parts[0])) {
                int radius = Integer.parseInt(parts[1]);
                if (radius < 1 || radius > SortChestsTask.MAX_RADIUS) return Optional.empty();
                BlockPos source = BlockPos.of(Long.parseLong(parts[2]));
                HolderLookup.Provider registries = context != null && context.level() != null
                        ? context.level().registryAccess()
                        : null;
                if (registries == null) return Optional.empty();
                List<ItemStack> held = decodeHeld(parts[3], registries);
                if (held == null || held.isEmpty()) return Optional.empty();
                return Optional.of(new ReturnSortLeftoversTask(source, held));
            }
            return Optional.empty();
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }

    private static List<ItemStack> decodeHeld(String text, HolderLookup.Provider registries) {
        if (text.isEmpty() || text.length() > MAX_HELD_CHARS) return null;
        String json = new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8);
        JsonElement parsed = JsonParser.parseString(json);
        if (!parsed.isJsonArray()) return null;
        JsonArray array = parsed.getAsJsonArray();
        if (array.isEmpty() || array.size() > MAX_HELD_STACKS) return null;
        List<ItemStack> stacks = new ArrayList<>();
        for (JsonElement element : array) {
            ItemStack stack =
                    ItemStack.CODEC.parse(ops(registries), element).result().orElse(null);
            if (stack == null || stack.isEmpty()) return null;
            stacks.add(stack);
        }
        return stacks;
    }

    private static RegistryOps<JsonElement> ops(HolderLookup.Provider registries) {
        return RegistryOps.create(JsonOps.INSTANCE, registries);
    }
}
