package dev.friendai.features.acquisition.minecraft.search;

import com.mojang.authlib.GameProfile;
import dev.friendai.features.acquisition.Source;
import dev.friendai.features.acquisition.SourceBook;
import dev.friendai.features.acquisition.ToolKind;
import dev.friendai.features.acquisition.ToolNeed;
import dev.friendai.foundation.item.OreDepths;
import dev.friendai.foundation.item.Tier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What blocks and mobs drop, learned by probing them once per server: every block's default state is evaluated
 * with reference tools, and every creature's default loot table is rolled, so datapacks and mods are covered
 * without a hand-written table. The result is the planner's {@link SourceBook}.
 */
public final class DropIndex implements SourceBook {
    private static final Logger LOGGER = LoggerFactory.getLogger("friendai/obtain");
    /**
     * Rolls per block and per creature. A creature that drops 0–2 of an item is missed entirely once in 243 builds at
     * five rolls, which is enough to lose a shard — every class of a GameTest shard builds its own index — and, more
     * importantly, to teach the planner that a cow has no leather. Sixteen rolls make that miss one in forty million.
     */
    /** Enough bounded loot samples that a low-probability seed drop (short grass, 1/8) is seen reliably. */
    private static final int ROLLS = 64;

    private static final int PROBE_X = 0;
    private static final int PROBE_Z = 0;
    /** A datapack reload replaces the manager, so the cached index follows the key. */
    private static final Map<RecipeManager, DropIndex> CACHE = new WeakHashMap<>();

    /** Cold builds in progress; each server tick spends a bounded slice on the owning server thread. */
    private static final Map<RecipeManager, Builder> PRIMING = new WeakHashMap<>();

    /** The most recently completed index, returned while a newer recipe manager is still priming in slices. */
    private static volatile DropIndex lastComplete;

    private static final long PRIME_SLICE_NANOS = 4_000_000L;

    private static final Set<MobCategory> MOB_CATEGORIES =
            EnumSet.of(MobCategory.CREATURE, MobCategory.MONSTER, MobCategory.WATER_CREATURE);
    private static final Map<ToolNeed, String> TOOL_ITEMS = toolItems();
    private static final Map<String, ToolNeed> VANILLA_TOOLS = vanillaTools();
    private static final List<ReferenceTool> REFERENCE_TOOLS = List.of(
            new ReferenceTool(new ItemStack(Items.AIR), ToolNeed.HAND),
            new ReferenceTool(new ItemStack(Items.WOODEN_PICKAXE), new ToolNeed(ToolKind.PICKAXE, Tier.WOOD)),
            new ReferenceTool(new ItemStack(Items.STONE_PICKAXE), new ToolNeed(ToolKind.PICKAXE, Tier.STONE)),
            new ReferenceTool(new ItemStack(Items.IRON_PICKAXE), new ToolNeed(ToolKind.PICKAXE, Tier.IRON)),
            new ReferenceTool(new ItemStack(Items.DIAMOND_PICKAXE), new ToolNeed(ToolKind.PICKAXE, Tier.DIAMOND)),
            new ReferenceTool(new ItemStack(Items.WOODEN_AXE), new ToolNeed(ToolKind.AXE, Tier.WOOD)),
            new ReferenceTool(new ItemStack(Items.WOODEN_SHOVEL), new ToolNeed(ToolKind.SHOVEL, Tier.WOOD)),
            new ReferenceTool(new ItemStack(Items.WOODEN_HOE), new ToolNeed(ToolKind.HOE, Tier.WOOD)),
            new ReferenceTool(new ItemStack(Items.SHEARS), new ToolNeed(ToolKind.SHEARS, Tier.NONE)));
    private static final Map<String, String> CROPS = Map.of(
            "minecraft:wheat", "minecraft:wheat",
            "minecraft:carrots", "minecraft:carrot",
            "minecraft:potatoes", "minecraft:potato",
            "minecraft:beetroots", "minecraft:beetroot",
            "minecraft:torchflower_crop", "minecraft:torchflower",
            "minecraft:pitcher_crop", "minecraft:pitcher_plant",
            "minecraft:nether_wart", "minecraft:nether_wart");
    private final Map<String, List<Source>> byOutput;
    /** What each block can drop by being mined, keyed by block id: the products a mining step is credited for. */
    private final Map<String, List<String>> blockDrops;
    /** What each mob can drop by being killed, keyed by entity type id: the products a hunt step is credited for. */
    private final Map<String, List<String>> mobDrops;

    private DropIndex(
            Map<String, List<Source>> byOutput,
            Map<String, List<String>> blockDrops,
            Map<String, List<String>> mobDrops) {
        this.byOutput = byOutput;
        this.blockDrops = blockDrops;
        this.mobDrops = mobDrops;
    }
    /** The index for the level's current recipe manager, built once per manager on the server thread. */
    public static synchronized DropIndex of(ServerLevel level) {
        RecipeManager manager = level.recipeAccess();
        DropIndex cached = CACHE.get(manager);
        if (cached != null) {
            return cached;
        }
        Builder pending = PRIMING.get(manager);
        if (pending == null) {
            pending = new Builder(level);
            PRIMING.put(manager, pending);
        }
        if (pending.step(PRIME_SLICE_NANOS)) {
            DropIndex built = pending.finish();
            PRIMING.remove(manager);
            CACHE.put(manager, built);
            lastComplete = built;
            return built;
        }
        DropIndex previous = lastComplete;
        if (previous != null) {
            return previous;
        }
        // The very first cold index on a server has no completed fallback yet; finish it once so the first order
        // is not answered with an empty table. Every later cold rebuild returns the previous complete index while
        // the replacement primes in bounded slices on the server tick.
        DropIndex built = pending.finishFully();
        PRIMING.remove(manager);
        CACHE.put(manager, built);
        lastComplete = built;
        return built;
    }

    /**
     * Advances a cold index build within {@code budgetNanos} on the server thread. Idle startup ticks call this so
     * the first order finds a finished cache instead of paying the whole loot-table probe in one tick; a cache that
     * is already built costs nothing, and a datapack reload starts a fresh builder for its new recipe manager.
     */
    public static synchronized boolean prime(ServerLevel level, long budgetNanos) {
        RecipeManager manager = level.recipeAccess();
        if (CACHE.containsKey(manager)) return true;
        Builder builder = PRIMING.get(manager);
        if (builder == null) {
            builder = new Builder(level);
            PRIMING.put(manager, builder);
        }
        boolean done = builder.step(Math.max(0L, Math.min(budgetNanos, PRIME_SLICE_NANOS)));
        if (done) {
            DropIndex built = builder.finish();
            CACHE.put(manager, built);
            PRIMING.remove(manager);
            lastComplete = built;
        }
        return done;
    }

    /** Test hook: forget one recipe manager's cached and in-progress index so a cold build can be exercised. */
    public static synchronized void invalidateForTest(ServerLevel level) {
        RecipeManager manager = level.recipeAccess();
        CACHE.remove(manager);
        PRIMING.remove(manager);
    }

    /** True when the current data snapshot's index is complete; false while a bounded cold build is still running. */
    public static synchronized boolean isReady(ServerLevel level) {
        return CACHE.containsKey(level.recipeAccess());
    }

    /** Number of probes still pending in a cold build, or zero when ready or not started. */
    public static synchronized int pendingProbes(ServerLevel level) {
        Builder builder = PRIMING.get(level.recipeAccess());
        return builder == null ? 0 : builder.remaining();
    }

    @Override
    public List<Source> sourcesOf(String item) {
        return byOutput.getOrDefault(item, List.of());
    }

    /** Every item one mined block can add to the bag, in probe order; a block the probe skipped has none. */
    public List<String> blockDrops(String block) {
        return blockDrops.getOrDefault(block, List.of());
    }

    /** Every item one killed mob can add to the bag, in probe order; a mob the probe skipped has none. */
    public List<String> mobDrops(String mob) {
        return mobDrops.getOrDefault(mob, List.of());
    }

    /** Every block whose mining drops {@code item}, so a step for an item can name the blocks it may mine for it. */
    public List<String> blocksYielding(String item) {
        List<String> blocks = new ArrayList<>();
        blockDrops.forEach((block, items) -> {
            if (items.contains(item)) blocks.add(block);
        });
        return blocks;
    }

    @Override
    public Optional<String> toolItem(ToolNeed need) {
        String item = TOOL_ITEMS.get(need);
        if (item == null && need.tier() == Tier.NONE && need.kind() != ToolKind.HAND) {
            item = need.vanillaItem();
        }
        return Optional.ofNullable(item);
    }

    @Override
    public ToolNeed toolOf(String item) {
        ToolNeed known = VANILLA_TOOLS.get(item);
        if (known != null) {
            return known;
        }
        Identifier id = Identifier.tryParse(item);
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
            return ToolNeed.HAND;
        }
        Item value = BuiltInRegistries.ITEM.getValue(id);
        var holder = value.builtInRegistryHolder();
        if (holder.is(ItemTags.PICKAXES)) {
            return new ToolNeed(ToolKind.PICKAXE, Tier.IRON);
        }
        if (holder.is(ItemTags.AXES)) {
            return new ToolNeed(ToolKind.AXE, Tier.IRON);
        }
        if (holder.is(ItemTags.SHOVELS)) {
            return new ToolNeed(ToolKind.SHOVEL, Tier.IRON);
        }
        if (holder.is(ItemTags.HOES)) {
            return new ToolNeed(ToolKind.HOE, Tier.IRON);
        }
        if (holder.is(ItemTags.SWORDS)) {
            return new ToolNeed(ToolKind.SWORD, Tier.IRON);
        }
        return ToolNeed.HAND;
    }

    /** One bounded-probe builder over one recipe manager snapshot; every world read stays on the server thread. */
    private static final class Builder {
        private final ServerLevel level;
        private final java.util.Iterator<Block> blockIterator = BuiltInRegistries.BLOCK.iterator();
        private final java.util.Iterator<EntityType<?>> entityIterator = BuiltInRegistries.ENTITY_TYPE.iterator();
        private final Map<String, List<Source>> sources = new LinkedHashMap<>();
        private final Map<String, List<String>> blockDrops = new LinkedHashMap<>();
        private final Map<String, List<String>> mobDrops = new LinkedHashMap<>();
        private final BlockPos probe;
        private final String dimension;
        private final FakePlayer player;
        private final long started = System.nanoTime();
        private boolean blocksDone;
        private int blocks;
        private int mobs;

        Builder(ServerLevel level) {
            this.level = level;
            this.probe = new BlockPos(PROBE_X, level.getMinY(), PROBE_Z);
            this.dimension = level.dimension().identifier().toString();
            this.player = fakePlayer(level);
        }

        int remaining() {
            return (blockIterator.hasNext() ? 64 : 0) + (entityIterator.hasNext() ? 64 : 0);
        }

        /** Spends the slice probing blocks and then mobs; returns true when the whole index is ready. */
        boolean step(long budgetNanos) {
            long deadline = System.nanoTime() + Math.max(0L, budgetNanos);
            while (blockIterator.hasNext()) {
                if (System.nanoTime() >= deadline) return false;
                probeBlockRecord(blockIterator.next());
            }
            blocksDone = true;
            while (entityIterator.hasNext()) {
                if (System.nanoTime() >= deadline) return false;
                probeMobRecord(entityIterator.next());
            }
            return true;
        }

        DropIndex finishFully() {
            while (!step(Long.MAX_VALUE / 4)) {}
            return finish();
        }

        private void probeBlockRecord(Block block) {
            BlockState state = block.defaultBlockState();
            if (state.isAir() || state.liquid() || state.getDestroySpeed(level, probe) < 0) return;
            String blockId = BuiltInRegistries.BLOCK.getKey(block).toString();
            Map<String, Drop> drops = probeBlock(level, probe, state);
            if (drops.isEmpty()) return;
            List<String> items = new ArrayList<>(drops.size());
            boolean surface = isSurface(state);
            for (Map.Entry<String, Drop> entry : drops.entrySet()) {
                Drop drop = entry.getValue();
                int depthY = state.is(BlockTags.ORES)
                        ? OreDepths.depthFor(entry.getKey()).orElse(0)
                        : 0;
                boolean searchable = dev.friendai.features.knowledge.search.ResourceSearchProfile.supportsBlockSearch(
                        blockId, dimension);
                sources.computeIfAbsent(entry.getKey(), key -> new ArrayList<>())
                        .add(new Source.Mine(blockId, drop.tool, drop.perBlock, surface, depthY, searchable));
                items.add(entry.getKey());
            }
            blockDrops.put(blockId, List.copyOf(items));
            blocks++;
        }

        private void probeMobRecord(EntityType<?> type) {
            Optional<net.minecraft.resources.ResourceKey<LootTable>> tableKey = type.getDefaultLootTable();
            if (tableKey.isEmpty() || !MOB_CATEGORIES.contains(type.getCategory())) return;
            String typeId = BuiltInRegistries.ENTITY_TYPE.getKey(type).toString();
            Map<String, Double> loot = probeMob(level, type, tableKey.get(), player);
            if (loot.isEmpty()) return;
            List<String> items = new ArrayList<>(loot.size());
            for (Map.Entry<String, Double> entry : loot.entrySet()) {
                sources.computeIfAbsent(entry.getKey(), key -> new ArrayList<>())
                        .add(new Source.Hunt(typeId, entry.getValue()));
                items.add(entry.getKey());
            }
            mobDrops.put(typeId, List.copyOf(items));
            mobs++;
        }

        DropIndex finish() {
            for (Map.Entry<String, String> crop : CROPS.entrySet()) {
                sources.computeIfAbsent(crop.getValue(), key -> new ArrayList<>())
                        .add(new Source.Harvest(crop.getKey(), 1.0));
            }
            for (net.minecraft.world.item.DyeColor color : net.minecraft.world.item.DyeColor.values()) {
                sources.computeIfAbsent("minecraft:" + color.getName() + "_wool", key -> new ArrayList<>())
                        .add(new Source.Shear("minecraft:sheep", 1.0, color.getName()));
            }
            sources.computeIfAbsent("minecraft:milk_bucket", key -> new ArrayList<>())
                    .add(new Source.Milk("minecraft:cow"));
            sources.computeIfAbsent("minecraft:milk_bucket", key -> new ArrayList<>())
                    .add(new Source.Milk("minecraft:goat"));
            Map<String, List<Source>> frozen = new LinkedHashMap<>();
            sources.forEach((item, list) -> frozen.put(item, List.copyOf(list)));
            long millis = (System.nanoTime() - started) / 1_000_000L;
            LOGGER.info("Indexed drops for {} blocks and {} mobs in {} ms", blocks, mobs, millis);
            return new DropIndex(Map.copyOf(frozen), Map.copyOf(blockDrops), Map.copyOf(mobDrops));
        }
    }

    private static Map<String, Drop> probeBlock(ServerLevel level, BlockPos pos, BlockState state) {
        boolean needsCorrectTool = state.requiresCorrectToolForDrops();
        ToolNeed baseNeed = null;
        if (!needsCorrectTool) {
            baseNeed = ToolNeed.HAND;
        } else {
            for (ReferenceTool tool : REFERENCE_TOOLS) {
                if (tool.stack.isCorrectToolForDrops(state)) {
                    baseNeed = tool.need;
                    break;
                }
            }
        }
        if (baseNeed == null) {
            return Map.of();
        }
        Map<String, Integer> baseCounts = new LinkedHashMap<>();
        int baseRolls = 0;
        Map<String, Integer> shearCounts = new LinkedHashMap<>();
        int shearRolls = 0;
        for (ReferenceTool tool : REFERENCE_TOOLS) {
            if (needsCorrectTool && !tool.stack.isCorrectToolForDrops(state)) {
                continue;
            }
            boolean shears = tool.need.kind() == ToolKind.SHEARS;
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (int roll = 0; roll < ROLLS; roll++) {
                try {
                    for (ItemStack stack : Block.getDrops(state, level, pos, null, null, tool.stack)) {
                        if (!stack.isEmpty()) {
                            counts.merge(itemId(stack.getItem()), stack.getCount(), Integer::sum);
                        }
                    }
                } catch (RuntimeException e) {
                    return Map.of();
                }
            }
            if (shears) {
                counts.forEach((item, count) -> shearCounts.merge(item, count, Integer::sum));
                shearRolls += ROLLS;
            } else {
                counts.forEach((item, count) -> baseCounts.merge(item, count, Integer::sum));
                baseRolls += ROLLS;
            }
        }
        Map<String, Drop> drops = new LinkedHashMap<>();
        if (baseRolls > 0) {
            for (Map.Entry<String, Integer> entry : baseCounts.entrySet()) {
                double perBlock = entry.getValue() / (double) baseRolls;
                if (perBlock > 0) {
                    drops.put(entry.getKey(), new Drop(baseNeed, perBlock));
                }
            }
        }
        if (shearRolls > 0) {
            for (Map.Entry<String, Integer> entry : shearCounts.entrySet()) {
                if (drops.containsKey(entry.getKey())) {
                    continue;
                }
                double perBlock = entry.getValue() / (double) shearRolls;
                if (perBlock > 0) {
                    drops.put(entry.getKey(), new Drop(new ToolNeed(ToolKind.SHEARS, Tier.NONE), perBlock));
                }
            }
        }
        return drops;
    }

    private static Map<String, Double> probeMob(
            ServerLevel level,
            EntityType<?> type,
            net.minecraft.resources.ResourceKey<LootTable> tableKey,
            FakePlayer player) {
        Entity entity;
        try {
            entity = type.create(level, EntitySpawnReason.LOAD);
        } catch (RuntimeException e) {
            return Map.of();
        }
        if (entity == null) {
            return Map.of();
        }
        LootTable table;
        try {
            table = level.getServer().reloadableRegistries().getLootTable(tableKey);
        } catch (RuntimeException e) {
            return Map.of();
        }
        Vec3 origin = Vec3.atCenterOf(new BlockPos(PROBE_X, level.getMinY() + 1, PROBE_Z));
        DamageSource damage = level.damageSources().playerAttack(player);
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (int roll = 0; roll < ROLLS; roll++) {
            try {
                LootParams params = new LootParams.Builder(level)
                        .withParameter(LootContextParams.THIS_ENTITY, entity)
                        .withParameter(LootContextParams.ORIGIN, origin)
                        .withParameter(LootContextParams.DAMAGE_SOURCE, damage)
                        .withParameter(LootContextParams.ATTACKING_ENTITY, player)
                        .withParameter(LootContextParams.LAST_DAMAGE_PLAYER, player)
                        .create(LootContextParamSets.ENTITY);
                for (ItemStack stack : table.getRandomItems(params)) {
                    if (!stack.isEmpty()) {
                        counts.merge(itemId(stack.getItem()), stack.getCount(), Integer::sum);
                    }
                }
            } catch (RuntimeException e) {
                return Map.of();
            }
        }
        Map<String, Double> perKill = new LinkedHashMap<>();
        counts.forEach((item, total) -> {
            double average = total / (double) ROLLS;
            if (average > 0) {
                perKill.put(item, average);
            }
        });
        return perKill;
    }

    private static FakePlayer fakePlayer(ServerLevel level) {
        UUID uuid = UUID.nameUUIDFromBytes("friendai-drop-index".getBytes(StandardCharsets.UTF_8));
        return FakePlayer.get(level, new GameProfile(uuid, "FriendaiIndex"));
    }

    private static boolean isSurface(BlockState state) {
        if (state.is(BlockTags.LOGS)
                || state.is(BlockTags.LEAVES)
                || state.is(BlockTags.SAND)
                || state.is(BlockTags.DIRT)) {
            return true;
        }
        Block block = state.getBlock();
        String id = BuiltInRegistries.BLOCK.getKey(block).toString();
        if (dev.friendai.features.knowledge.search.ResourceFamily.isSurfaceVegetation(id)) {
            return true;
        }
        return block == Blocks.GRAVEL
                || block == Blocks.CLAY
                || block == Blocks.STONE
                || block == Blocks.COBBLESTONE
                || block == Blocks.ANDESITE
                || block == Blocks.DIORITE
                || block == Blocks.GRANITE;
    }

    private static String itemId(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).toString();
    }

    private static Map<ToolNeed, String> toolItems() {
        Map<ToolNeed, String> items = new LinkedHashMap<>();
        tool(items, ToolKind.PICKAXE, Tier.WOOD, "minecraft:wooden_pickaxe");
        tool(items, ToolKind.PICKAXE, Tier.STONE, "minecraft:stone_pickaxe");
        tool(items, ToolKind.PICKAXE, Tier.IRON, "minecraft:iron_pickaxe");
        tool(items, ToolKind.PICKAXE, Tier.DIAMOND, "minecraft:diamond_pickaxe");
        tool(items, ToolKind.PICKAXE, Tier.NETHERITE, "minecraft:netherite_pickaxe");
        tool(items, ToolKind.AXE, Tier.WOOD, "minecraft:wooden_axe");
        tool(items, ToolKind.AXE, Tier.STONE, "minecraft:stone_axe");
        tool(items, ToolKind.AXE, Tier.IRON, "minecraft:iron_axe");
        tool(items, ToolKind.AXE, Tier.DIAMOND, "minecraft:diamond_axe");
        tool(items, ToolKind.AXE, Tier.NETHERITE, "minecraft:netherite_axe");
        tool(items, ToolKind.SHOVEL, Tier.WOOD, "minecraft:wooden_shovel");
        tool(items, ToolKind.SHOVEL, Tier.STONE, "minecraft:stone_shovel");
        tool(items, ToolKind.SHOVEL, Tier.IRON, "minecraft:iron_shovel");
        tool(items, ToolKind.SHOVEL, Tier.DIAMOND, "minecraft:diamond_shovel");
        tool(items, ToolKind.SHOVEL, Tier.NETHERITE, "minecraft:netherite_shovel");
        tool(items, ToolKind.HOE, Tier.WOOD, "minecraft:wooden_hoe");
        tool(items, ToolKind.HOE, Tier.STONE, "minecraft:stone_hoe");
        tool(items, ToolKind.HOE, Tier.IRON, "minecraft:iron_hoe");
        tool(items, ToolKind.HOE, Tier.DIAMOND, "minecraft:diamond_hoe");
        tool(items, ToolKind.HOE, Tier.NETHERITE, "minecraft:netherite_hoe");
        tool(items, ToolKind.SWORD, Tier.WOOD, "minecraft:wooden_sword");
        tool(items, ToolKind.SWORD, Tier.STONE, "minecraft:stone_sword");
        tool(items, ToolKind.SWORD, Tier.IRON, "minecraft:iron_sword");
        tool(items, ToolKind.SWORD, Tier.DIAMOND, "minecraft:diamond_sword");
        tool(items, ToolKind.SWORD, Tier.NETHERITE, "minecraft:netherite_sword");
        tool(items, ToolKind.SHEARS, Tier.NONE, "minecraft:shears");
        return Map.copyOf(items);
    }

    private static void tool(Map<ToolNeed, String> items, ToolKind kind, Tier tier, String item) {
        items.put(new ToolNeed(kind, tier), item);
    }

    private static Map<String, ToolNeed> vanillaTools() {
        Map<String, ToolNeed> tools = new LinkedHashMap<>();
        TOOL_ITEMS.forEach((need, item) -> tools.put(item, need));
        return Map.copyOf(tools);
    }

    private record ReferenceTool(ItemStack stack, ToolNeed need) {}

    private record Drop(ToolNeed tool, double perBlock) {}
}
