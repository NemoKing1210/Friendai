package dev.friendai.world.equipment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.item.Tier;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.equipment.EquipmentAsset;
import net.minecraft.world.item.equipment.EquipmentAssets;
import net.minecraft.world.item.equipment.Equippable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ArmorTierTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static ItemStack armor(Item item, EquipmentSlot slot, ResourceKey<EquipmentAsset> asset) {
        return armor(item, slot, asset, 0.0, 0.0);
    }

    private static ItemStack armor(
            Item item, EquipmentSlot slot, ResourceKey<EquipmentAsset> asset, double armor, double toughness) {
        Equippable equippable = Equippable.builder(slot)
                .setEquipSound(SoundEvents.ARMOR_EQUIP_IRON)
                .setAsset(asset)
                .build();
        ItemAttributeModifiers.Builder modifiers = ItemAttributeModifiers.builder();
        if (armor > 0.0) {
            modifiers.add(
                    Attributes.ARMOR,
                    new AttributeModifier(
                            Identifier.fromNamespaceAndPath("friendai", "test_armor"),
                            armor,
                            AttributeModifier.Operation.ADD_VALUE),
                    EquipmentSlotGroup.bySlot(slot));
        }
        if (toughness > 0.0) {
            modifiers.add(
                    Attributes.ARMOR_TOUGHNESS,
                    new AttributeModifier(
                            Identifier.fromNamespaceAndPath("friendai", "test_toughness"),
                            toughness,
                            AttributeModifier.Operation.ADD_VALUE),
                    EquipmentSlotGroup.bySlot(slot));
        }
        DataComponentMap components = DataComponentMap.builder()
                .set(DataComponents.EQUIPPABLE, equippable)
                .set(DataComponents.ATTRIBUTE_MODIFIERS, modifiers.build())
                .build();
        Holder.Reference<Item> holder = Holder.Reference.createIntrusive(null, item);
        holder.bindComponents(components);
        return new ItemStack(holder, 1);
    }

    @Test
    void goldSetIsBelowIron() {
        Equipment.ArmorSummary set = Equipment.wornArmor(List.of(
                armor(Items.GOLDEN_HELMET, EquipmentSlot.HEAD, EquipmentAssets.GOLD),
                armor(Items.GOLDEN_CHESTPLATE, EquipmentSlot.CHEST, EquipmentAssets.GOLD),
                armor(Items.GOLDEN_LEGGINGS, EquipmentSlot.LEGS, EquipmentAssets.GOLD),
                armor(Items.GOLDEN_BOOTS, EquipmentSlot.FEET, EquipmentAssets.GOLD)));
        assertTrue(set.tier().ordinal() < Tier.IRON.ordinal(), "gold set reported " + set.tier());
        assertEquals(4, set.pieces());
    }

    @Test
    void chainmailSetIsBelowIron() {
        Equipment.ArmorSummary set = Equipment.wornArmor(List.of(
                armor(Items.CHAINMAIL_HELMET, EquipmentSlot.HEAD, EquipmentAssets.CHAINMAIL),
                armor(Items.CHAINMAIL_CHESTPLATE, EquipmentSlot.CHEST, EquipmentAssets.CHAINMAIL),
                armor(Items.CHAINMAIL_LEGGINGS, EquipmentSlot.LEGS, EquipmentAssets.CHAINMAIL),
                armor(Items.CHAINMAIL_BOOTS, EquipmentSlot.FEET, EquipmentAssets.CHAINMAIL)));
        assertTrue(set.tier().ordinal() < Tier.IRON.ordinal(), "chain set reported " + set.tier());
        assertEquals(4, set.pieces());
    }

    @Test
    void mixedDiamondAndIronSetIsIronNotDiamond() {
        Equipment.ArmorSummary set = Equipment.wornArmor(List.of(
                armor(Items.DIAMOND_CHESTPLATE, EquipmentSlot.CHEST, EquipmentAssets.DIAMOND),
                armor(Items.IRON_LEGGINGS, EquipmentSlot.LEGS, EquipmentAssets.IRON),
                armor(Items.IRON_BOOTS, EquipmentSlot.FEET, EquipmentAssets.IRON)));
        assertEquals(Tier.IRON, set.tier());
        assertEquals(3, set.pieces());
    }

    @Test
    void fullIronAndDiamondSetsKeepTheirTier() {
        Equipment.ArmorSummary iron = Equipment.wornArmor(List.of(
                armor(Items.IRON_HELMET, EquipmentSlot.HEAD, EquipmentAssets.IRON),
                armor(Items.IRON_CHESTPLATE, EquipmentSlot.CHEST, EquipmentAssets.IRON),
                armor(Items.IRON_LEGGINGS, EquipmentSlot.LEGS, EquipmentAssets.IRON),
                armor(Items.IRON_BOOTS, EquipmentSlot.FEET, EquipmentAssets.IRON)));
        assertEquals(Tier.IRON, iron.tier());
        assertEquals(4, iron.pieces());
        Equipment.ArmorSummary diamond = Equipment.wornArmor(List.of(
                armor(Items.DIAMOND_HELMET, EquipmentSlot.HEAD, EquipmentAssets.DIAMOND),
                armor(Items.DIAMOND_CHESTPLATE, EquipmentSlot.CHEST, EquipmentAssets.DIAMOND),
                armor(Items.DIAMOND_LEGGINGS, EquipmentSlot.LEGS, EquipmentAssets.DIAMOND),
                armor(Items.DIAMOND_BOOTS, EquipmentSlot.FEET, EquipmentAssets.DIAMOND)));
        assertEquals(Tier.DIAMOND, diamond.tier());
        assertEquals(4, diamond.pieces());
    }

    @Test
    void unknownMaterialFallsBackToAttributes() {
        ResourceKey<EquipmentAsset> custom =
                ResourceKey.create(EquipmentAssets.ROOT_ID, Identifier.fromNamespaceAndPath("test", "custom"));
        assertEquals(
                Tier.DIAMOND, Equipment.armorTier(armor(Items.IRON_CHESTPLATE, EquipmentSlot.CHEST, custom, 8.0, 2.0)));
        assertEquals(
                Tier.IRON, Equipment.armorTier(armor(Items.IRON_CHESTPLATE, EquipmentSlot.CHEST, custom, 6.0, 0.0)));
    }

    @Test
    void noArmorPiecesIsNone() {
        Holder.Reference<Item> holder = Holder.Reference.createIntrusive(null, Items.IRON_SWORD);
        holder.bindComponents(DataComponentMap.EMPTY);
        ItemStack sword = new ItemStack(holder, 1);
        Equipment.ArmorSummary none = Equipment.wornArmor(List.of(ItemStack.EMPTY, sword));
        assertEquals(Tier.NONE, none.tier());
        assertEquals(0, none.pieces());
    }
}
