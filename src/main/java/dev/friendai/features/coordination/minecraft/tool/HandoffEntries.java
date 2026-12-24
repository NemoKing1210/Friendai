package dev.friendai.features.coordination.minecraft.tool;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.agent.coordination.HandoffBundle;
import dev.friendai.agent.coordination.HandoffEntry;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;

/**
 * Parses the shared handover argument shape ({@code item}/{@code count} for one line, or a bounded {@code items}
 * array for a mixed kit) and resolves an item tag to the concrete stacks the giver is actually carrying right now.
 * Resolution never writes an inventory; it only reports what can be offered.
 */
public final class HandoffEntries {
    /** A parsed request: concrete (or tag) lines, or one readable refusal. */
    public record Parsed(List<HandoffEntry> entries, String error) {
        public boolean ok() {
            return error == null;
        }
    }

    private HandoffEntries() {}

    /** Reads either {@code items:[{item,count}, ...]} or the legacy {@code item}/{@code count} pair. */
    public static Parsed parse(JsonObject args) {
        if (args == null) return new Parsed(List.of(), "handover arguments are required");
        List<HandoffEntry> raw = new ArrayList<>();
        try {
            if (args.has("items") && !args.get("items").isJsonNull()) {
                JsonElement value = args.get("items");
                if (!value.isJsonArray()) return new Parsed(List.of(), "items must be a list of item and count");
                JsonArray array = value.getAsJsonArray();
                if (array.isEmpty()) return new Parsed(List.of(), "at least one item is required");
                for (JsonElement element : array) {
                    if (!element.isJsonObject()) {
                        return new Parsed(List.of(), "each item entry must be an object with item and count");
                    }
                    JsonObject entry = element.getAsJsonObject();
                    if (!entry.has("item")
                            || !entry.get("item").isJsonPrimitive()
                            || !entry.get("item").getAsJsonPrimitive().isString()
                            || !entry.has("count")
                            || !entry.get("count").isJsonPrimitive()
                            || !entry.get("count").getAsJsonPrimitive().isNumber()) {
                        return new Parsed(List.of(), "each item entry needs an item id and an integer count");
                    }
                    raw.add(new HandoffEntry(
                            entry.get("item").getAsString(), entry.get("count").getAsInt()));
                }
            } else {
                if (!args.has("item") || !args.get("item").isJsonPrimitive() || !args.has("count")) {
                    return new Parsed(List.of(), "name an item and count, or a list of items");
                }
                JsonElement count = args.get("count");
                if (!count.isJsonPrimitive() || !count.getAsJsonPrimitive().isNumber()) {
                    return new Parsed(List.of(), "count must be an integer");
                }
                raw.add(new HandoffEntry(args.get("item").getAsString(), count.getAsInt()));
            }
            List<HandoffEntry> checked = HandoffBundle.checked(raw);
            return new Parsed(checked, null);
        } catch (IllegalArgumentException error) {
            return new Parsed(List.of(), error.getMessage());
        }
    }

    /**
     * Replaces each tag line with the concrete carried item lines it matches, keeping the requested total and never
     * spending the donor's reserved stock. Exact lines stay as they are so the ordinary admission path reports their
     * existing concrete shortage.
     */
    public static Parsed resolveForDonor(CompanionEntity donor, List<HandoffEntry> raw) {
        if (donor == null) return new Parsed(List.of(), "the giving companion is not available");
        List<HandoffEntry> resolved = new ArrayList<>();
        for (HandoffEntry line : raw) {
            if (!line.item().startsWith("#")) {
                ItemMatcher exact = ItemMatcher.parse(line.item()).orElse(null);
                if (exact == null || exact.label().startsWith("#")) {
                    return new Parsed(List.of(), "unknown item or tag: " + line.item());
                }
                resolved.add(new HandoffEntry(exact.label(), line.count()));
                continue;
            }
            ItemMatcher tag = ItemMatcher.parse(line.item()).orElse(null);
            if (tag == null) return new Parsed(List.of(), "unknown item or tag: " + line.item());
            Map<String, Integer> free = freeByConcreteId(donor, tag);
            int remaining = line.count();
            int selected = 0;
            for (Map.Entry<String, Integer> each : free.entrySet()) {
                if (remaining <= 0) break;
                int take = Math.min(remaining, each.getValue());
                if (take <= 0) continue;
                resolved.add(new HandoffEntry(each.getKey(), take));
                remaining -= take;
                selected += take;
            }
            if (remaining > 0) {
                return new Parsed(
                        List.of(),
                        "the giving companion has only " + selected + " free " + line.item()
                                + "; the rest is missing or reserved for its current work");
            }
        }
        try {
            return new Parsed(HandoffBundle.checked(resolved), null);
        } catch (IllegalArgumentException error) {
            return new Parsed(List.of(), error.getMessage());
        }
    }

    /** Free carried amount per concrete item id matching the tag, in inventory slot order. */
    private static Map<String, Integer> freeByConcreteId(CompanionEntity donor, ItemMatcher tag) {
        Map<String, Integer> held = new LinkedHashMap<>();
        for (int slot = 0; slot < donor.inventory().getContainerSize(); slot++) {
            ItemStack stack = donor.inventory().getItem(slot);
            if (!tag.test(stack)) continue;
            held.merge(itemId(stack), stack.getCount(), Integer::sum);
        }
        Map<String, Integer> free = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> each : held.entrySet()) {
            var reserve = donor.materialReserve();
            int reserved = reserve == null ? 0 : reserve.reserved(each.getKey());
            free.put(each.getKey(), Math.max(0, each.getValue() - reserved));
        }
        return free;
    }

    private static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    /** Counts matching carried items in a donor bag by one exact matcher. */
    public static int held(CompanionEntity donor, String item) {
        ItemMatcher matcher = ItemMatcher.parse(item).orElse(null);
        return matcher == null ? 0 : InventoryOps.count(donor.inventory(), matcher);
    }
}
