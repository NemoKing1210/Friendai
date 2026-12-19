package dev.friendai.features.combat.minecraft;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.combat.WeaponPolicy;
import dev.friendai.world.equipment.Equipment;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;

/**
 * Target-aware melee weapon choice for the combat adapter. Kept here, beside the controller, so the kernel's
 * {@link Equipment} stays free of feature-policy dependencies.
 */
public final class WeaponChoice {
    private WeaponChoice() {}

    /** Target traits read from the real entity for {@link #bestSlot(CompanionEntity, WeaponPolicy.TargetTraits)}. */
    public static WeaponPolicy.TargetTraits targetTraits(LivingEntity target) {
        if (target == null) {
            return WeaponPolicy.TargetTraits.none();
        }
        boolean shielded = target.isBlocking()
                || target.getItemBySlot(EquipmentSlot.OFFHAND).is(Items.SHIELD)
                || target.getItemBySlot(EquipmentSlot.MAINHAND).is(Items.SHIELD);
        return new WeaponPolicy.TargetTraits(
                target.getType().builtInRegistryHolder().is(EntityTypeTags.SENSITIVE_TO_SMITE),
                shielded,
                target.getArmorValue() > 0,
                target.getType().builtInRegistryHolder().is(EntityTypeTags.SENSITIVE_TO_BANE_OF_ARTHROPODS));
    }

    /** Inventory slot of the best weapon against the target, or -1 when the main hand stays best. */
    public static int bestSlot(CompanionEntity companion, WeaponPolicy.TargetTraits target) {
        ItemStack mainHand = companion.getMainHandItem();
        double bare = meleeScore(companion, ItemStack.EMPTY, target);
        double bestScore =
                mainHand.isEmpty() || !Equipment.usable(mainHand) ? bare : meleeScore(companion, mainHand, target);
        int bestSlot = -1;
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (!Equipment.usable(stack) || modifier(stack, Attributes.ATTACK_DAMAGE) <= 0.0) {
                continue;
            }
            double score = meleeScore(companion, stack, target);
            if (score > bestScore) {
                bestScore = score;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    private static double meleeScore(CompanionEntity companion, ItemStack stack, WeaponPolicy.TargetTraits target) {
        double damage =
                companion.getAttributeBaseValue(Attributes.ATTACK_DAMAGE) + modifier(stack, Attributes.ATTACK_DAMAGE);
        double speed =
                companion.getAttributeBaseValue(Attributes.ATTACK_SPEED) + modifier(stack, Attributes.ATTACK_SPEED);
        double dps = Math.max(0.0, damage) * Math.max(0.0, speed);
        if (dps <= 0.0) {
            return 0.0;
        }
        double fraction = !stack.isDamageableItem() || stack.getMaxDamage() <= 0
                ? 1.0
                : Math.max(0.0, (double) (stack.getMaxDamage() - stack.getDamageValue()) / stack.getMaxDamage());
        WeaponPolicy.MeleeFacts facts = new WeaponPolicy.MeleeFacts(
                dps,
                fraction,
                enchantLevel(companion, stack, Enchantments.SMITE),
                enchantLevel(companion, stack, Enchantments.SHARPNESS),
                enchantLevel(companion, stack, Enchantments.BANE_OF_ARTHROPODS),
                Math.max(0.1, speed),
                stack.is(Items.WOODEN_AXE)
                        || stack.is(Items.STONE_AXE)
                        || stack.is(Items.IRON_AXE)
                        || stack.is(Items.GOLDEN_AXE)
                        || stack.is(Items.DIAMOND_AXE)
                        || stack.is(Items.NETHERITE_AXE),
                stack.is(Items.WOODEN_SWORD)
                        || stack.is(Items.STONE_SWORD)
                        || stack.is(Items.IRON_SWORD)
                        || stack.is(Items.GOLDEN_SWORD)
                        || stack.is(Items.DIAMOND_SWORD)
                        || stack.is(Items.NETHERITE_SWORD));
        return WeaponPolicy.meleeScore(facts, target);
    }

    private static double enchantLevel(CompanionEntity companion, ItemStack stack, ResourceKey<Enchantment> key) {
        if (!stack.isEnchanted() || !(companion.level() instanceof ServerLevel level)) {
            return 0.0;
        }
        return EnchantmentHelper.getItemEnchantmentLevel(
                level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(key), stack);
    }

    private static double modifier(ItemStack stack, Holder<Attribute> attribute) {
        ItemAttributeModifiers modifiers = stack.get(DataComponents.ATTRIBUTE_MODIFIERS);
        return modifiers == null ? 0.0 : modifiers.compute(attribute, 0.0, EquipmentSlot.MAINHAND);
    }
}
