package dev.friendai.features.interaction;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Pure rules for the small world chores: matching a carried sapling to a felled tree and its safe replant spot,
 * composter layer and bone-meal accounting, bounded bucket actions with reach/cost/protection refusals, egg collection
 * candidates and own-log strip place/strip/rollback decisions. No world access; adapters supply local facts.
 */
public final class ChoreRules {
    public static final int MAX_BUCKET_REACH = 5;
    public static final int COMPOSTER_LAYERS = 7;

    public enum BucketAction {
        FILL_WATER,
        POUR_WATER,
        FILL_LAVA,
        SCOOP_FISH,
        SCOOP_POWDER_SNOW,
        COLLECT_EGG,
        STRIP_LOG
    }

    public enum Refusal {
        NO_ITEM,
        OUT_OF_REACH,
        PROTECTED,
        WRONG_SURFACE,
        NO_ROOM,
        WOULD_ENTER_FLUID,
        NOT_OWN_LOG,
        NO_BONE_MEAL_ROOM
    }

    public record ReplantFacts(
            String woodId,
            boolean dirtOrGrass,
            boolean airAbove,
            boolean protectedOrForeign,
            boolean inBuildSite,
            int saplingCount,
            boolean darkOakOrGiant) {
        public boolean allowed() {
            return !protectedOrForeign && !inBuildSite && dirtOrGrass && airAbove && saplingCount > 0;
        }
    }

    public record ReplantPlan(String saplingId, boolean usesFour) {}

    public record BucketFacts(
            BucketAction action,
            double reach,
            boolean targetProtected,
            boolean sourceCell,
            boolean bankSolid,
            boolean hasEmptyBucket,
            boolean hasFilledBucket,
            boolean targetIsEntity) {
        public boolean allowed() {
            if (reach > MAX_BUCKET_REACH || targetProtected) return false;
            return switch (action) {
                case FILL_WATER, FILL_LAVA, SCOOP_POWDER_SNOW -> sourceCell && bankSolid && hasEmptyBucket;
                case POUR_WATER -> bankSolid && hasFilledBucket;
                case SCOOP_FISH -> targetIsEntity && hasEmptyBucket;
                case COLLECT_EGG -> true;
                case STRIP_LOG -> false;
            };
        }
    }

    public record CompostResult(int layers, int boneMeal, boolean ready) {}

    private ChoreRules() {}

    /** Maps a felled wood id to a matching sapling id; empty when the wood has no sapling form. */
    public static Optional<String> matchingSapling(String woodId) {
        if (woodId == null) return Optional.empty();
        String id = woodId.strip().toLowerCase(Locale.ROOT).replace("minecraft:", "");
        if (!id.contains("_log") && !id.contains("_stem") && !id.contains("_wood")) return Optional.empty();
        String base = id.replace("_log", "").replace("_stem", "").replace("_wood", "");
        if (base.contains("stripped_")) return Optional.empty();
        if (base.equals("mangrove")) return Optional.of("mangrove_propagule");
        if (base.equals("crimson") || base.equals("warped")) return Optional.empty();
        if (List.of("oak", "spruce", "birch", "jungle", "acacia", "cherry", "dark_oak", "pale_oak")
                .contains(base)) {
            return Optional.of(base + "_sapling");
        }
        return Optional.empty();
    }

    /** The wood id a carried sapling replants, or empty when the item is not a sapling with a wood form. */
    public static Optional<String> woodForSapling(String saplingId) {
        if (saplingId == null) return Optional.empty();
        String id = saplingId.strip().toLowerCase(Locale.ROOT);
        String bare = id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
        if (!bare.endsWith("_sapling") && !bare.equals("mangrove_propagule")) return Optional.empty();
        String wood = bare.equals("mangrove_propagule") ? "minecraft:mangrove_log" : id.replace("_sapling", "_log");
        return matchingSapling(wood).filter(name -> name.equals(bare)).map(name -> wood);
    }

    public static Optional<ReplantPlan> replan(String woodId, ReplantFacts facts) {
        if (facts == null || !facts.allowed()) return Optional.empty();
        return matchingSapling(woodId)
                .map(sapling -> new ReplantPlan(sapling, facts.darkOakOrGiant() || sapling.contains("dark_oak")));
    }

    /**
     * Feeds one carried compostable item per layer; the seventh layer produces bone meal only with bag room, and
     * without room it is refused outright so a caller keying on {@link Optional#isPresent()} cannot spend the item on a
     * feed that cannot advance.
     */
    public static Optional<CompostResult> feedComposter(int layers, boolean compostable, boolean hasBagRoom) {
        if (!compostable || layers < 0 || layers >= COMPOSTER_LAYERS) return Optional.empty();
        int next = layers + 1;
        if (next == COMPOSTER_LAYERS) {
            return hasBagRoom ? Optional.of(new CompostResult(0, 1, true)) : Optional.empty();
        }
        return Optional.of(new CompostResult(next, 0, false));
    }

    public static Optional<Refusal> bucketRefusal(BucketFacts facts) {
        if (facts == null) return Optional.of(Refusal.NO_ITEM);
        if (facts.targetProtected()) return Optional.of(Refusal.PROTECTED);
        if (facts.reach() > MAX_BUCKET_REACH) return Optional.of(Refusal.OUT_OF_REACH);
        if (facts.allowed()) return Optional.empty();
        return switch (facts.action()) {
            case FILL_WATER, FILL_LAVA, SCOOP_POWDER_SNOW ->
                facts.hasEmptyBucket()
                        ? Optional.of(facts.bankSolid() ? Refusal.WRONG_SURFACE : Refusal.WOULD_ENTER_FLUID)
                        : Optional.of(Refusal.NO_ITEM);
            case POUR_WATER ->
                facts.hasFilledBucket() ? Optional.of(Refusal.WRONG_SURFACE) : Optional.of(Refusal.NO_ITEM);
            case SCOOP_FISH ->
                facts.hasEmptyBucket() ? Optional.of(Refusal.WRONG_SURFACE) : Optional.of(Refusal.NO_ITEM);
            case COLLECT_EGG -> Optional.empty();
            case STRIP_LOG -> Optional.of(Refusal.NOT_OWN_LOG);
        };
    }

    /** Egg collection only accepts real laid egg item entities within reach and with bag room. */
    public static int collectEggs(int eggItemsInReach, int freeSlots) {
        return Math.max(0, Math.min(Math.max(0, eggItemsInReach), Math.max(0, freeSlots)));
    }

    /** Own-log strip plan: place the carried log, strip it with an axe, and always pick up the result on cancel. */
    public record StripPlan(boolean place, boolean strip, boolean pickupOnCancel) {}

    public static Optional<StripPlan> stripPlan(
            boolean ownsLog, boolean hasAxe, boolean freeSlot, boolean protectedSpot) {
        if (!ownsLog || !hasAxe || !freeSlot || protectedSpot) return Optional.empty();
        return Optional.of(new StripPlan(true, true, true));
    }

    /** Rolls back a stripped own log on cancel: the stripped item returns to the bag when there is room. */
    public static List<String> rollbackStrip(List<String> bag, String strippedItem, boolean hasRoom) {
        List<String> next = new java.util.ArrayList<>(bag == null ? List.of() : bag);
        if (hasRoom && strippedItem != null && !strippedItem.isBlank()) next.add(strippedItem);
        return List.copyOf(next);
    }
}
