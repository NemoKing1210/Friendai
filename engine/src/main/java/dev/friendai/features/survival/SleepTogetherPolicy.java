package dev.friendai.features.survival;

import java.util.List;
import java.util.Optional;

/**
 * Pure sleep-together policy: whether a nearby free companion may join an owner's night sleep once per owner sleep in a
 * bed-allowed dimension with no threat; where the bed comes from (free existing bed, carried bed, or crafting one from
 * three same-color wool and three planks with real item costs); whether a two-cell spot is safe; and that only the
 * bed the companion placed itself is removed/collected on wake.
 */
public final class SleepTogetherPolicy {
    public static final int BED_SEARCH_RADIUS = 16;
    public static final int BED_RECIPE_WOOL = 3;
    public static final int BED_RECIPE_PLANKS = 3;

    public enum BedSource {
        EXISTING,
        CARRIED,
        CRAFT
    }

    public enum Refusal {
        NOT_NIGHT,
        OWNER_NOT_SLEEPING,
        NO_BED_DIMENSION,
        THREAT_NEARBY,
        TOGGLE_OFF,
        ALREADY_TRIED,
        OWNER_TOO_FAR,
        NO_BED_MATERIALS,
        NO_SAFE_SPOT
    }

    public record Eligibility(
            boolean toggleOn,
            boolean night,
            boolean ownerSleeping,
            boolean bedDimension,
            boolean threatNearby,
            boolean withinRadius,
            boolean triedThisSleep) {
        public Optional<Refusal> refusal() {
            if (!toggleOn) return Optional.of(Refusal.TOGGLE_OFF);
            if (!night) return Optional.of(Refusal.NOT_NIGHT);
            if (!ownerSleeping) return Optional.of(Refusal.OWNER_NOT_SLEEPING);
            if (!bedDimension) return Optional.of(Refusal.NO_BED_DIMENSION);
            if (threatNearby) return Optional.of(Refusal.THREAT_NEARBY);
            if (!withinRadius) return Optional.of(Refusal.OWNER_TOO_FAR);
            if (triedThisSleep) return Optional.of(Refusal.ALREADY_TRIED);
            return Optional.empty();
        }
    }

    public record CraftPlan(String woolColor, int woolUsed, int planksUsed, int bedsCrafted) {}

    public record BedSpot(
            boolean solidBelow, boolean airAtFoot, boolean airAtHead, boolean notProtected, boolean notOccupied) {
        public boolean safe() {
            return solidBelow && airAtFoot && airAtHead && notProtected && !notOccupied;
        }
    }

    public record WakeResult(boolean removePlacedBed, int returnedBeds, boolean keepExistingBed) {}

    public record Inventory(int woolMatching, int planks, boolean carriedBed, boolean freeExistingBed) {
        public BedSource source() {
            if (freeExistingBed) return BedSource.EXISTING;
            if (carriedBed) return BedSource.CARRIED;
            return BedSource.CRAFT;
        }
    }

    private SleepTogetherPolicy() {}

    public static Optional<BedSource> chooseBed(Inventory inventory) {
        if (inventory == null) return Optional.empty();
        BedSource source = inventory.source();
        if (source == BedSource.CRAFT) {
            if (inventory.woolMatching() < BED_RECIPE_WOOL || inventory.planks() < BED_RECIPE_PLANKS) {
                return Optional.empty();
            }
        }
        return Optional.of(source);
    }

    /** Selects real matching-color wool and planks to craft exactly one bed; no substitute wool color is mixed in. */
    public static Optional<CraftPlan> craftBed(List<String> woolItems, int planksAvailable) {
        if (woolItems == null || planksAvailable < BED_RECIPE_PLANKS) return Optional.empty();
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        String chosen = null;
        int most = 0;
        for (String item : woolItems) {
            if (item == null || !item.toLowerCase(java.util.Locale.ROOT).contains("wool")) continue;
            String key = item.toLowerCase(java.util.Locale.ROOT);
            int count = counts.merge(key, 1, Integer::sum);
            if (count >= BED_RECIPE_WOOL && count > most) {
                most = count;
                chosen = key;
            }
        }
        if (chosen == null) return Optional.empty();
        return Optional.of(new CraftPlan(chosen, BED_RECIPE_WOOL, BED_RECIPE_PLANKS, 1));
    }

    public static Optional<Refusal> spotRefusal(BedSpot spot) {
        return spot != null && spot.safe() ? Optional.empty() : Optional.of(Refusal.NO_SAFE_SPOT);
    }

    /** The companion only removes the bed it placed itself; free/other beds stay untouched. */
    public static WakeResult onWake(boolean companionPlacedBed, boolean stillSleeping) {
        if (stillSleeping) return new WakeResult(false, 0, true);
        return new WakeResult(companionPlacedBed, companionPlacedBed ? 1 : 0, !companionPlacedBed);
    }

    /**
     * Whether vanilla beds work in this dimension. Only the Overworld qualifies: in the Nether and the End a bed
     * explodes on use, so it is no place to sleep and no place to place one for someone else either.
     */
    public static boolean bedAllowedDimension(String dimensionId) {
        if (dimensionId == null) return false;
        return "minecraft:overworld".equals(dimensionId.strip());
    }
}
