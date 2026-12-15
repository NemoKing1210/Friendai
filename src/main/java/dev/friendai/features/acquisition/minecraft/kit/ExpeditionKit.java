package dev.friendai.features.acquisition.minecraft.kit;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.acquisition.ToolKind;
import dev.friendai.features.acquisition.ToolNeed;
import dev.friendai.features.acquisition.minecraft.search.DropIndex;
import dev.friendai.features.knowledge.search.ExpeditionKitPolicy;
import dev.friendai.features.knowledge.search.ExpeditionKitPolicy.Facts;
import dev.friendai.features.knowledge.search.ExpeditionKitPolicy.Stack;
import dev.friendai.world.food.Food;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.item.equipment.Equippable;
import org.jetbrains.annotations.Nullable;

/**
 * Reads the companion's body into the pure {@link ExpeditionKitPolicy}: what it carries, what it wears, the effects
 * it has or a potion would give it.
 *
 * <p>Minecraft-side only; the decision itself lives in the pure policy so a unit test can pin every rule without a
 * world.
 */
public final class ExpeditionKit {
    private final CompanionEntity companion;
    private final ServerLevel level;
    /**
     * Block ids the current departure is looking for; a pickaxe that cannot harvest any of them contributes no
     * digging capacity. Empty when the caller has no specific target, and then every pickaxe counts.
     */
    private final Set<String> targetBlocks;

    public ExpeditionKit(CompanionEntity companion) {
        this(companion, Set.of());
    }

    public ExpeditionKit(CompanionEntity companion, Set<String> targetBlocks) {
        this.companion = companion;
        this.level = (ServerLevel) companion.level();
        this.targetBlocks = Set.copyOf(targetBlocks == null ? Set.of() : targetBlocks);
    }

    /** Every unmet requirement for the stage, most fundamental first; empty means ready to leave. */
    public List<String> problems(ExpeditionKitPolicy.Stage stage) {
        return problems(stage, false);
    }

    /** The same check for a trip that leaves the owner's surroundings; its hazards are then real. */
    public List<String> problems(ExpeditionKitPolicy.Stage stage, boolean expedition) {
        return ExpeditionKitPolicy.problems(stage, facts(expedition));
    }

    /**
     * Effect supplies the stage counts on, by item id, so the runner reserves them while the stage is claimed. One
     * of each carried potion kind the stage needs is enough: a reserve protects a stack, not a dose count.
     */
    public Map<String, Integer> suppliesToKeep(ExpeditionKitPolicy.Stage stage) {
        Map<String, Integer> kept = new LinkedHashMap<>();
        if (!stage.fireEffect() && !stage.waterBreathing()) {
            return Map.of();
        }
        Set<String> needed = new LinkedHashSet<>();
        if (stage.fireEffect()) needed.add("minecraft:fire_resistance");
        if (stage.waterBreathing()) needed.add("minecraft:water_breathing");
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (stack.isEmpty()) continue;
            Set<String> granted = new LinkedHashSet<>();
            PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
            if (contents != null) {
                for (MobEffectInstance instance : contents.getAllEffects()) {
                    granted.add(instance.getEffect().getRegisteredName());
                }
            }
            if (!java.util.Collections.disjoint(granted, needed)) {
                kept.merge(
                        BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                        Math.max(
                                1,
                                kept.getOrDefault(
                                        BuiltInRegistries.ITEM
                                                .getKey(stack.getItem())
                                                .toString(),
                                        0)),
                        Math::max);
            }
        }
        return kept.isEmpty() ? Map.of() : Map.copyOf(kept);
    }

    /** The live body, read the way the pure policy expects. */
    public Facts facts() {
        return facts(false);
    }

    /** The live body, told whether the trip is an expedition. */
    public Facts facts(boolean expedition) {
        List<Stack> carried = new ArrayList<>();
        int free = 0;
        int arrows = 0;
        int foodPoints = 0;
        boolean bow = false;
        Set<String> effects = new LinkedHashSet<>();
        for (MobEffectInstance instance : companion.getActiveEffects()) {
            effects.add(instance.getEffect().getRegisteredName());
        }
        ItemStack held = companion.getMainHandItem();
        if (!held.isEmpty()) {
            carried.add(stackOf(held));
            effects.addAll(grantedEffects(held));
        }
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (stack.isEmpty()) {
                free++;
                continue;
            }
            carried.add(stackOf(stack));
            if (stack.is(ItemTags.ARROWS)) {
                arrows += stack.getCount();
            }
            if (stack.is(Items.BOW)) {
                bow = true;
            }
            var food = stack.get(DataComponents.FOOD);
            if (food != null && Food.isSafe(companion, stack, false)) {
                foodPoints += food.nutrition() * stack.getCount();
            }
            effects.addAll(grantedEffects(stack));
        }
        ItemStack offhand = companion.getItemBySlot(EquipmentSlot.OFFHAND);
        bow |= offhand.is(Items.BOW);
        Map<String, Stack> worn = new LinkedHashMap<>();
        worn.put(ExpeditionKitPolicy.SLOT_MAINHAND, stackOf(held));
        worn.put(ExpeditionKitPolicy.SLOT_OFFHAND, stackOf(offhand));
        worn.put(ExpeditionKitPolicy.SLOT_HEAD, stackOf(companion.getItemBySlot(EquipmentSlot.HEAD)));
        worn.put(ExpeditionKitPolicy.SLOT_CHEST, stackOf(companion.getItemBySlot(EquipmentSlot.CHEST)));
        worn.put(ExpeditionKitPolicy.SLOT_LEGS, stackOf(companion.getItemBySlot(EquipmentSlot.LEGS)));
        worn.put(ExpeditionKitPolicy.SLOT_FEET, stackOf(companion.getItemBySlot(EquipmentSlot.FEET)));
        return new Facts(companion.hunger().food(), free, carried, worn, arrows, effects, bow, expedition, foodPoints);
    }

    /**
     * The stack shape one item has for the policy: the durability left, the tool kind it serves, its armor slot and
     * points, and every enchantment as a registry-name level.
     */
    public Stack stackOf(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return new Stack("", 0);
        }
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        int durability = stack.isDamageableItem() ? stack.getMaxDamage() - stack.getDamageValue() : Integer.MAX_VALUE;
        Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
        String armorSlot = equippable == null ? "" : slotName(equippable.slot());
        double armor = equippable == null ? 0.0 : armorPoints(stack, equippable.slot());
        return new Stack(
                id,
                stack.getCount(),
                durability,
                toolKind(id),
                armorSlot,
                armor,
                enchantments(stack),
                harvestsTarget(stack));
    }

    /**
     * Whether a pickaxe can harvest any block the current stage is looking for. A pickaxe of too low a tier still
     * breaks the block, but it destroys the drop; counting it as digging capacity would send the companion on a trip
     * it cannot finish. Non-pickaxes are not asked: the capacity rule only sums pickaxes.
     */
    private boolean harvestsTarget(ItemStack stack) {
        if (targetBlocks.isEmpty() || !stack.is(ItemTags.PICKAXES)) {
            return true;
        }
        for (String id : targetBlocks) {
            Identifier key = Identifier.tryParse(id);
            if (key == null || !BuiltInRegistries.BLOCK.containsKey(key)) {
                continue;
            }
            if (stack.isCorrectToolForDrops(
                    BuiltInRegistries.BLOCK.getValue(key).defaultBlockState())) {
                return true;
            }
        }
        return false;
    }

    /** The tool kind the item serves, through the same vanilla tag lookup the acquisition adapter uses. */
    private Set<String> toolKind(String itemId) {
        ToolNeed need = DropIndex.of(level).toolOf(itemId);
        return need.kind() == ToolKind.HAND ? Set.of() : Set.of(need.kind().name());
    }

    private static double armorPoints(ItemStack stack, EquipmentSlot slot) {
        ItemAttributeModifiers modifiers = stack.get(DataComponents.ATTRIBUTE_MODIFIERS);
        return modifiers == null ? 0.0 : modifiers.compute(Attributes.ARMOR, 0.0, slot);
    }

    /** Every enchantment on the stack by registry name; an unregistered one is skipped rather than guessed. */
    private static Map<String, Integer> enchantments(ItemStack stack) {
        ItemEnchantments enchantments = stack.getEnchantments();
        if (enchantments.isEmpty()) {
            return Map.of();
        }
        Map<String, Integer> ids = new LinkedHashMap<>();
        for (var holder : enchantments.keySet()) {
            String name = holder.getRegisteredName();
            if (!name.startsWith("[unregistered")) {
                ids.put(name, enchantments.getLevel(holder));
            }
        }
        return ids;
    }

    /** The effect kinds a carried potion would give, so a stage can ask for them before departure. */
    private static Set<String> grantedEffects(ItemStack stack) {
        PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
        if (contents == null) {
            return Set.of();
        }
        Set<String> ids = new LinkedHashSet<>();
        for (MobEffectInstance instance : contents.getAllEffects()) {
            ids.add(instance.getEffect().getRegisteredName());
        }
        return ids;
    }

    private static String slotName(EquipmentSlot slot) {
        return switch (slot) {
            case HEAD -> ExpeditionKitPolicy.SLOT_HEAD;
            case CHEST -> ExpeditionKitPolicy.SLOT_CHEST;
            case LEGS -> ExpeditionKitPolicy.SLOT_LEGS;
            case FEET -> ExpeditionKitPolicy.SLOT_FEET;
            case OFFHAND -> ExpeditionKitPolicy.SLOT_OFFHAND;
            default -> ExpeditionKitPolicy.SLOT_MAINHAND;
        };
    }

    /** The armor slot name of an item, or empty when it is not armor. */
    public static String armorSlotOf(ItemStack stack) {
        Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
        return equippable == null ? "" : slotName(equippable.slot());
    }

    /**
     * Whether the bag holds armor the current stage would rather wear: departure puts it on first, so a stage never
     * refuses a trip whose better armor is only sitting in the bag.
     */
    public boolean wouldWearBetter(ExpeditionKitPolicy.Stage stage) {
        Facts facts = facts();
        Map<String, Stack> worn = facts.worn();
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (stack.isEmpty()) {
                continue;
            }
            String armorSlot = armorSlotOf(stack);
            if (armorSlot.isEmpty()) {
                continue;
            }
            Stack candidate = stackOf(stack);
            if (!ExpeditionKitPolicy.keepWorn(
                    worn.get(armorSlot), candidate, ExpeditionKitPolicy.relevantEnchantments(stage))) {
                return true;
            }
        }
        return false;
    }
}
