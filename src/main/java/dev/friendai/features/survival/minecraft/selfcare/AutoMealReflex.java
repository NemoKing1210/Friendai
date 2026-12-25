package dev.friendai.features.survival.minecraft.selfcare;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.survival.selfcare.AutoMealPolicy;
import dev.friendai.features.survival.selfcare.SelfCarePlanner;
import dev.friendai.foundation.body.HungerModel;
import dev.friendai.task.TaskExecutionPort;
import dev.friendai.world.food.EatingController;
import dev.friendai.world.food.Food;
import dev.friendai.world.targeting.Threats;
import java.util.List;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Routine auto-meal running before the task runner: when the pure {@link AutoMealPolicy} allows a meal, it starts the
 * existing vanilla use path through the shared {@link EatingController}. Full and healthy bodies never scan the
 * inventory; the combat, fire, self-care, rescue, sleeping and open-inventory gates keep the body for their owner.
 */
public final class AutoMealReflex {
    private static final double CLOSE_RADIUS = 3.0;
    private static final String FIRE_TOOL = "extinguish_fire";
    private static final String WATER_TOOL = "recover_water";

    private final CompanionEntity companion;
    private long lastMealTick = -AutoMealPolicy.COOLDOWN_TICKS - 1L;

    public AutoMealReflex(CompanionEntity companion) {
        this.companion = companion;
    }

    public void tick() {
        if (!companion.isAlive() || companion.creativeMode() || !(companion.level() instanceof ServerLevel level)) {
            return;
        }
        if (companion.inventoryOpen()
                || companion.isOnFire()
                || companion.isInLava()
                || companion.isSleeping()
                || companion.selfCare().busy()
                || companion.rescueReflex().busy()) {
            return;
        }
        TaskExecutionPort runner = companion.taskExecution();
        if (runner.paused() || runner.suspended()) {
            return;
        }
        String tool = runner.currentToolName();
        if (FIRE_TOOL.equals(tool) || WATER_TOOL.equals(tool) || "eat".equals(tool)) {
            return;
        }
        EatingController controller = companion.eatingController();
        if (controller.busy() || controller.isEating()) {
            return;
        }
        int food = companion.hunger().food();
        float maxHealth = Math.max(1.0F, companion.getMaxHealth());
        float healthFraction = companion.getHealth() / maxHealth;
        if (food >= AutoMealPolicy.EAT_BELOW_FOOD && healthFraction > SelfCarePlanner.LETHAL_HEALTH) {
            return;
        }
        List<LivingEntity> threats = Threats.dangersNear(level, companion.position(), CLOSE_RADIUS, companion);
        boolean dangerWait = !threats.isEmpty();
        boolean inCombat = dangerWait || companion.getTarget() != null;
        // The best food this companion may eat now, skipping stock a queued job reserved: a loaf set aside for a
        // delivery must not block eating the beef it also carries.
        int safeSlot = chooseUnreserved();
        String safeId = safeSlot < 0 ? "" : idOf(companion.inventory().getItem(safeSlot));
        boolean safeReserved = safeSlot < 0 && hasSafeFood();
        // The golden apple is a separate choice. Deciding it only when no safe food exists would hide the emergency
        // branch whenever any bread is in the bag, which is exactly when a player would still use it.
        int goldenSlot = goldenSlot();
        if (goldenSlot == safeSlot) goldenSlot = -1;
        String goldenId = goldenSlot < 0 ? "" : idOf(companion.inventory().getItem(goldenSlot));
        boolean goldenReserved = goldenSlot < 0 && hasGoldenCarried();
        boolean reserved = safeSlot >= 0 ? safeReserved : goldenReserved;
        boolean criticalEmergency = healthFraction <= 0.30F;
        AutoMealPolicy.Facts facts = new AutoMealPolicy.Facts(
                food,
                companion.hunger().saturation(),
                healthFraction,
                safeSlot >= 0 && !safeReserved,
                goldenSlot >= 0 && !goldenReserved,
                false,
                reserved,
                inCombat,
                dangerWait,
                criticalEmergency,
                companion.tickCount,
                lastMealTick);
        AutoMealPolicy.Action action = AutoMealPolicy.decide(facts);
        if (action == AutoMealPolicy.Action.NONE) {
            return;
        }
        if (action == AutoMealPolicy.Action.EAT_SAFE) {
            if (safeSlot < 0
                    || safeReserved
                    || AutoMealPolicy.choose(true, safeId, List.of(safeId), HungerModel.MAX_FOOD - food)
                            .isEmpty()) {
                return;
            }
            if (controller.eatFromSlot(safeSlot)) {
                lastMealTick = companion.tickCount;
            }
            return;
        }
        if (goldenSlot < 0 || goldenReserved) {
            return;
        }
        if (controller.eatFromSlot(goldenSlot)) {
            lastMealTick = companion.tickCount;
        }
    }

    /** The best carried safe food with quantity above planned work's reservation; -1 when there is none. */
    private int chooseUnreserved() {
        int best = -1;
        int room = HungerModel.MAX_FOOD - companion.hunger().food();
        int bestNutrition = 0;
        float bestSaturation = 0.0F;
        int bestCount = 0;
        boolean bestFits = false;
        java.util.Map<String, Integer> totals = safeFoodTotals();
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!Food.isSafe(companion, stack, false)) continue;
            String id = idOf(stack);
            if (totals.getOrDefault(id, 0) <= companion.materialReserve().reserved(id)) continue;
            var food = stack.get(net.minecraft.core.component.DataComponents.FOOD);
            if (food == null) continue;
            // The same economical ranking as the explicit eat action: the most filling meal that fits the missing
            // hunger, and when every meal would overfill, the smallest one so the larger meal stays for later.
            boolean fits = food.nutrition() <= room;
            boolean better;
            if (best < 0) {
                better = true;
            } else if (fits != bestFits) {
                better = fits;
            } else if (fits) {
                better = food.nutrition() > bestNutrition
                        || (food.nutrition() == bestNutrition && food.saturation() > bestSaturation)
                        || (food.nutrition() == bestNutrition
                                && food.saturation() == bestSaturation
                                && stack.getCount() < bestCount);
            } else {
                better = food.nutrition() < bestNutrition
                        || (food.nutrition() == bestNutrition && food.saturation() > bestSaturation)
                        || (food.nutrition() == bestNutrition
                                && food.saturation() == bestSaturation
                                && stack.getCount() < bestCount);
            }
            if (better) {
                best = slot;
                bestNutrition = food.nutrition();
                bestSaturation = food.saturation();
                bestCount = stack.getCount();
                bestFits = fits;
            }
        }
        return best;
    }

    private java.util.Map<String, Integer> safeFoodTotals() {
        java.util.Map<String, Integer> totals = new java.util.LinkedHashMap<>();
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (Food.isSafe(companion, stack, false)) {
                totals.merge(idOf(stack), stack.getCount(), Integer::sum);
            }
        }
        return totals;
    }

    private boolean hasSafeFood() {
        for (int count : safeFoodTotals().values()) {
            if (count > 0) return true;
        }
        return false;
    }

    private boolean hasGoldenCarried() {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if ((stack.is(Items.GOLDEN_APPLE) || stack.is(Items.ENCHANTED_GOLDEN_APPLE))
                    && Food.isSafe(companion, stack, true)) return true;
        }
        return false;
    }

    private int goldenSlot() {
        java.util.Map<String, Integer> totals = new java.util.LinkedHashMap<>();
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if ((stack.is(Items.GOLDEN_APPLE) || stack.is(Items.ENCHANTED_GOLDEN_APPLE))
                    && Food.isSafe(companion, stack, true)) {
                totals.merge(idOf(stack), stack.getCount(), Integer::sum);
            }
        }
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if ((stack.is(Items.GOLDEN_APPLE) || stack.is(Items.ENCHANTED_GOLDEN_APPLE))
                    && Food.isSafe(companion, stack, true)) {
                String id = idOf(stack);
                if (totals.getOrDefault(id, 0) > companion.materialReserve().reserved(id)) return slot;
            }
        }
        return -1;
    }

    private static String idOf(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }
}
