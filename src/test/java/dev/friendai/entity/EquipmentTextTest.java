package dev.friendai.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class EquipmentTextTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void plainStacksStayTerse() {
        assertEquals("diamond_sword", EquipmentText.itemLabel(stack(Items.DIAMOND_SWORD, 0)));
        assertEquals("iron_helmet", EquipmentText.itemLabel(stack(Items.IRON_HELMET, 0)));
    }

    @Test
    void damagedStackShowsPercentAndPoints() {
        ItemStack pickaxe = stack(Items.DIAMOND_PICKAXE, 1561);
        pickaxe.setDamageValue(390);
        assertEquals("diamond_pickaxe (75% 1171/1561)", EquipmentText.itemLabel(pickaxe));
    }

    @Test
    void enchantedStackNamesEnchantments() {
        ItemStack sword = stack(Items.DIAMOND_SWORD, 0);
        enchant(sword, "sharpness", 5);
        enchant(sword, "unbreaking", 3);
        assertEquals("diamond_sword (sharpness 5, unbreaking 3)", EquipmentText.itemLabel(sword));
    }

    @Test
    void damagedEnchantedStackShowsBoth() {
        ItemStack sword = stack(Items.IRON_SWORD, 250);
        sword.setDamageValue(125);
        enchant(sword, "sharpness", 5);
        assertEquals("iron_sword (50% 125/250, sharpness 5)", EquipmentText.itemLabel(sword));
    }

    @Test
    void equipmentLineIsCapped() {
        assertEquals("short", EquipmentText.capLine("short"));
        String capped = EquipmentText.capLine("x".repeat(EquipmentText.MAX_LINE + 50));
        assertEquals(EquipmentText.MAX_LINE, capped.length());
        assertTrue(capped.endsWith("..."), capped);
    }

    @SuppressWarnings("unchecked")
    private static ItemStack stack(Item item, int maxDamage) {
        Holder.Reference<Item> holder = (Holder.Reference<Item>) item.builtInRegistryHolder();
        DataComponentMap.Builder components = DataComponentMap.builder().set(DataComponents.MAX_STACK_SIZE, 1);
        if (maxDamage > 0) {
            components.set(DataComponents.MAX_DAMAGE, maxDamage);
            components.set(DataComponents.DAMAGE, 0);
        }
        holder.bindComponents(components.build());
        return new ItemStack(holder, 1);
    }

    private static void enchant(ItemStack stack, String name, int level) {
        Holder<Enchantment> holder = Holder.Reference.createStandAlone(
                null, ResourceKey.create(Registries.ENCHANTMENT, Identifier.withDefaultNamespace(name)));
        ItemEnchantments.Mutable mutable = new ItemEnchantments.Mutable(stack.getEnchantments());
        mutable.set(holder, level);
        stack.set(DataComponents.ENCHANTMENTS, mutable.toImmutable());
    }
}
