package dev.friendai.features.construction.base;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.coordination.TeamHelpPolicy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BaseSupplyAndHelpTest {
    @Test
    void supplyRoutingKeepsProtectedStockAndUsesFallbackWhenPrimaryIsFull() {
        List<BaseSupplyPolicy.Warehouse> warehouses = List.of(
                new BaseSupplyPolicy.Warehouse("barn", "oak_log", 5, 2),
                new BaseSupplyPolicy.Warehouse("workshop", "oak_log", 16, 1));
        BaseSupplyPolicy.Plan plan = BaseSupplyPolicy.plan(
                List.of(new BaseSupplyPolicy.Deficit("workshop", "oak_log", 20, 1)),
                warehouses,
                Map.of("oak_log", 24),
                4);
        assertEquals(2, plan.deliveries().size());
        assertEquals("barn", plan.deliveries().get(0).warehouse());
        assertFalse(plan.deliveries().get(0).fallback());
        assertEquals(5, plan.deliveries().get(0).count());
        assertEquals("workshop", plan.deliveries().get(1).warehouse());
        assertTrue(plan.deliveries().get(1).fallback(), "the full primary falls back to the next warehouse");
        assertEquals(15, plan.deliveries().get(1).count());
        assertEquals(0, plan.unassigned(), "the protected floor stays behind while stock moves");
        BaseSupplyPolicy.Plan short_ = BaseSupplyPolicy.plan(
                List.of(new BaseSupplyPolicy.Deficit("workshop", "oak_log", 30, 1)),
                warehouses,
                Map.of("oak_log", 24),
                4);
        assertEquals(10, short_.unassigned(), "stock beyond the floor and warehouse room stays unsent");
    }

    @Test
    void supplyRoutingHonoursCategoriesAndProtectsStock() {
        BaseSupplyPolicy.Plan plan = BaseSupplyPolicy.plan(
                List.of(new BaseSupplyPolicy.Deficit("farm", "wheat", 10, 1)),
                List.of(new BaseSupplyPolicy.Warehouse("barn", "wheat", 32, 1)),
                Map.of("wheat", 8),
                4);
        assertEquals(4, plan.deliveries().get(0).count());
        assertEquals(6, plan.unassigned());
    }

    @Test
    void teamHelpChoosesSpareAxeOrCraftsOneWithSpareStock() {
        var need = new TeamHelpPolicy.Need("wood-job", "wood", false);
        var donorWithSpare =
                new TeamHelpPolicy.Donor("Mira", Map.of("minecraft:stone_axe", 1), Map.of(), false, List.of());
        var spare = TeamHelpPolicy.choose(need, List.of(donorWithSpare), Set.of());
        assertTrue(spare.isPresent());
        assertFalse(spare.get().crafted());
        assertEquals("minecraft:stone_axe", spare.get().item());

        var crafter = new TeamHelpPolicy.Donor(
                "Mira",
                Map.of("minecraft:cobblestone", 3, "minecraft:stick", 2),
                Map.of("minecraft:stick", 1),
                true,
                List.of(new TeamHelpPolicy.Recipe(
                        "minecraft:stone_axe", 1, Map.of("minecraft:cobblestone", 3, "minecraft:stick", 2))));
        assertTrue(
                TeamHelpPolicy.choose(need, List.of(crafter), Set.of()).isEmpty(),
                "reserved sticks cannot be promised");
        var noReserve = new TeamHelpPolicy.Donor(
                "Mira",
                Map.of("minecraft:cobblestone", 3, "minecraft:stick", 2),
                Map.of(),
                true,
                List.of(new TeamHelpPolicy.Recipe(
                        "minecraft:stone_axe", 1, Map.of("minecraft:cobblestone", 3, "minecraft:stick", 2))));
        var offer = TeamHelpPolicy.choose(need, List.of(noReserve), Set.of());
        assertTrue(offer.isPresent());
        assertTrue(offer.get().crafted());
        assertTrue(
                TeamHelpPolicy.choose(need, List.of(noReserve), Set.of("wood-job"))
                        .isEmpty(),
                "the same need is not offered twice");
    }
}
