package dev.friendai.world.equipment;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.combat.WeaponPolicy;
import dev.friendai.foundation.item.Tier;
import java.util.List;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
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
import net.minecraft.world.item.equipment.Equippable;

/** Weapons and hands: what to hold, and how hard it hits. */
public final class Equipment {
    private Equipment() {}

    /** The best weapon in the inventory, or an empty stack when nothing beats the current main hand. */
    public static ItemStack bestMeleeWeapon(CompanionEntity companion) {
        int slot = bestMeleeWeaponSlot(companion);
        return slot < 0 ? ItemStack.EMPTY : companion.inventory().getItem(slot).copy();
    }

    /**
     * Inventory slot of a weapon better than the main hand, or -1. Ties keep the current weapon.
     *
     * <p>Weapons are compared by damage per second, not by a single hit: a shovel of a higher tier can hit harder
     * than a sword but swings much slower, and a player would still fight with the sword.
     */
    public static int bestMeleeWeaponSlot(CompanionEntity companion) {
        return bestMeleeWeaponSlot(companion, WeaponPolicy.TargetTraits.none());
    }

    /**
     * The best weapon against a specific target: Smite on the undead, Bane of Arthropods on spiders, an axe
     * against a shielded target and a healthier weapon when the score is otherwise near a tie.
     */
    public static int bestMeleeWeaponSlot(CompanionEntity companion, WeaponPolicy.TargetTraits target) {
        ItemStack mainHand = companion.getMainHandItem();
        double bestScore = mainHand.isEmpty() || !usable(mainHand) ? 0.0 : meleeScore(companion, mainHand, target);
        int bestSlot = -1;
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (!usable(stack) || modifier(stack, Attributes.ATTACK_DAMAGE) <= 0.0) {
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

    /** Target traits read from the real entity, for {@link #bestMeleeWeaponSlot(CompanionEntity, WeaponPolicy.TargetTraits)}. */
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

    private static double enchantLevel(
            CompanionEntity companion, ItemStack stack, net.minecraft.resources.ResourceKey<Enchantment> key) {
        if (!stack.isEnchanted() || !(companion.level() instanceof ServerLevel level)) {
            return 0.0;
        }
        return EnchantmentHelper.getItemEnchantmentLevel(
                level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(key), stack);
    }

    /** A stack with one point of durability left is not a fighting option. */
    public static boolean usable(ItemStack stack) {
        if (stack.isEmpty()) {
            return false;
        }
        if (!stack.isDamageableItem()) {
            return true;
        }
        return stack.getMaxDamage() - stack.getDamageValue() > 1;
    }

    /**
     * Damage per second when {@code stack} is held, using the companion's own base attributes. A held item's
     * modifier replaces the bare-hand one, so the base value is the right starting point.
     */
    public static double meleeDps(CompanionEntity companion, ItemStack stack) {
        double damage =
                companion.getAttributeBaseValue(Attributes.ATTACK_DAMAGE) + modifier(stack, Attributes.ATTACK_DAMAGE);
        double speed =
                companion.getAttributeBaseValue(Attributes.ATTACK_SPEED) + modifier(stack, Attributes.ATTACK_SPEED);
        return Math.max(0.0, damage) * Math.max(0.0, speed);
    }

    /** Moves the inventory stack to the main hand and puts the previous one back in the inventory. */
    public static void hold(CompanionEntity companion, int inventorySlot) {
        if (inventorySlot < 0 || inventorySlot >= companion.inventory().getContainerSize()) {
            return;
        }
        ItemStack stack = companion.inventory().removeItemNoUpdate(inventorySlot);
        if (stack.isEmpty()) {
            return;
        }
        ItemStack previous = companion.getMainHandItem();
        companion.setItemSlot(EquipmentSlot.MAINHAND, stack);
        if (!previous.isEmpty()) {
            ItemStack leftover = companion.inventory().addItem(previous);
            if (!leftover.isEmpty() && companion.level() instanceof ServerLevel level) {
                companion.spawnAtLocation(level, leftover);
            }
        }
    }

    public static boolean hasBowAndArrows(CompanionEntity companion) {
        boolean bow = companion.getMainHandItem().is(Items.BOW);
        for (int i = 0; i < companion.inventory().getContainerSize() && !bow; i++) {
            bow = companion.inventory().getItem(i).is(Items.BOW);
        }
        return bow && companion.inventory().countItem(Items.ARROW) > 0;
    }

    private static final EquipmentSlot[] ARMOR_SLOTS = {
        EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };

    /** A cheap fingerprint of the armor-capable inventory stacks, for the periodic check. */
    public static int armorHash(CompanionEntity companion) {
        int hash = 1;
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
            if (equippable != null && equippable.slot().isArmor()) {
                hash = 31 * hash + stack.hashCode();
            }
        }
        return hash;
    }

    /**
     * The worn armor set: the weakest piece's tier, {@link Tier#NONE} without armor, and the number of worn armor
     * pieces.
     */
    public record ArmorSummary(Tier tier, int pieces) {}

    /**
     * Reads the tier of the worn set from each piece's own material instead of summed armor points, so a full gold
     * or chainmail set stays below iron and a mixed diamond/iron set reports iron.
     */
    public static ArmorSummary wornArmor(List<ItemStack> worn) {
        Tier weakest = null;
        int pieces = 0;
        for (ItemStack stack : worn) {
            Tier tier = armorTier(stack);
            if (tier == null) {
                continue;
            }
            pieces++;
            if (weakest == null || tier.ordinal() < weakest.ordinal()) {
                weakest = tier;
            }
        }
        return weakest == null ? new ArmorSummary(Tier.NONE, 0) : new ArmorSummary(weakest, pieces);
    }

    /** The armor material tier of one stack, or null when the stack is not a worn armor piece. */
    public static Tier armorTier(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
        if (equippable == null || !equippable.slot().isArmor()) {
            return null;
        }
        var asset = equippable.assetId();
        if (asset.isPresent()) {
            Tier material = materialTier(asset.get().identifier().getPath());
            if (material != null) {
                return material;
            }
        }
        return attributeTier(stack, equippable.slot());
    }

    private static Tier materialTier(String material) {
        return switch (material) {
            case "netherite" -> Tier.NETHERITE;
            case "diamond" -> Tier.DIAMOND;
            case "iron" -> Tier.IRON;
            case "chainmail", "gold", "copper" -> Tier.STONE;
            case "leather", "turtle_scute", "armadillo_scute" -> Tier.WOOD;
            default -> null;
        };
    }

    /** Fallback for armor whose asset id is not a known material: read its attribute modifiers. */
    private static Tier attributeTier(ItemStack stack, EquipmentSlot slot) {
        double toughness = modifier(stack, Attributes.ARMOR_TOUGHNESS, slot);
        if (toughness >= 3.0) {
            return Tier.NETHERITE;
        }
        if (toughness >= 2.0) {
            return Tier.DIAMOND;
        }
        double armor = modifier(stack, Attributes.ARMOR, slot);
        if (armor <= 0.0) {
            return null;
        }
        double ironDefense = switch (slot) {
            case HEAD -> 2.0;
            case CHEST -> 6.0;
            case LEGS -> 5.0;
            case FEET -> 2.0;
            default -> Double.MAX_VALUE;
        };
        return armor >= ironDefense ? Tier.IRON : Tier.STONE;
    }

    /**
     * The enchantments ordinary combat values on a worn piece. A piece carrying one of them is a deliberate choice;
     * a caller for another stage passes its own set instead.
     */
    public static final Set<String> COMBAT_ENCHANTMENTS = Set.of(
            "minecraft:protection",
            "minecraft:projectile_protection",
            "minecraft:blast_protection",
            "minecraft:thorns",
            "minecraft:feather_falling");

    /** Wears a strictly better piece in each armor slot, keeping a deliberately chosen combat enchantment. */
    public static void equipBestArmor(CompanionEntity companion) {
        equipBestArmor(companion, COMBAT_ENCHANTMENTS);
    }

    /**
     * Wears a strictly better piece in each armor slot. Equal pieces are left alone, a worn piece with Curse of
     * Binding is never removed, and when the current stage cares about an enchantment the worn piece carries, a
     * numerically better plain piece does not displace it.
     *
     * @param relevantEnchantmentIds the enchantment ids the current stage deliberately chose, or empty
     */
    public static void equipBestArmor(CompanionEntity companion, Set<String> relevantEnchantmentIds) {
        for (EquipmentSlot slot : ARMOR_SLOTS) {
            ItemStack worn = companion.getItemBySlot(slot);
            if (hasBindingCurse(companion, worn)) {
                continue;
            }
            double bestArmor = armor(worn, slot);
            double bestToughness = toughness(worn, slot);
            int bestSlot = -1;
            for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
                ItemStack stack = companion.inventory().getItem(i);
                Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
                if (equippable == null || equippable.slot() != slot) {
                    continue;
                }
                double candidateArmor = armor(stack, slot);
                double candidateToughness = toughness(stack, slot);
                boolean better = candidateArmor > bestArmor
                        || (candidateArmor == bestArmor && candidateToughness > bestToughness);
                if (!better || keepsDeliberateChoice(companion, worn, stack, relevantEnchantmentIds)) {
                    continue;
                }
                bestArmor = candidateArmor;
                bestToughness = candidateToughness;
                bestSlot = i;
            }
            if (bestSlot >= 0) {
                ItemStack better = companion.inventory().removeItemNoUpdate(bestSlot);
                companion.setItemSlot(slot, better);
                if (!worn.isEmpty()) {
                    ItemStack leftover = companion.inventory().addItem(worn);
                    if (!leftover.isEmpty() && companion.level() instanceof ServerLevel level) {
                        companion.spawnAtLocation(level, leftover);
                    }
                }
            }
        }
    }

    /**
     * Whether {@code worn} carries a stage-relevant enchantment {@code candidate} lacks. The worn piece then keeps
     * its slot: the choice was about the stage, not raw armor points.
     */
    private static boolean keepsDeliberateChoice(
            CompanionEntity companion, ItemStack worn, ItemStack candidate, Set<String> relevantIds) {
        if (relevantIds == null || relevantIds.isEmpty() || worn.isEmpty()) {
            return false;
        }
        int wornLevels = relevantLevels(companion, worn, relevantIds);
        if (wornLevels <= 0) {
            return false;
        }
        return relevantLevels(companion, candidate, relevantIds) < wornLevels;
    }

    private static int relevantLevels(CompanionEntity companion, ItemStack stack, Set<String> relevantIds) {
        if (stack.isEmpty() || !(companion.level() instanceof ServerLevel level)) {
            return 0;
        }
        int total = 0;
        for (var holder : stack.getEnchantments().keySet()) {
            if (!relevantIds.contains(holder.getRegisteredName())) {
                continue;
            }
            total += EnchantmentHelper.getItemEnchantmentLevel(holder, stack);
        }
        return total;
    }

    private static boolean hasBindingCurse(CompanionEntity companion, ItemStack stack) {
        if (stack.isEmpty() || !(companion.level() instanceof ServerLevel level)) {
            return false;
        }
        return EnchantmentHelper.getItemEnchantmentLevel(
                        level.registryAccess()
                                .lookupOrThrow(Registries.ENCHANTMENT)
                                .getOrThrow(Enchantments.BINDING_CURSE),
                        stack)
                > 0;
    }

    private static double armor(ItemStack stack, EquipmentSlot slot) {
        return modifier(stack, Attributes.ARMOR, slot);
    }

    private static double toughness(ItemStack stack, EquipmentSlot slot) {
        return modifier(stack, Attributes.ARMOR_TOUGHNESS, slot);
    }

    /** The value an item's main-hand modifiers add to an attribute. */
    private static double modifier(ItemStack stack, Holder<Attribute> attribute) {
        return modifier(stack, attribute, EquipmentSlot.MAINHAND);
    }

    /** The value an item's modifiers for a slot add to an attribute. */
    private static double modifier(ItemStack stack, Holder<Attribute> attribute, EquipmentSlot slot) {
        ItemAttributeModifiers modifiers = stack.get(DataComponents.ATTRIBUTE_MODIFIERS);
        return modifiers == null ? 0.0 : modifiers.compute(attribute, 0.0, slot);
    }
}
