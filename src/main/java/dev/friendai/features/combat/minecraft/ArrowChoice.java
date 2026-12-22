package dev.friendai.features.combat.minecraft;

import dev.friendai.entity.CompanionEntity;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;

/**
 * Selects the best carried arrow for a shot: a tipped arrow with a harmful effect first, then a spectral arrow for
 * the glowing mark, then a plain arrow. Tipped arrows carrying only helpful effects are not spent on enemies.
 */
public final class ArrowChoice {
    private ArrowChoice() {}

    public static ItemStack best(CompanionEntity companion) {
        ItemStack best = ItemStack.EMPTY;
        int bestScore = 0;
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            int score = score(stack);
            if (score > bestScore) {
                bestScore = score;
                best = stack;
            }
        }
        return best.isEmpty() ? ItemStack.EMPTY : best.copyWithCount(1);
    }

    public static boolean consumeOne(CompanionEntity companion) {
        int bestSlot = -1;
        int bestScore = 0;
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            int score = score(companion.inventory().getItem(slot));
            if (score > bestScore) {
                bestScore = score;
                bestSlot = slot;
            }
        }
        if (bestSlot < 0) return false;
        companion.inventory().removeItem(bestSlot, 1);
        return true;
    }

    public static int count(CompanionEntity companion) {
        int total = 0;
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (score(stack) > 0) total += stack.getCount();
        }
        return total;
    }

    private static int score(ItemStack stack) {
        if (stack.isEmpty()) return 0;
        if (stack.is(Items.ARROW)) return 1;
        if (stack.is(Items.SPECTRAL_ARROW)) return 2;
        if (stack.is(Items.TIPPED_ARROW)) {
            PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
            if (contents != null) {
                for (MobEffectInstance instance : contents.getAllEffects()) {
                    if (instance.getEffect().value().getCategory() == MobEffectCategory.HARMFUL) return 3;
                }
            }
        }
        return 0;
    }
}
