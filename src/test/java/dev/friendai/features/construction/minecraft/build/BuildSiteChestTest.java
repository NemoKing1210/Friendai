package dev.friendai.features.construction.minecraft.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class BuildSiteChestTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @SuppressWarnings("unchecked")
    private static ItemStack stack(Item item, int count) {
        Holder.Reference<Item> holder = (Holder.Reference<Item>) item.builtInRegistryHolder();
        holder.bindComponents(DataComponentMap.builder()
                .set(DataComponents.MAX_STACK_SIZE, 64)
                .build());
        return new ItemStack(holder, count);
    }

    @Test
    void removesOnlyUnneededItemsAndReturnsThemAsOverflow() {
        SimpleContainer chest = new SimpleContainer(BuildSiteChest.SLOTS);
        chest.setItem(0, stack(Items.COBBLESTONE, 10));
        chest.setItem(1, stack(Items.STICK, 3));
        List<ItemStack> overflow = new ArrayList<>();

        int removed = BuildSiteChest.filter(chest, Set.of(Items.COBBLESTONE), overflow::add);

        assertEquals(1, removed);
        assertTrue(chest.getItem(1).isEmpty(), "the unneeded sticks left the chest");
        assertEquals(10, chest.getItem(0).getCount(), "needed surplus stays so it can remain as a leftover");
        assertEquals(1, overflow.size());
        assertEquals(Items.STICK, overflow.getFirst().getItem());
        assertEquals(3, overflow.getFirst().getCount());
    }

    @Test
    void neededTypesIncludeFoundationFillCells() {
        dev.friendai.features.construction.blueprint.Blueprint blueprint =
                new dev.friendai.features.construction.blueprint.Blueprint(
                        "site",
                        1,
                        1,
                        1,
                        List.of(new dev.friendai.features.construction.blueprint.BlockSpec(
                                0, 0, 0, "minecraft:oak_planks")));
        var record = new BlueprintStore.InProgress(
                blueprint,
                net.minecraft.core.BlockPos.ZERO,
                net.minecraft.world.level.block.Rotation.NONE,
                true,
                false,
                List.of(),
                "0123456789abcdef0123456789abcdef",
                Set.of(),
                List.of(),
                "",
                "minecraft:overworld",
                "");
        var foundation = List.of(new Placement.PlacedSpec(
                new net.minecraft.core.BlockPos(0, -1, 0),
                net.minecraft.world.level.block.Blocks.DIRT.defaultBlockState()));

        Set<Item> types = BuildSiteChest.neededTypes(record, foundation);

        assertTrue(types.contains(Items.OAK_PLANKS), "blueprint material stays needed");
        assertTrue(types.contains(Items.DIRT), "foundation fill material is included: " + types);
    }

    @Test
    void rowsReportNeededCarriedAndStoredCountsSortedByItemId() {
        SimpleContainer chest = new SimpleContainer(BuildSiteChest.SLOTS);
        chest.setItem(0, stack(Items.COBBLESTONE, 4));
        chest.setItem(1, stack(Items.OAK_PLANKS, 2));
        chest.setItem(2, stack(Items.COBBLESTONE, 6));

        List<BuildSiteChest.Row> rows = BuildSiteChest.rows(
                new java.util.LinkedHashMap<>(Map.of(
                        Items.OAK_PLANKS, 5,
                        Items.COBBLESTONE, 10)),
                Map.of(Items.COBBLESTONE, 3),
                chest);

        assertEquals(2, rows.size());
        assertEquals("minecraft:cobblestone", rows.get(0).itemId());
        assertEquals(10, rows.get(0).needed());
        assertEquals(3, rows.get(0).carried());
        assertEquals(10, rows.get(0).stored());
        assertEquals("minecraft:oak_planks", rows.get(1).itemId());
        assertEquals(5, rows.get(1).needed());
        assertEquals(0, rows.get(1).carried());
        assertEquals(2, rows.get(1).stored());
    }
}
