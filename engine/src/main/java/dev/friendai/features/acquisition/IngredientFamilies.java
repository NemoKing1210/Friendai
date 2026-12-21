package dev.friendai.features.acquisition;

import dev.friendai.features.crafting.Ingredient;
import java.util.Optional;

/** Maps an ingredient label to the block tag a search should use when a member is not available locally. */
public final class IngredientFamilies {
    private IngredientFamilies() {}

    /**
     * The block tag to search when no member of {@code ingredient} is locally obtainable. Planks may come from any
     * log; a species-specific log tag keeps its own scope; everything else has no family search.
     *
     * <p>A species tag ({@code #minecraft:oak_logs}) is a narrowing, not a requirement: gathering any log is enough to
     * make the plank the recipe produces, and in a spruce forest an oak-only search can never succeed. It therefore
     * widens to the shared {@code #minecraft:logs} family when no member was available, so the plan gathers a species
     * that is really there; only the log families themselves keep the broad tag.
     */
    public static Optional<String> searchTag(Ingredient ingredient) {
        String label = ingredient.label();
        if (label.equals("#minecraft:planks")
                || label.equals("#minecraft:logs")
                || label.equals("#minecraft:logs_that_burn")) {
            return Optional.of("#minecraft:logs");
        }
        if (label.startsWith("#") && label.endsWith("_logs")) {
            // Any log satisfies a plank recipe; a planks ingredient never needs a specific species to be gathered.
            return Optional.of("#minecraft:logs");
        }
        return Optional.empty();
    }
}
