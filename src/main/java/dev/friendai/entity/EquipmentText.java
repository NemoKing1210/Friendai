package dev.friendai.entity;

import dev.friendai.agent.perception.GearStatus;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.ItemEnchantments;

/** One bounded, LLM-facing label per item stack: its id plus wear and enchantments when those say something. */
public final class EquipmentText {
    /** Longest equipment line kept in perception; the rest of the state stays readable beside it. */
    public static final int MAX_LINE = 320;

    private EquipmentText() {}

    /** The item id followed by the gear suffix; an undamaged, unenchanted stack stays a bare name. */
    public static String itemLabel(ItemStack stack) {
        String name = itemName(stack);
        if (stack.isEmpty()) {
            return name;
        }
        boolean damageable = stack.isDamageableItem();
        GearStatus status = new GearStatus(
                damageable ? stack.getDamageValue() : 0, damageable ? stack.getMaxDamage() : 0, enchantments(stack));
        return name + status.suffix();
    }

    /** Short item id: the path for vanilla items, the full id otherwise. */
    public static String itemName(ItemStack stack) {
        Identifier id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return id.getNamespace().equals("minecraft") ? id.getPath() : id.toString();
    }

    /** Keeps the equipment line within {@link #MAX_LINE}; a line already short enough is returned unchanged. */
    public static String capLine(String line) {
        if (line.length() <= MAX_LINE) {
            return line;
        }
        return line.substring(0, MAX_LINE - 3) + "...";
    }

    private static Map<String, Integer> enchantments(ItemStack stack) {
        ItemEnchantments carried = stack.getEnchantments();
        if (carried.isEmpty()) {
            return Map.of();
        }
        Map<String, Integer> names = new TreeMap<>();
        for (var holder : carried.keySet()) {
            String registered = holder.getRegisteredName();
            if (registered.startsWith("[unregistered")) {
                continue;
            }
            int level = carried.getLevel(holder);
            if (level > 0) {
                names.put(shortName(registered), level);
            }
        }
        return names;
    }

    private static String shortName(String id) {
        return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
    }
}
