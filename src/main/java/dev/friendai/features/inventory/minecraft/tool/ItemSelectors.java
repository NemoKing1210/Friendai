package dev.friendai.features.inventory.minecraft.tool;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.entity.CompanionEntity;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/** Resolves an item id, #tag or alternatives list into the concrete item a task should target. */
public final class ItemSelectors {
    private ItemSelectors() {}

    /**
     * Resolves {@code item} (id or #tag) followed by optional {@code alternatives} entries. A candidate the
     * companion already carries wins; otherwise the first declared candidate (or the first registry member of a
     * tag, sorted by id) is chosen.
     */
    public static String resolve(
            CompanionEntity companion, JsonObject args, String itemField, String alternativesField) {
        List<String> raw = new ArrayList<>();
        if (args.has(itemField) && !args.get(itemField).isJsonNull()) {
            raw.add(args.get(itemField).getAsString());
        }
        if (args.has(alternativesField) && !args.get(alternativesField).isJsonNull()) {
            JsonElement alternatives = args.get(alternativesField);
            if (!alternatives.isJsonArray()) {
                throw new IllegalArgumentException(alternativesField + " must be an array of item ids or #tags");
            }
            JsonArray array = alternatives.getAsJsonArray();
            if (array.size() > 8) {
                throw new IllegalArgumentException(alternativesField + " may contain at most 8 entries");
            }
            for (JsonElement entry : array) {
                if (!entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString()) {
                    throw new IllegalArgumentException(alternativesField + " entries must be strings");
                }
                raw.add(entry.getAsString());
            }
        }
        if (raw.isEmpty()) {
            throw new IllegalArgumentException("give " + itemField + " as an item id or #tag");
        }
        List<String> candidates = expand(raw);
        if (candidates.isEmpty()) {
            throw new IllegalArgumentException("no item matches " + raw);
        }
        return choose(candidates, id -> countCarried(companion, id));
    }

    /** A parsed list selector with the {@code any}/{@code all} policy. */
    public record Selection(List<String> candidates, boolean all) {
        public boolean matches(ItemStack stack) {
            if (stack == null || stack.isEmpty()) return false;
            for (String id : candidates) {
                Identifier key = Identifier.tryParse(id);
                if (key != null
                        && BuiltInRegistries.ITEM.containsKey(key)
                        && stack.is(BuiltInRegistries.ITEM.getValue(key))) return true;
            }
            return false;
        }
    }

    /** Reads an {@code item} field plus optional {@code items} list and {@code policy} (any|all). */
    public static Selection selection(JsonObject args, String itemField) {
        List<String> raw = new ArrayList<>();
        if (args.has(itemField) && !args.get(itemField).isJsonNull()) {
            raw.add(args.get(itemField).getAsString());
        }
        if (args.has("items") && !args.get("items").isJsonNull()) {
            JsonElement list = args.get("items");
            if (!list.isJsonArray()) throw new IllegalArgumentException("items must be an array of ids or #tags");
            JsonArray array = list.getAsJsonArray();
            if (array.size() > 32) throw new IllegalArgumentException("items may contain at most 32 entries");
            for (JsonElement entry : array) {
                if (!entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString()) {
                    throw new IllegalArgumentException("items entries must be strings");
                }
                raw.add(entry.getAsString());
            }
        }
        if (raw.isEmpty()) throw new IllegalArgumentException("give " + itemField + " or items");
        String policy = args.has("policy") && !args.get("policy").isJsonNull()
                ? args.get("policy").getAsString().strip().toLowerCase(java.util.Locale.ROOT)
                : "any";
        boolean all = switch (policy) {
            case "any" -> false;
            case "all" -> true;
            default -> throw new IllegalArgumentException("policy must be any or all");
        };
        return new Selection(expand(raw), all);
    }

    static String choose(List<String> candidates, java.util.function.ToIntFunction<String> carried) {
        String best = null;
        int bestCount = 0;
        for (String id : candidates) {
            int count = carried.applyAsInt(id);
            if (count > bestCount) {
                best = id;
                bestCount = count;
            }
        }
        return best != null ? best : candidates.getFirst();
    }

    public static List<String> expand(List<String> raw) {
        Set<String> result = new LinkedHashSet<>();
        for (String text : raw) {
            if (text == null || text.isBlank()) {
                throw new IllegalArgumentException("item selector entries must not be blank");
            }
            String value = text.strip();
            if (value.startsWith("#")) {
                Identifier id = Identifier.tryParse(value.substring(1));
                if (id == null) {
                    throw new IllegalArgumentException("unknown item tag: " + value);
                }
                TagKey<Item> tag = TagKey.create(Registries.ITEM, id);
                List<String> members = new ArrayList<>();
                for (var holder : BuiltInRegistries.ITEM.getTagOrEmpty(tag)) {
                    Item item = holder.value();
                    members.add(BuiltInRegistries.ITEM.getKey(item).toString());
                }
                if (members.isEmpty()) {
                    throw new IllegalArgumentException("unknown or empty item tag: " + value);
                }
                members.sort(String::compareTo);
                result.addAll(members);
            } else {
                Identifier id = Identifier.tryParse(value);
                if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
                    throw new IllegalArgumentException("unknown item: " + value);
                }
                result.add(id.toString());
            }
        }
        return List.copyOf(result);
    }

    private static int countCarried(CompanionEntity companion, String id) {
        if (companion == null) return 0;
        Identifier key = Identifier.tryParse(id);
        if (key == null || !BuiltInRegistries.ITEM.containsKey(key)) return 0;
        Item item = BuiltInRegistries.ITEM.getValue(key);
        int count = 0;
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && stack.is(item)) count += stack.getCount();
        }
        ItemStack main = companion.getMainHandItem();
        if (!main.isEmpty() && main.is(item)) count += main.getCount();
        ItemStack off = companion.getOffhandItem();
        if (!off.isEmpty() && off.is(item)) count += off.getCount();
        return count;
    }

    /** A schema array item for alternative item ids or #tags. */
    public static JsonObject alternativeItemsSchema() {
        JsonObject item = new JsonObject();
        item.addProperty("type", "string");
        item.addProperty("description", "Item id or #tag");
        return item;
    }
}
