package dev.friendai.features.farming.minecraft;

import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.AttachedStemBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CaveVines;
import net.minecraft.world.level.block.ChorusFlowerBlock;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.KelpBlock;
import net.minecraft.world.level.block.KelpPlantBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.SugarCaneBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.state.BlockState;

/** What can be harvested, and which item replants it. */
public final class Crops {
    private Crops() {}

    /** The ripe block at pos, or empty if there is nothing to harvest there. */
    public static Optional<Harvestable> harvestable(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof CropBlock crop && crop.isMaxAge(state)) {
            return Optional.of(new Harvestable(
                    pos.immutable(), Harvestable.Kind.CROP, seedFor(state).orElse(null)));
        }
        if (state.getBlock() instanceof NetherWartBlock && state.getValue(NetherWartBlock.AGE) >= 3) {
            return Optional.of(new Harvestable(pos.immutable(), Harvestable.Kind.NETHER_WART, Items.NETHER_WART));
        }
        if ((state.is(Blocks.MELON) || state.is(Blocks.PUMPKIN)) && hasAttachedStem(level, pos)) {
            return Optional.of(new Harvestable(pos.immutable(), Harvestable.Kind.FRUIT, null));
        }
        if (state.getBlock() instanceof SugarCaneBlock
                && level.getBlockState(pos.below()).getBlock() instanceof SugarCaneBlock) {
            return Optional.of(new Harvestable(pos.immutable(), Harvestable.Kind.CANE, null));
        }
        if (state.getBlock() instanceof SweetBerryBushBlock && state.getValue(SweetBerryBushBlock.AGE) >= 2) {
            return Optional.of(new Harvestable(pos.immutable(), Harvestable.Kind.BERRIES, null));
        }
        if (state.getBlock() instanceof CaveVines && CaveVines.hasGlowBerries(state)) {
            return Optional.of(new Harvestable(pos.immutable(), Harvestable.Kind.GLOW_BERRIES, null));
        }
        if (state.is(Blocks.CACTUS) && !level.getBlockState(pos.above()).is(Blocks.CACTUS)) {
            return Optional.of(new Harvestable(pos.immutable(), Harvestable.Kind.PLANT, Items.CACTUS));
        }
        if (state.is(Blocks.BAMBOO) && !level.getBlockState(pos.above()).is(Blocks.BAMBOO)) {
            return Optional.of(new Harvestable(pos.immutable(), Harvestable.Kind.PLANT, Items.BAMBOO));
        }
        if (state.getBlock() instanceof CocoaBlock && state.getValue(CocoaBlock.AGE) >= CocoaBlock.MAX_AGE) {
            return Optional.of(new Harvestable(pos.immutable(), Harvestable.Kind.PLANT, null));
        }
        if (state.getBlock() instanceof KelpBlock
                && !(level.getBlockState(pos.above()).getBlock() instanceof KelpBlock)
                && !(level.getBlockState(pos.above()).getBlock() instanceof KelpPlantBlock)) {
            return Optional.of(new Harvestable(pos.immutable(), Harvestable.Kind.PLANT, null));
        }
        if (state.getBlock() instanceof ChorusFlowerBlock
                && state.getValue(ChorusFlowerBlock.AGE) >= ChorusFlowerBlock.DEAD_AGE) {
            return Optional.of(new Harvestable(pos.immutable(), Harvestable.Kind.FRUIT, null));
        }
        if (state.getBlock() instanceof HugeMushroomBlock
                && !(level.getBlockState(pos.above()).getBlock() instanceof HugeMushroomBlock)) {
            return Optional.of(new Harvestable(pos.immutable(), Harvestable.Kind.FRUIT, null));
        }
        return Optional.empty();
    }

    /** The item that plants this crop again. */
    public static Optional<Item> seedFor(BlockState state) {
        if (state.getBlock() instanceof CropBlock) {
            return Optional.of(state.getBlock().asItem());
        }
        if (state.getBlock() instanceof NetherWartBlock) {
            return Optional.of(Items.NETHER_WART);
        }
        if (state.getBlock() instanceof SweetBerryBushBlock) {
            return Optional.of(Items.SWEET_BERRIES);
        }
        if (state.getBlock() instanceof SugarCaneBlock) {
            return Optional.of(Items.SUGAR_CANE);
        }
        if (state.is(Blocks.CACTUS)) return Optional.of(Items.CACTUS);
        if (state.is(Blocks.BAMBOO)) return Optional.of(Items.BAMBOO);
        return Optional.empty();
    }

    /**
     * Resolves a player or model word for a crop ("wheat", "minecraft:carrots") to the seed item that plants it,
     * using the same registry-backed crop facts the planner uses. Empty for an unknown or non-plantable word.
     */
    public static java.util.Optional<Item> resolveSeed(String text, net.minecraft.server.level.ServerLevel level) {
        if (text == null || text.isBlank()) return java.util.Optional.empty();
        String stripped = text.strip();
        net.minecraft.resources.Identifier id = net.minecraft.resources.Identifier.tryParse(stripped);
        if (id == null) return java.util.Optional.empty();
        String key = id.toString();
        Item direct = net.minecraft.core.registries.BuiltInRegistries.ITEM.containsKey(id)
                ? net.minecraft.core.registries.BuiltInRegistries.ITEM.getValue(id)
                : null;
        if (direct != null && isPlantableSeed(direct)) return java.util.Optional.of(direct);
        String seedId = switch (key) {
            case "minecraft:wheat" -> "minecraft:wheat_seeds";
            case "minecraft:beetroot" -> "minecraft:beetroot_seeds";
            case "minecraft:carrots", "minecraft:carrot" -> "minecraft:carrot";
            case "minecraft:potatoes", "minecraft:potato" -> "minecraft:potato";
            case "minecraft:nether_wart" -> "minecraft:nether_wart";
            case "minecraft:cocoa", "minecraft:cocoa_beans" -> "minecraft:cocoa_beans";
            case "minecraft:kelp" -> "minecraft:kelp";
            case "minecraft:chorus_fruit", "minecraft:chorus_flower" -> "minecraft:chorus_flower";
            default -> null;
        };
        if (seedId != null) {
            Item resolved = item(seedId);
            if (isPlantableSeed(resolved)) return java.util.Optional.of(resolved);
        }
        var book = CropIndex.of(level);
        var info = book.byCrop(key)
                .or(() -> book.bySeed(key))
                .or(() -> book.plantable().stream()
                        .filter(row -> row.produce().equals(key))
                        .findFirst());
        if (info.isPresent()) {
            Item resolved = item(info.get().seed());
            if (isPlantableSeed(resolved)) return java.util.Optional.of(resolved);
        }
        return java.util.Optional.empty();
    }

    private static Item item(String id) {
        net.minecraft.resources.Identifier parsed = net.minecraft.resources.Identifier.tryParse(id);
        return parsed != null && net.minecraft.core.registries.BuiltInRegistries.ITEM.containsKey(parsed)
                ? net.minecraft.core.registries.BuiltInRegistries.ITEM.getValue(parsed)
                : Items.AIR;
    }

    /** Whether the item can be planted on farmland. */
    public static boolean isPlantableSeed(Item item) {
        if (item == Items.WHEAT_SEEDS
                || item == Items.CARROT
                || item == Items.POTATO
                || item == Items.BEETROOT_SEEDS
                || item == Items.NETHER_WART
                || item == Items.CACTUS
                || item == Items.BAMBOO) {
            return true;
        }
        return item instanceof BlockItem blockItem && blockItem.getBlock() instanceof CropBlock;
    }

    /** Whether a seed can be planted on the block below. */
    public static boolean isReplantSurface(BlockState below, Item seed) {
        if (seed == Items.NETHER_WART) return below.is(Blocks.SOUL_SAND);
        if (seed == Items.CACTUS) return below.is(net.minecraft.tags.BlockTags.SAND);
        if (seed == Items.BAMBOO) {
            return below.is(net.minecraft.tags.BlockTags.DIRT)
                    || below.is(net.minecraft.tags.BlockTags.SAND)
                    || below.is(Blocks.GRAVEL)
                    || below.is(Blocks.MUD);
        }
        return below.is(Blocks.FARMLAND);
    }

    /** Whether the block is a crop the companion planted, for reporting. */
    public static boolean isCrop(BlockState state) {
        return state.getBlock() instanceof CropBlock
                || state.getBlock() instanceof NetherWartBlock
                || state.getBlock() instanceof CocoaBlock
                || state.getBlock() instanceof KelpBlock
                || state.getBlock() instanceof KelpPlantBlock
                || state.getBlock() instanceof ChorusFlowerBlock
                || state.getBlock() instanceof HugeMushroomBlock
                || state.is(Blocks.CACTUS)
                || state.is(Blocks.BAMBOO);
    }

    private static boolean hasAttachedStem(ServerLevel level, BlockPos pos) {
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            BlockPos stemPos = pos.relative(direction);
            BlockState stem = level.getBlockState(stemPos);
            if (stem.getBlock() instanceof AttachedStemBlock
                    && stem.getValue(AttachedStemBlock.FACING) == direction.getOpposite()) {
                return true;
            }
        }
        return false;
    }
}
