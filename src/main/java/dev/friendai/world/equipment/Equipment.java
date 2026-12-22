package dev.friendai.world.equipment;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.foundation.item.Tier;
import java.util.List;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemAttributeModifiers;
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
        ItemStack mainHand = companion.getMainHandItem();
        double bare = meleeDps(companion, ItemStack.EMPTY);
        double bestDps = mainHand.isEmpty() || !usable(mainHand) ? bare : meleeDps(companion, mainHand);
        int bestSlot = -1;
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (!usable(stack) || modifier(stack, Attributes.ATTACK_DAMAGE) <= 0.0) {
                continue;
            }
            double dps = meleeDps(companion, stack);
            if (dps > bestDps) {
                bestDps = dps;
                bestSlot = i;
            }
        }
        return bestSlot;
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
        boolean bow = isBowWeapon(companion.getMainHandItem());
        for (int i = 0; i < companion.inventory().getContainerSize() && !bow; i++) {
            bow = isBowWeapon(companion.inventory().getItem(i));
        }
        if (bow && dev.friendai.features.combat.minecraft.ArrowChoice.count(companion) > 0) return true;
        if (companion.getMainHandItem().is(Items.TRIDENT)) return true;
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            if (companion.inventory().getItem(i).is(Items.TRIDENT)) return true;
        }
        return false;
    }

    /** A bow or crossbow, the two weapons that launch carried arrows at range. */
    public static boolean isBowWeapon(ItemStack stack) {
        return stack.is(Items.BOW) || stack.is(Items.CROSSBOW);
    }

    /**
     * Moves a carried Totem of Undying to the free offhand, keeping whatever was there in the bag; a shield already in
     * the offhand stays put (the shield hold swap restores it after a raised block).
     */
    public static void ensureTotemOffhand(CompanionEntity companion) {
        if (companion.getItemBySlot(EquipmentSlot.OFFHAND).is(Items.TOTEM_OF_UNDYING)
                || companion.getItemBySlot(EquipmentSlot.OFFHAND).is(Items.SHIELD)) {
            return;
        }
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (!stack.is(Items.TOTEM_OF_UNDYING)) continue;
            ItemStack totem = companion.inventory().removeItemNoUpdate(i);
            ItemStack previous = companion.getItemBySlot(EquipmentSlot.OFFHAND);
            companion.setItemSlot(EquipmentSlot.OFFHAND, totem);
            if (!previous.isEmpty()) {
                ItemStack leftover = companion.inventory().addItem(previous);
                if (!leftover.isEmpty() && companion.level() instanceof ServerLevel level) {
                    companion.spawnAtLocation(level, leftover);
                }
            }
            return;
        }
    }

    /** Wears a carried turtle shell or Respiration helmet for an underwater dive, returning the old helmet to the bag. */
    public static void equipDivingHelmet(CompanionEntity companion) {
        ItemStack worn = companion.getItemBySlot(EquipmentSlot.HEAD);
        if (companion.level() == null || companion.level().getServer() == null) return;
        if (isDivingHelmet(companion, worn)) return;
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (!isDivingHelmet(companion, stack)) continue;
            ItemStack candidate = companion.inventory().removeItemNoUpdate(i);
            companion.setItemSlot(EquipmentSlot.HEAD, candidate);
            if (!worn.isEmpty()) {
                ItemStack leftover = companion.inventory().addItem(worn);
                if (!leftover.isEmpty() && companion.level() instanceof ServerLevel level) {
                    companion.spawnAtLocation(level, leftover);
                }
            }
            return;
        }
    }

    private static boolean isDivingHelmet(CompanionEntity companion, ItemStack stack) {
        if (stack.isEmpty()) return false;
        Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
        if (equippable == null || equippable.slot() != EquipmentSlot.HEAD) return false;
        if (stack.is(Items.TURTLE_HELMET)) return true;
        if (companion.level() == null || companion.level().getServer() == null) return false;
        return EnchantmentHelper.getItemEnchantmentLevel(
                        companion
                                .level()
                                .getServer()
                                .registryAccess()
                                .lookupOrThrow(Registries.ENCHANTMENT)
                                .getOrThrow(Enchantments.RESPIRATION),
                        stack)
                > 0;
    }

    private static final EquipmentSlot[] ARMOR_SLOTS = {
        EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };

    /** A cheap fingerprint of the armor-capable inventory stacks, for the periodic check. */
    public static int armorHash(CompanionEntity companion) {
        // The worn pieces are what the companion actually defends with: hashing only carried spares meant broken armor
        // was never replaced, because the spare set was already in the bag and the hash never moved.
        int hash = 1;
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
            if (equippable != null && equippable.slot().isArmor()) {
                hash = 31 * hash + stack.hashCode();
            }
        }
        for (net.minecraft.world.entity.EquipmentSlot slot : net.minecraft.world.entity.EquipmentSlot.values()) {
            if (!slot.isArmor()) continue;
            ItemStack worn = companion.getItemBySlot(slot);
            if (!worn.isEmpty()) {
                hash = 31 * hash + worn.hashCode();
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
