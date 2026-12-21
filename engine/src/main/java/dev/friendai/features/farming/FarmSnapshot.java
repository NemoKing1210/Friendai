package dev.friendai.features.farming;

import java.util.List;
import java.util.Map;

/**
 * Everything the planner knows: the classified cells, what the companion carries and how it feels. It carries no
 * container fact: nothing in the planner or the task reads chest space, so the snapshot never pays for a chest scan.
 */
public record FarmSnapshot(
        List<FieldCell> cells, Map<String, Integer> inventory, boolean hasHoe, int boneMeal, FoodNeed foodNeed) {
    public FarmSnapshot {
        cells = List.copyOf(cells);
        inventory = Map.copyOf(inventory);
        for (Map.Entry<String, Integer> entry : inventory.entrySet()) {
            if (entry.getValue() < 0) {
                throw new IllegalArgumentException("negative count for " + entry.getKey());
            }
        }
        if (boneMeal < 0) {
            throw new IllegalArgumentException("boneMeal must not be negative: " + boneMeal);
        }
        if (foodNeed == null) {
            throw new IllegalArgumentException("foodNeed must not be null");
        }
    }
}
