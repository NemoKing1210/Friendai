package dev.friendai.features.farming.minecraft;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.farming.CellKind;
import dev.friendai.features.farming.FarmSnapshot;
import dev.friendai.features.farming.FieldCell;
import dev.friendai.features.farming.FoodNeed;
import dev.friendai.features.farming.Soil;
import dev.friendai.task.TaskContext;
import dev.friendai.world.food.Food;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;

/** Reads the world around a farm into the pure planner's {@link FarmSnapshot}. Server thread only. */
public final class FarmSnapshotBuilder {
    private static final int WATER_RADIUS = 4;

    private FarmSnapshotBuilder() {}

    /** Scans the disc around the centre (dy -2..2), skipping the excluded positions. */
    public static FarmSnapshot build(TaskContext c, BlockPos center, int radius, Set<BlockPos> exclude) {
        ServerLevel level = c.level();
        CompanionEntity companion = c.companion();
        List<FieldCell> cells = new ArrayList<>();
        // The water search around a tillable cell looks at the cell's own layer and the one below, so the water blocks
        // are read once for the whole scan instead of rescanning a 9x9 disc for every candidate.
        Set<Long> water = radius <= MAX_PREPARED_WATER_SCAN ? waterBlocks(level, center, radius) : null;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz > radius * radius) {
                    continue;
                }
                for (int dy = -2; dy <= 2; dy++) {
                    BlockPos pos = center.offset(dx, dy, dz).immutable();
                    if (exclude.contains(pos)) {
                        continue;
                    }
                    FieldCell cell = classify(level, pos, dx, dy, dz, water);
                    if (cell != null) {
                        cells.add(cell);
                    }
                }
            }
        }
        Map<String, Integer> inventory = new HashMap<>();
        boolean carriesFood = false;
        int boneMeal = 0;
        boolean hasHoe = companion.getMainHandItem().is(ItemTags.HOES);
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (stack.isEmpty()) {
                continue;
            }
            inventory.merge(CropIndex.id(stack.getItem()), stack.getCount(), Integer::sum);
            hasHoe |= stack.is(ItemTags.HOES);
            // Carrots and potatoes in the bag are planting stock, not a meal the companion counts on.
            carriesFood |= !Crops.isPlantableSeed(stack.getItem()) && Food.isSafe(companion, stack, false);
            if (stack.is(Items.BONE_MEAL)) {
                boneMeal += stack.getCount();
            }
        }
        FoodNeed need = FoodNeed.of(companion.hunger().food(), carriesFood);
        return new FarmSnapshot(cells, inventory, hasHoe, boneMeal, need);
    }

    /** Largest radius whose water lookup is precomputed; a wider farm keeps the direct per-cell check. */
    private static final int MAX_PREPARED_WATER_SCAN = 12;

    /**
     * Every water block in the scanned box, keyed by position. A tillable cell looks for water in its own layer and
     * the one below within {@value #WATER_RADIUS}, so this is exactly the set that can answer those lookups; reading
     * the world once here replaces up to eighty-one world reads per candidate cell.
     */
    private static Set<Long> waterBlocks(ServerLevel level, BlockPos center, int radius) {
        Set<Long> water = new HashSet<>();
        int reach = radius + WATER_RADIUS;
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dz = -reach; dz <= reach; dz++) {
                for (int dy = -2 - WATER_RADIUS; dy <= 2 + WATER_RADIUS; dy++) {
                    BlockPos at = center.offset(dx, dy, dz);
                    if (level.getBlockState(at).is(Blocks.WATER)) {
                        water.add(positionKey(at));
                    }
                }
            }
        }
        return water;
    }

    private static long positionKey(BlockPos pos) {
        return (((long) pos.getX() & 0x3ffffffL) << 38)
                | (((long) pos.getY() & 0xfffL) << 26)
                | ((long) pos.getZ() & 0x3ffffffL);
    }

    private static FieldCell classify(ServerLevel level, BlockPos pos, int dx, int dy, int dz, Set<Long> water) {
        BlockState state = level.getBlockState(pos);
        Optional<Harvestable> ripe = Crops.harvestable(level, pos);
        if (ripe.isPresent()) {
            Harvestable harvestable = ripe.get();
            boolean replants = harvestable.kind() == Harvestable.Kind.CROP
                    || harvestable.kind() == Harvestable.Kind.NETHER_WART
                    || harvestable.kind() == Harvestable.Kind.PLANT;
            String seed = replants && harvestable.replant() != null ? CropIndex.id(harvestable.replant()) : null;
            return new FieldCell(
                    dx, dy, dz, CellKind.RIPE, CropIndex.blockId(state.getBlock()), seed, ageOf(state), null);
        }
        if (state.getBlock() instanceof CropBlock || state.getBlock() instanceof NetherWartBlock) {
            return new FieldCell(
                    dx, dy, dz, CellKind.GROWING, CropIndex.blockId(state.getBlock()), null, ageOf(state), null);
        }
        boolean airAbove = level.getBlockState(pos.above()).isAir();
        if (airAbove && state.is(Blocks.FARMLAND)) {
            return new FieldCell(dx, dy, dz, CellKind.EMPTY_SOIL, null, null, 0, Soil.FARMLAND);
        }
        if (airAbove && state.is(Blocks.SOUL_SAND)) {
            return new FieldCell(dx, dy, dz, CellKind.EMPTY_SOIL, null, null, 0, Soil.SOUL_SAND);
        }
        if (tillCandidate(level, pos, water)) {
            return new FieldCell(dx, dy, dz, CellKind.TILLABLE, null, null, 0, null);
        }
        return null;
    }

    private static int ageOf(BlockState state) {
        // CropBlock keeps its age property protected; every crop names it "age".
        for (Property<?> property : state.getProperties()) {
            if (property instanceof IntegerProperty age && age.getName().equals("age")) {
                return state.getValue(age);
            }
        }
        return 0;
    }

    /** Dirt-like ground with air above and water within {@value #WATER_RADIUS} blocks on its layer or the one below. */
    public static boolean isTillCandidate(ServerLevel level, BlockPos pos) {
        return tillCandidate(level, pos, null);
    }

    /**
     * @param water the scanned water positions, or null to read the world directly for this cell
     */
    private static boolean tillCandidate(ServerLevel level, BlockPos pos, Set<Long> water) {
        BlockState state = level.getBlockState(pos);
        if (!(state.is(Blocks.DIRT)
                || state.is(Blocks.GRASS_BLOCK)
                || state.is(Blocks.DIRT_PATH)
                || state.is(Blocks.COARSE_DIRT))) {
            return false;
        }
        if (!level.getBlockState(pos.above()).isAir()) {
            return false;
        }
        if (water != null) {
            for (int dx = -WATER_RADIUS; dx <= WATER_RADIUS; dx++) {
                for (int dz = -WATER_RADIUS; dz <= WATER_RADIUS; dz++) {
                    if (dx * dx + dz * dz > WATER_RADIUS * WATER_RADIUS) continue;
                    if (water.contains(positionKey(pos.offset(dx, 0, dz)))
                            || water.contains(positionKey(pos.offset(dx, -1, dz)))) {
                        return true;
                    }
                }
            }
            return false;
        }
        for (int dx = -WATER_RADIUS; dx <= WATER_RADIUS; dx++) {
            for (int dz = -WATER_RADIUS; dz <= WATER_RADIUS; dz++) {
                if (dx * dx + dz * dz > WATER_RADIUS * WATER_RADIUS) {
                    continue;
                }
                if (level.getBlockState(pos.offset(dx, 0, dz)).is(Blocks.WATER)
                        || level.getBlockState(pos.offset(dx, -1, dz)).is(Blocks.WATER)) {
                    return true;
                }
            }
        }
        return false;
    }
}
