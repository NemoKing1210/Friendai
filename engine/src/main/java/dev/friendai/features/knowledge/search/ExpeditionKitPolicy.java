package dev.friendai.features.knowledge.search;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What one expedition stage needs from the carried and worn gear, decided before departure.
 *
 * <p>Pure policy: the adapter reads the live body into {@link Facts} and this class answers one question — may the
 * companion leave for this stage, and if not, what is missing. Every rule is bounded (a stage asks for a fixed,
 * small list of things) and ordered, so the refusal names the most fundamental gap first: food and room, then the
 * tool the stage's own work needs, then effects. Light and optional gear are not requirements: torches are carried
 * when they are at hand, a stage digs in the dark without them, and a bow without arrows is simply put away.
 *
 * <p>Readiness is a gate, not a plan: an unmet requirement is a useful reason back to the owner, never an automatic
 * purchase. The acquisition, brewing, enchanting and equip tasks fill the gap through ordinary orders.
 */
public final class ExpeditionKitPolicy {
    /** What a stage asks the bag for. */
    public enum Stage {
        SURFACE(0, false, false, false),
        CAVE(0, false, false, false),
        MINE_SHALLOW(24, true, false, false),
        MINE_DEEP(160, true, false, false),
        NETHER(0, false, true, false),
        OCEAN(0, false, false, true),
        COMBAT(0, false, false, false);

        private final int pickaxeDurability;
        private final boolean mine;
        private final boolean fireEffect;
        private final boolean waterBreathing;

        Stage(int pickaxeDurability, boolean mine, boolean fireEffect, boolean waterBreathing) {
            this.pickaxeDurability = pickaxeDurability;
            this.mine = mine;
            this.fireEffect = fireEffect;
            this.waterBreathing = waterBreathing;
        }

        /** Remaining durability the stage's pickaxe must still have; zero when the stage digs nothing. */
        public int pickaxeDurability() {
            return pickaxeDurability;
        }

        public boolean mine() {
            return mine;
        }

        /** Whether the stage travels where fire resistance is the difference between leaving and dying. */
        public boolean fireEffect() {
            return fireEffect;
        }

        public boolean waterBreathing() {
            return waterBreathing;
        }
    }

    /**
     * One carried or worn stack, read from the world by the adapter.
     *
     * @param harvestsTarget whether this stack can harvest the current stage's target blocks; the adapter reads it
     *     from the live block rules, and it stays {@code true} when the stage names no specific block. A pickaxe that
     *     cannot harvest the target contributes no digging capacity even when its durability is high.
     */
    public record Stack(
            String itemId,
            int count,
            int remainingDurability,
            Set<String> tools,
            String armorSlot,
            double armorPoints,
            Map<String, Integer> enchantmentLevels,
            boolean harvestsTarget) {
        public Stack {
            itemId = itemId == null ? "" : itemId;
            tools = Set.copyOf(tools == null ? Set.of() : tools);
            armorSlot = armorSlot == null ? "" : armorSlot;
            enchantmentLevels = Map.copyOf(enchantmentLevels == null ? Map.of() : enchantmentLevels);
        }

        /** A stack that carries no target information, treated as able to harvest whatever the stage asks for. */
        public Stack(
                String itemId,
                int count,
                int remainingDurability,
                Set<String> tools,
                String armorSlot,
                double armorPoints,
                Map<String, Integer> enchantmentLevels) {
            this(itemId, count, remainingDurability, tools, armorSlot, armorPoints, enchantmentLevels, true);
        }

        public Stack(String itemId, int count) {
            this(itemId, count, Integer.MAX_VALUE, Set.of(), "", 0.0, Map.of(), true);
        }

        /** Whether this stack is a tool of the kind the stage's work needs. */
        public boolean isTool(String kind) {
            return tools.contains(kind);
        }

        public int enchantmentLevel(String id) {
            return enchantmentLevels.getOrDefault(id, 0);
        }

        /** How many levels of the listed enchantments this stack carries. */
        public int relevantLevels(Set<String> relevant) {
            int total = 0;
            for (String id : relevant) {
                total += enchantmentLevel(id);
            }
            return total;
        }
    }

    /**
     * The live facts one decision reads.
     *
     * @param food hunger points
     * @param freeSlots empty inventory slots
     * @param carried every stack in the bag, including the held one the adapter adds
     * @param worn pieces in the main hand and the armor slots, by {@link #SLOT_MAINHAND} and the armor names; empty
     *     stacks are omitted
     * @param arrows carried arrows, read for the record; a carried bow is never a departure requirement
     * @param availableEffects effect ids the body has now or that a carried potion would grant
     * @param hasBow whether a bow is carried or held, read for the record
     * @param expedition whether the trip leaves the owner's surroundings, so the stage's hazards are real
     * @param foodPoints hunger points the safe food in the bag can still restore; the companion eats on the trip, so
     *     this counts toward what the stage needs
     */
    public record Facts(
            int food,
            int freeSlots,
            List<Stack> carried,
            Map<String, Stack> worn,
            int arrows,
            Set<String> availableEffects,
            boolean hasBow,
            boolean expedition,
            int foodPoints) {
        public Facts {
            carried = List.copyOf(carried == null ? List.of() : carried);
            worn = Map.copyOf(worn == null ? Map.of() : worn);
            availableEffects = Set.copyOf(availableEffects == null ? Set.of() : availableEffects);
            foodPoints = Math.max(0, foodPoints);
        }

        /** Facts from a caller that does not read the bag's food; it then counts only the hunger the body has now. */
        public Facts(
                int food,
                int freeSlots,
                List<Stack> carried,
                Map<String, Stack> worn,
                int arrows,
                Set<String> availableEffects,
                boolean hasBow,
                boolean expedition) {
            this(food, freeSlots, carried, worn, arrows, availableEffects, hasBow, expedition, 0);
        }
    }

    public static final String SLOT_HEAD = "head";
    public static final String SLOT_CHEST = "chest";
    public static final String SLOT_LEGS = "legs";
    public static final String SLOT_FEET = "feet";
    public static final String SLOT_OFFHAND = "offhand";
    public static final String SLOT_MAINHAND = "mainhand";
    public static final List<String> ARMOR_SLOTS = List.of(SLOT_HEAD, SLOT_CHEST, SLOT_LEGS, SLOT_FEET);

    /**
     * Food a departure needs; below this a long trip is refused before it starts. A short walk to a visible block
     * uses {@link #MIN_FOOD_LOCAL} instead, so the smallest errand does not need a full bag.
     */
    public static final int MIN_FOOD = 6;

    /** Food a short local search needs; below this even the walk is unsafe. */
    public static final int MIN_FOOD_LOCAL = 3;
    /** Room the trip needs for what it picks up. */
    public static final int MIN_FREE_SLOTS = 2;

    /** The acquisition tool kind name a pickaxe serves; knowledge names it as text so it does not own acquisition. */
    public static final String PICKAXE_TOOL = "PICKAXE";

    /** Blocks one fresh stone pickaxe can break; recovery advises stone tools, so the shortfall is sized in them. */
    private static final int STONE_PICKAXE_DURABILITY = 131;

    private static final String FIRE_RESISTANCE = "minecraft:fire_resistance";
    private static final String WATER_BREATHING = "minecraft:water_breathing";

    /**
     * Enchantments an expedition stage cares about when choosing the worn piece; anything else is ordinary armor.
     * Ordinary combat has no stage here: the kernel's equipment selector owns that default.
     */
    private static final Map<Stage, Set<String>> RELEVANT_ENCHANTMENTS = Map.of(
            Stage.NETHER,
            Set.of(
                    "minecraft:fire_protection",
                    "minecraft:feather_falling",
                    "minecraft:soul_speed",
                    "minecraft:frost_walker"),
            Stage.OCEAN,
            Set.of(
                    "minecraft:respiration",
                    "minecraft:aqua_affinity",
                    "minecraft:depth_strider",
                    "minecraft:feather_falling"));

    private ExpeditionKitPolicy() {}

    /** Every unmet requirement for the stage, most fundamental first; empty means ready to leave. */
    public static List<String> problems(Stage stage, Facts facts) {
        List<String> problems = new ArrayList<>(5);
        int minFood = facts.expedition() ? MIN_FOOD : MIN_FOOD_LOCAL;
        if (facts.food() + facts.foodPoints() < minFood) {
            problems.add("need food: carry at least " + minFood + " hunger points of food or eat before leaving");
        }
        if (facts.freeSlots() < MIN_FREE_SLOTS) {
            problems.add("need at least two free inventory slots for the trip");
        }
        String pickaxe = pickaxeProblem(stage, facts);
        if (pickaxe != null) {
            problems.add(pickaxe);
        }
        // A carried bow with no arrows is inert, not a reason to cancel the trip: a player puts it away and uses a
        // sword. Ranged equipment is scored where the weapon is chosen, not here.
        if (stage.fireEffect()
                && facts.expedition()
                && !facts.availableEffects().contains(FIRE_RESISTANCE)) {
            problems.add("need fire resistance for the Nether: a potion in the bag or the effect active");
        }
        if (stage.waterBreathing()
                && facts.expedition()
                && !facts.availableEffects().contains(WATER_BREATHING)) {
            problems.add("need water breathing for the ocean: a potion in the bag or the effect active");
        }
        return List.copyOf(problems);
    }

    /** Whether one stage's work has a usable tool in the bag. */
    public static boolean hasPickaxe(Stage stage, Facts facts) {
        return pickaxeProblem(stage, facts) == null;
    }

    /**
     * The pickaxe rule alone, for a caller that asks after departure as the mine deepens.
     *
     * <p>The stage asks for a total amount of digging, so the bag answers with the total it can still do: every
     * carried pickaxe that can harvest the target contributes the blocks it has left. A player at the iron tier
     * carries two or three stone pickaxes and swaps them as they break; the tool selector does the same for the
     * companion, so one full stone pickaxe (131) is not the ceiling of what a 160-block trip can use.
     *
     * <p>The offhand counts too: the tool selector moves a useful offhand tool into the main hand before the first
     * swing, the way a player swaps it, so a pickaxe parked there is not lost.
     */
    public static String pickaxeProblem(Stage stage, Facts facts) {
        PickaxeShortfall shortfall = pickaxeShortfall(stage, facts);
        if (shortfall == null) {
            return null;
        }
        String tool = shortfall.additionalPickaxes() == 1 ? "pickaxe" : "pickaxes";
        String stageName = stage == Stage.MINE_SHALLOW ? "shallow mining" : "deep mining";
        String need = stage == Stage.MINE_SHALLOW ? "need a suitable pickaxe" : "need a suitable durable pickaxe";
        return need + " (carried " + shortfall.carriedCapacity() + " of " + shortfall.requiredDurability()
                + " durability for " + stageName + ", " + shortfall.shortfall() + " short, bring "
                + shortfall.additionalPickaxes() + " more " + tool + ", " + shortfall.totalPickaxes() + " in total)";
    }

    /** How much digging capacity the bag still lacks, or null when the stage needs no pickaxe or has enough. */
    public static PickaxeShortfall pickaxeShortfall(Stage stage, Facts facts) {
        if (stage == null || !stage.mine()) {
            return null;
        }
        long capacity = 0L;
        int carriedPickaxes = 0;
        for (Stack stack : facts.carried()) {
            if (!eligiblePickaxe(stack)) {
                continue;
            }
            capacity += (long) Math.max(0, stack.remainingDurability()) * stack.count();
            carriedPickaxes += stack.count();
        }
        Stack offhand = facts.worn().get(SLOT_OFFHAND);
        if (eligiblePickaxe(offhand)) {
            capacity += (long) Math.max(0, offhand.remainingDurability()) * offhand.count();
            carriedPickaxes += offhand.count();
        }
        int required = stage.pickaxeDurability();
        if (capacity >= required) {
            return null;
        }
        int shortfall = (int) (required - capacity);
        int additional =
                (int) Math.max(1L, ((long) shortfall + STONE_PICKAXE_DURABILITY - 1) / STONE_PICKAXE_DURABILITY);
        return new PickaxeShortfall(
                (int) Math.min(Integer.MAX_VALUE, capacity),
                required,
                shortfall,
                additional,
                carriedPickaxes + additional);
    }

    /** The pickaxe durability gap for one mining stage, sized so a caller can request the missing tools. */
    public record PickaxeShortfall(
            int carriedCapacity, int requiredDurability, int shortfall, int additionalPickaxes, int totalPickaxes) {}

    private static boolean eligiblePickaxe(Stack stack) {
        return stack != null && stack.count() > 0 && stack.isTool(PICKAXE_TOOL) && stack.harvestsTarget();
    }

    /**
     * The enchantments this expedition stage cares about on a worn piece. A piece carrying one of these is a
     * deliberate choice: a numerically better plain piece does not displace it. Ordinary combat is not an expedition
     * stage and asks for nothing extra here.
     */
    public static Set<String> relevantEnchantments(Stage stage) {
        return stage == null ? Set.of() : RELEVANT_ENCHANTMENTS.getOrDefault(stage, Set.of());
    }

    /**
     * Whether the worn piece keeps its armor slot instead of {@code candidate}. A relevant enchantment on the worn
     * piece wins over plain armor points; when both carry relevant enchantments, armor points and then the total
     * relevant level decide, and equal pieces are left where they are.
     */
    public static boolean keepWorn(Stack worn, Stack candidate, Set<String> relevant) {
        if (candidate == null || candidate.count() <= 0) {
            return true;
        }
        Set<String> wanted = relevant == null ? Set.of() : relevant;
        int wornLevels = worn == null ? 0 : worn.relevantLevels(wanted);
        int candidateLevels = candidate.relevantLevels(wanted);
        if (worn != null && wornLevels > 0 && candidateLevels == 0) {
            return true;
        }
        double wornArmor = worn == null ? 0.0 : worn.armorPoints();
        if (candidate.armorPoints() > wornArmor) {
            return false;
        }
        return candidate.armorPoints() != wornArmor || candidateLevels <= wornLevels;
    }

    /** A reason from {@link #problems}, joined into one sentence for the task summary. */
    public static String refusal(List<String> problems) {
        if (problems == null || problems.isEmpty()) {
            return "";
        }
        return String.join("; ", problems.subList(0, Math.min(problems.size(), 3)));
    }
}
