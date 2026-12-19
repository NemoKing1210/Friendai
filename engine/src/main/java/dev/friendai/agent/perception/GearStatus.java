package dev.friendai.agent.perception;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Wear and enchantments of one held or worn item, rendered as a compact prompt suffix. Undamaged, unenchanted stacks
 * render nothing so plain gear stays terse. Pure data, no Minecraft types.
 */
public record GearStatus(int damage, int maxDamage, Map<String, Integer> enchantments) {
    /** Most enchantments named on one item; the rest becomes a remainder count. */
    public static final int MAX_ENCHANTMENTS = 4;

    /** Hard cap on the whole suffix, including the parentheses. */
    public static final int MAX_SUFFIX = 96;

    public GearStatus {
        TreeMap<String, Integer> sorted = new TreeMap<>();
        if (enchantments != null) {
            for (Map.Entry<String, Integer> entry : enchantments.entrySet()) {
                String name = entry.getKey();
                Integer level = entry.getValue();
                if (name != null && !name.isBlank() && level != null && level > 0) {
                    sorted.put(name, level);
                }
            }
        }
        enchantments = Collections.unmodifiableMap(sorted);
    }

    /** Whether the item wears out and has taken some damage. */
    public boolean damaged() {
        return maxDamage > 0 && damage > 0;
    }

    /** Damage points remaining, never negative. */
    public int remaining() {
        return maxDamage <= 0 ? 0 : Math.max(0, maxDamage - damage);
    }

    /** Remaining durability rounded to a whole percent, 0-100. */
    public int percent() {
        if (maxDamage <= 0) {
            return 100;
        }
        int rounded = (int) Math.round(remaining() * 100.0 / maxDamage);
        return Math.max(0, Math.min(100, rounded));
    }

    /**
     * Parenthesized suffix such as {@code (43% 670/1561, efficiency 5)}, or the empty string for plain gear.
     */
    public String suffix() {
        List<String> parts = new ArrayList<>();
        if (damaged()) {
            parts.add(percent() + "% " + remaining() + "/" + maxDamage);
        }
        int shown = 0;
        for (Map.Entry<String, Integer> entry : enchantments.entrySet()) {
            if (shown >= MAX_ENCHANTMENTS) {
                break;
            }
            parts.add(entry.getKey() + " " + entry.getValue());
            shown++;
        }
        if (enchantments.size() > shown) {
            parts.add("+" + (enchantments.size() - shown) + " more");
        }
        if (parts.isEmpty()) {
            return "";
        }
        String joined = String.join(", ", parts);
        int limit = MAX_SUFFIX - 3;
        if (joined.length() > limit) {
            joined = joined.substring(0, limit - 3) + "...";
        }
        return " (" + joined + ")";
    }
}
