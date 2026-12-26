package dev.friendai.server.agent;

import dev.friendai.agent.autonomy.AutonomyBounds;
import dev.friendai.agent.autonomy.AutonomyFacts;
import dev.friendai.agent.autonomy.FarmRef;
import dev.friendai.agent.autonomy.MaintenanceFacts;
import dev.friendai.agent.autonomy.PlaceRef;
import dev.friendai.agent.autonomy.SelfFacts;
import dev.friendai.agent.autonomy.SpendingFloors;
import dev.friendai.agent.autonomy.StockKind;
import dev.friendai.agent.autonomy.TradeRef;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.acquisition.ToolKind;
import dev.friendai.features.acquisition.minecraft.search.DropIndex;
import dev.friendai.features.construction.minecraft.task.LightAreaTask;
import dev.friendai.features.cooking.minecraft.FuelPolicy;
import dev.friendai.features.crafting.Station;
import dev.friendai.features.crafting.minecraft.Stations;
import dev.friendai.features.farming.minecraft.Crops;
import dev.friendai.features.places.PlaceQuery;
import dev.friendai.features.places.minecraft.PlaceService;
import dev.friendai.foundation.item.Tier;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.foundation.places.PlaceProtection;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.task.interact.ContainerAccess;
import dev.friendai.world.block.BlockMatcher;
import dev.friendai.world.block.BlockSearch;
import dev.friendai.world.equipment.Equipment;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.Container;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;

/** Reads {@link AutonomyFacts} from the world on the server thread, at most once per {@link #CACHE_MILLIS}. */
final class AutonomyFactsBuilder {
    static final long CACHE_MILLIS = 5_000;
    private static final int MAX_CONTAINERS = 16;
    private static final EquipmentSlot[] ARMOR = {
        EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };

    private record Cached(UUID owner, AutonomyFacts facts, long at) {}

    /** Keyed by the body, never by the owner: a sibling must never read another body's inventory and health. */
    private final Map<UUID, Cached> cache = new HashMap<>();
    /** Per-tick shared site observations for siblings; inventories and body conditions stay body-local. */
    private final Map<String, Object> siteCache = new HashMap<>();

    private long siteCacheTick = Long.MIN_VALUE;
    private int siteCacheLevel = 0;

    private record CacheKey(String kind, String dimension, int x, int y, int z, int radius, String detail) {}

    AutonomyFacts build(CompanionEntity companion, UUID owner, long nowMillis, PlaceService placeService) {
        UUID body = companion.getUUID();
        Cached cached = cache.get(body);
        if (cached != null && cached.owner().equals(owner) && nowMillis - cached.at() < CACHE_MILLIS) {
            return cached.facts();
        }
        AutonomyFacts facts = read(companion, nowMillis, placeService);
        cache.put(body, new Cached(owner, facts, nowMillis));
        return facts;
    }

    /** Forget this owner's cached facts, so the next decision sees a change made right now. */
    void invalidate(UUID owner) {
        cache.entrySet().removeIf(entry -> entry.getValue().owner().equals(owner));
        siteCache.clear();
        siteCacheTick = Long.MIN_VALUE;
    }

    private AutonomyFacts read(CompanionEntity companion, long nowMillis, PlaceService placeService) {
        ServerLevel level = (ServerLevel) companion.level();
        var bag = companion.inventory();
        DropIndex tools = DropIndex.of(level);
        Map<StockKind, Integer> stock = new EnumMap<>(StockKind.class);
        Map<ToolKind, Tier> best = new EnumMap<>(ToolKind.class);
        int free = 0;
        int food = 0;
        boolean shield = !companion.getOffhandItem().isEmpty()
                && companion.getOffhandItem().is(Items.SHIELD);
        boolean bucket = false;
        boolean table = false;
        boolean furnace = false;
        boolean fuel = false;
        boolean flintAndSteel = false;
        int obsidian = 0;
        int oakPlanks = 0;
        int planks = 0;
        String plankBlock = "minecraft:oak_planks";
        int bestPlanks = 0;
        String seedItem = "minecraft:wheat_seeds";
        int cobblestone = 0;
        int dirt = 0;
        double wear = 1.0;
        boolean carriesWheatSeeds = false;
        List<ItemStack> stacks = new ArrayList<>();
        stacks.add(companion.getMainHandItem());
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack stack = bag.getItem(i);
            if (stack.isEmpty()) {
                free++;
            } else {
                stacks.add(stack);
                if (dev.friendai.world.food.Food.isSafe(companion, stack, false)) {
                    food += stack.get(DataComponents.FOOD).nutrition() * stack.getCount();
                }
            }
        }
        for (ItemStack stack : stacks) {
            if (stack.isEmpty()) {
                continue;
            }
            var tool =
                    tools.toolOf(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
            best.merge(tool.kind(), tool.tier(), (a, b) -> b.ordinal() > a.ordinal() ? b : a);
            stockOf(stack).ifPresent(kind -> stock.merge(kind, stack.getCount(), Integer::sum));
            shield |= stack.is(Items.SHIELD);
            bucket |= stack.is(Items.BUCKET) || stack.is(Items.WATER_BUCKET);
            table |= stack.is(Items.CRAFTING_TABLE);
            furnace |= stack.is(Items.FURNACE);
            fuel |= FuelPolicy.isFuel(stack);
            flintAndSteel |= stack.is(Items.FLINT_AND_STEEL);
            if (stack.is(Items.OBSIDIAN)) {
                obsidian += stack.getCount();
            }
            if (stack.is(Items.OAK_PLANKS)) oakPlanks += stack.getCount();
            if (stack.is(ItemTags.PLANKS)) {
                planks += stack.getCount();
                if (stack.getCount() > bestPlanks) {
                    bestPlanks = stack.getCount();
                    plankBlock = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                }
            }
            // The seed a farm pass is asked to sow must be one the companion actually carries: a beetroot-only bag
            // must not look ready for a wheat farm.
            if (stack.is(Items.BEETROOT_SEEDS) && !carriesWheatSeeds) seedItem = "minecraft:beetroot_seeds";
            if (stack.is(Items.WHEAT_SEEDS)) {
                carriesWheatSeeds = true;
                seedItem = "minecraft:wheat_seeds";
            }
            if (stack.is(Items.COBBLESTONE)) cobblestone += stack.getCount();
            if (stack.is(Items.DIRT)) dirt += stack.getCount();
            wear = Math.min(wear, wear(stack));
        }
        var configuredFloors = SpendingFloors.of(companion.serverSettings().autonomy());
        if (!configuredFloors.isEmpty()) {
            for (Map.Entry<String, Integer> floor : configuredFloors.entrySet()) {
                var id = net.minecraft.resources.Identifier.tryParse(floor.getKey());
                if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) continue;
                var kind = stockOf(new ItemStack(BuiltInRegistries.ITEM.getValue(id)));
                if (kind.isEmpty()) continue;
                int left = Math.max(0, stock.getOrDefault(kind.get(), 0) - floor.getValue());
                if (left == 0) stock.remove(kind.get());
                else stock.put(kind.get(), left);
            }
        }
        table |= !Stations.nearbyAll(companion, Station.CRAFTING_TABLE, 1).isEmpty();
        furnace |= !Stations.nearbyAll(companion, Station.FURNACE, 1).isEmpty();
        List<ItemStack> wornArmor = new ArrayList<>(ARMOR.length);
        for (EquipmentSlot slot : ARMOR) {
            ItemStack worn = companion.getItemBySlot(slot);
            if (!worn.isEmpty()) {
                wear = Math.min(wear, wear(worn));
                wornArmor.add(worn);
            }
        }
        Equipment.ArmorSummary armor = Equipment.wornArmor(wornArmor);

        var owner = companion.owner();
        double ownerDistance = owner.map(p -> (double) p.distanceTo(companion)).orElse(Double.MAX_VALUE);
        List<PlaceQuery.Result> homes = places(placeService, companion, PlaceKind.HOUSE);
        List<PlaceQuery.Result> storages = places(placeService, companion, PlaceKind.STORAGE);
        List<PlaceQuery.Result> farms = places(placeService, companion, PlaceKind.FARM);
        List<PlaceQuery.Result> trades = places(placeService, companion, PlaceKind.TRADE);
        boolean portalKnown = !places(placeService, companion, PlaceKind.PORTAL).isEmpty();
        Optional<PlaceQuery.Result> homeHere =
                homes.stream().filter(PlaceQuery.Result::sameDimension).findFirst();
        long gameTime = level.getGameTime();
        List<FarmRef> farmRefs = farms.stream()
                .map(r -> new FarmRef(
                        r.place().id(),
                        r.place().name(),
                        r.place().label(),
                        r.distance(),
                        r.sameDimension(),
                        (gameTime
                                        - Math.max(
                                                r.place().lastVisitTick(),
                                                r.place().createdTick()))
                                * 50L))
                .toList();
        List<TradeRef> tradeRefs = trades.stream()
                .map(r -> new TradeRef(
                        r.place().id(),
                        r.place().name(),
                        r.distance(),
                        r.sameDimension(),
                        (gameTime
                                        - Math.max(
                                                r.place().lastVisitTick(),
                                                r.place().createdTick()))
                                * 50L))
                .toList();
        BlockPos feet = companion.blockPosition();
        boolean unlit = level.getBrightness(LightLayer.BLOCK, feet) < LightAreaTask.DARK_BELOW;
        boolean unlitInterior = false;
        if (unlit && stock.getOrDefault(StockKind.TORCHES, 0) > 0 && level.getBrightness(LightLayer.SKY, feet) == 0) {
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                if (LightAreaTask.isDarkTorchSite(level, feet.relative(direction))) {
                    unlitInterior = true;
                    break;
                }
            }
        }
        SelfFacts self = new SelfFacts(
                companion.hunger().food(),
                companion.experience().level(),
                wear,
                homeHere.map(r -> hasBlock(level, r.place(), "#minecraft:beds")).orElse(false),
                homeHere.map(r -> hasBlock(level, r.place(), "minecraft:enchanting_table"))
                        .orElse(false),
                homeHere.map(r -> hasBlock(level, r.place(), "#minecraft:anvil"))
                        .orElse(false),
                flintAndSteel,
                obsidian,
                unlit && level.canSeeSky(feet),
                unlitInterior,
                oakPlanks,
                cobblestone,
                dirt,
                planks,
                plankBlock,
                bestPlanks,
                seedItem);
        Optional<Place> unloadAt = storages.stream()
                .filter(PlaceQuery.Result::sameDimension)
                .findFirst()
                .or(() ->
                        homes.stream().filter(PlaceQuery.Result::sameDimension).findFirst())
                .map(PlaceQuery.Result::place);
        int storageFree = unloadAt.map(place -> freeSlots(level, place)).orElse(0);
        int ready = homes.stream()
                .filter(PlaceQuery.Result::sameDimension)
                .findFirst()
                .map(r -> readyFurnaces(level, r.place()))
                .orElse(0);
        MaintenanceFacts maintenance = maintenance(companion, level, homeHere.orElse(null), placeService);
        String homeBuildBlocker = homeBuildBlocker(companion, level, homeHere, placeService);

        return new AutonomyFacts(
                free,
                food,
                Math.round(companion.getHealth()),
                Math.round(companion.getMaxHealth()),
                stock,
                best.getOrDefault(ToolKind.PICKAXE, Tier.NONE),
                best.getOrDefault(ToolKind.AXE, Tier.NONE),
                best.getOrDefault(ToolKind.SWORD, Tier.NONE),
                armor.tier(),
                armor.pieces(),
                shield,
                bucket,
                table,
                furnace,
                level.isDarkOutside(),
                companion.getTarget() != null,
                owner.isPresent(),
                ownerDistance,
                homeHere.map(AutonomyFactsBuilder::ref),
                storages.stream().map(AutonomyFactsBuilder::ref).toList(),
                farmRefs,
                storageFree,
                ready,
                fuel,
                self,
                tradeRefs,
                portalKnown,
                nowMillis,
                maintenance,
                homeBuildBlocker);
    }

    /**
     * Why free time may not place blocks at home: the home anchor is inside a protected place and that place is not
     * an owner-approved build place. Owner orders are unaffected; resolving the place here keeps both the free-time
     * agenda and the development milestone from asking the planner for an impossible placement.
     */
    private static String homeBuildBlocker(
            CompanionEntity companion,
            ServerLevel level,
            Optional<PlaceQuery.Result> homeHere,
            PlaceService placeService) {
        if (homeHere.isEmpty()) return "";
        var settings = companion.serverSettings().autonomy();
        if (!settings.protectPlaces()) return "";
        Place home = homeHere.get().place();
        List<Place> places = placeService.book(companion).all();
        String dimension = level.dimension().identifier().toString();
        Pos anchor = new Pos(home.anchor().x(), home.anchor().y(), home.anchor().z());
        Place blocker = PlaceProtection.blocker(places, dimension, anchor, "place_block", true)
                .orElse(null);
        if (blocker == null) return "";
        if (AutonomyBounds.approvedPlace(AutonomyBounds.Policy.from(settings), blocker, "place_block")) return "";
        return "home is inside the protected place \"" + blocker.name() + "\"; autonomous placement there is refused";
    }

    /** Known dark spots inside the home estate; unloaded or unapproved areas stay uninspected and unrefined. */
    private MaintenanceFacts maintenance(
            CompanionEntity companion, ServerLevel level, PlaceQuery.Result home, PlaceService placeService) {
        if (home == null || !home.sameDimension()) return MaintenanceFacts.NONE;
        Place place = home.place();
        BlockPos anchor = anchor(place);
        return cached(
                level,
                new CacheKey(
                        "maintenance",
                        dimension(level),
                        anchor.getX(),
                        anchor.getY(),
                        anchor.getZ(),
                        Math.min(6, place.radius()),
                        String.valueOf(companion.serverSettings().autonomy()) + "|" + companionKey(companion)),
                () -> maintenanceNow(companion, level, place, placeService));
    }

    /** Stable identity of the body whose carried seeds, fuel and storage access the maintenance facts include. */
    private static String companionKey(CompanionEntity companion) {
        var id = companion.companionId().orElse(null);
        return id != null ? id.toString() : companion.getUUID().toString();
    }

    private static MaintenanceFacts maintenanceNow(
            CompanionEntity companion, ServerLevel level, Place place, PlaceService placeService) {
        var policy = AutonomyBounds.Policy.from(companion.serverSettings().autonomy());
        if (!policy.buildPlaces().isEmpty() && !named(policy.buildPlaces(), place)) {
            return new MaintenanceFacts(java.util.List.of(), true, false);
        }
        int radius = Math.min(6, place.radius());
        java.util.List<Place> all = placeService.book(companion).all();
        String dimension = level.dimension().identifier().toString();
        java.util.List<MaintenanceFacts.Site> sites = new java.util.ArrayList<>();
        java.util.List<MaintenanceFacts.Site> farmSites = new java.util.ArrayList<>();
        java.util.List<MaintenanceFacts.Site> storageSites = new java.util.ArrayList<>();
        java.util.List<MaintenanceFacts.Site> fuelSites = new java.util.ArrayList<>();
        java.util.List<Place> approved = new java.util.ArrayList<>();
        for (Place candidate : all) {
            if (!dimension.equals(candidate.dimension())) continue;
            BlockPos candidateAnchor = anchor(candidate);
            if (!level.hasChunkAt(candidateAnchor)) continue;
            if (!policy.buildPlaces().isEmpty() && !named(policy.buildPlaces(), candidate)) continue;
            approved.add(candidate);
        }
        observeStorage(companion, level, approved, storageSites);
        observeFarms(companion, level, approved, farmSites);
        observeFuel(companion, level, approved, fuelSites);
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dy = 0; dy <= Math.min(4, place.above()); dy++) {
                    BlockPos at = new BlockPos(
                            place.anchor().x() + dx,
                            place.anchor().y() + dy,
                            place.anchor().z() + dz);
                    if (!level.hasChunkAt(at)) {
                        return new MaintenanceFacts(java.util.List.of(), true, false);
                    }
                }
            }
        }
        for (int dx = -radius; dx <= radius && sites.size() < 4; dx++) {
            for (int dz = -radius; dz <= radius && sites.size() < 4; dz++) {
                for (int dy = 0; dy <= Math.min(4, place.above()) && sites.size() < 4; dy++) {
                    BlockPos at = new BlockPos(
                            place.anchor().x() + dx,
                            place.anchor().y() + dy,
                            place.anchor().z() + dz);
                    if (level.getBrightness(LightLayer.BLOCK, at) >= LightAreaTask.DARK_BELOW) continue;
                    if (level.getBrightness(LightLayer.SKY, at) > 0 && !level.isDarkOutside()) continue;
                    if (!level.getBlockState(at).getCollisionShape(level, at).isEmpty()) continue;
                    BlockPos below = at.below();
                    if (level.getBlockState(below)
                            .getCollisionShape(level, below)
                            .isEmpty()) continue;
                    Place protectedBy = PlaceProtection.blocker(
                                    all,
                                    dimension,
                                    new dev.friendai.foundation.spatial.Pos(at.getX(), at.getY(), at.getZ()),
                                    "place_block",
                                    true)
                            .orElse(null);
                    if (protectedBy != null && !named(policy.buildPlaces(), protectedBy)) continue;
                    sites.add(new MaintenanceFacts.Site(
                            MaintenanceFacts.Kind.LIGHT,
                            at.getX(),
                            at.getY(),
                            at.getZ(),
                            "dark spot at " + place.name()));
                }
            }
        }
        return new MaintenanceFacts(sites, farmSites, storageSites, fuelSites, true, true);
    }

    /** Full containers with an approved loaded alternative container that still has room. */
    private static void observeStorage(
            CompanionEntity companion,
            ServerLevel level,
            java.util.List<Place> approved,
            java.util.List<MaintenanceFacts.Site> out) {
        record Spot(Place place, BlockPos pos, Container container, int free, ItemStack sample) {}
        java.util.List<Spot> spots = new java.util.ArrayList<>();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (Place place : approved) {
            for (BlockPos pos : containersIn(level, place)) {
                if (!seen.add(pos.asLong())) continue;
                if (!companion.hands().mayReadStorage(pos)) continue;
                Optional<Container> container = ContainerAccess.at(level, pos);
                if (container.isEmpty()) continue;
                int free = 0;
                ItemStack sample = ItemStack.EMPTY;
                for (int slot = 0; slot < container.get().getContainerSize(); slot++) {
                    ItemStack stack = container.get().getItem(slot);
                    if (stack.isEmpty()) free++;
                    else if (sample.isEmpty()) sample = stack.copy();
                }
                spots.add(new Spot(place, pos.immutable(), container.get(), free, sample));
            }
        }
        for (Spot source : spots) {
            if (out.size() >= 4) return;
            if (source.free() > 0 || source.sample().isEmpty()) continue;
            Spot target = null;
            int accepted = 0;
            for (Spot spot : spots) {
                if (spot == source || spot.free() <= 0) continue;
                if (!companion.hands().mayReadStorage(spot.pos())) continue;
                int capacity = acceptedCount(spot.container(), source.sample());
                if (capacity <= 0) continue;
                target = spot;
                accepted = capacity;
                break;
            }
            if (target == null) continue;
            String item =
                    BuiltInRegistries.ITEM.getKey(source.sample().getItem()).toString();
            int move = Math.min(source.sample().getCount(), accepted);
            out.add(new MaintenanceFacts.Site(
                    MaintenanceFacts.Kind.STORAGE,
                    source.pos().getX(),
                    source.pos().getY(),
                    source.pos().getZ(),
                    "full storage at " + source.place().name() + "; move " + item + " to "
                            + target.place().name(),
                    item,
                    move,
                    target.pos().getX(),
                    target.pos().getY(),
                    target.pos().getZ(),
                    target.place().name()));
        }
    }

    /** How many of this exact stack a container will accept under vanilla slot rules, without mutating it. */
    private static int acceptedCount(Container container, ItemStack sample) {
        if (container == null || sample.isEmpty()) return 0;
        int maxStack = Math.min(container.getMaxStackSize(), sample.getMaxStackSize());
        int accepted = 0;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            if (!container.canPlaceItem(slot, sample)) continue;
            ItemStack existing = container.getItem(slot);
            if (existing.isEmpty()) {
                accepted += maxStack;
            } else if (ItemStack.isSameItemSameComponents(existing, sample) && existing.getCount() < maxStack) {
                accepted += maxStack - existing.getCount();
            }
        }
        return accepted;
    }

    /** Approved loaded farms with a known crop and more open tilled cells than carried matching seeds. */
    private static void observeFarms(
            CompanionEntity companion,
            ServerLevel level,
            java.util.List<Place> approved,
            java.util.List<MaintenanceFacts.Site> out) {
        for (Place place : approved) {
            if (out.size() >= 4 || place.kind() == null || place.kind() != PlaceKind.FARM) continue;
            BlockPos anchor = anchor(place);
            int r = Math.min(6, place.radius());
            int minY = anchor.getY() - Math.max(0, place.below());
            int maxY = anchor.getY() + Math.min(4, place.above());
            int empty = 0;
            Item seed = null;
            for (int x = anchor.getX() - r; x <= anchor.getX() + r; x++) {
                for (int z = anchor.getZ() - r; z <= anchor.getZ() + r; z++) {
                    if (!level.hasChunkAt(new BlockPos(x, minY, z))) continue;
                    for (int y = minY; y <= maxY; y++) {
                        BlockPos at = new BlockPos(x, y, z);
                        var state = level.getBlockState(at);
                        if (seed == null && Crops.isCrop(state)) {
                            seed = Crops.seedFor(state).orElse(null);
                        }
                        if (state.is(Blocks.FARMLAND)
                                && level.getBlockState(at.above()).isAir()) empty++;
                    }
                }
            }
            if (seed == null || empty <= 0) continue;
            String seedId = BuiltInRegistries.ITEM.getKey(seed).toString();
            int deficit = empty - carriedItem(companion, seedId);
            if (deficit <= 0) continue;
            out.add(new MaintenanceFacts.Site(
                    MaintenanceFacts.Kind.FARM,
                    anchor.getX(),
                    anchor.getY(),
                    anchor.getZ(),
                    "farm " + place.name() + " needs " + deficit + " " + seedId,
                    seedId,
                    deficit,
                    0,
                    0,
                    0,
                    place.name()));
        }
    }

    /** Loaded furnaces that have input waiting and little or no fuel, using a carried fuel when known. */
    private static void observeFuel(
            CompanionEntity companion,
            ServerLevel level,
            java.util.List<Place> approved,
            java.util.List<MaintenanceFacts.Site> out) {
        java.util.Set<Long> seen = new java.util.HashSet<>();
        String carriedFuel = carriedFuel(companion);
        for (Place place : approved) {
            if (out.size() >= 4) return;
            BlockPos anchor = anchor(place);
            int r = Math.min(6, place.radius());
            for (int cx = (anchor.getX() - r) >> 4; cx <= (anchor.getX() + r) >> 4 && out.size() < 4; cx++) {
                for (int cz = (anchor.getZ() - r) >> 4; cz <= (anchor.getZ() + r) >> 4 && out.size() < 4; cz++) {
                    BlockPos sample = new BlockPos(cx << 4, anchor.getY(), cz << 4);
                    if (!level.hasChunkAt(sample)) continue;
                    for (BlockEntity entity :
                            level.getChunkAt(sample).getBlockEntities().values()) {
                        if (!(entity instanceof AbstractFurnaceBlockEntity furnace)) continue;
                        BlockPos at = furnace.getBlockPos();
                        if (!place.contains(new Pos(at.getX(), at.getY(), at.getZ()))) continue;
                        if (!seen.add(at.asLong())) continue;
                        if (furnace.getItem(0).isEmpty()) continue;
                        ItemStack fuelSlot = furnace.getItem(1);
                        if (!fuelSlot.isEmpty() && fuelSlot.getCount() > 1) continue;
                        String fuel = carriedFuel.isBlank() ? "minecraft:coal" : carriedFuel;
                        out.add(new MaintenanceFacts.Site(
                                MaintenanceFacts.Kind.FUEL,
                                at.getX(),
                                at.getY(),
                                at.getZ(),
                                "working furnace at " + place.name() + " is low on fuel",
                                fuel,
                                1,
                                0,
                                0,
                                0,
                                place.name()));
                        if (out.size() >= 4) return;
                    }
                }
            }
        }
    }

    private static int carriedItem(CompanionEntity companion, String itemId) {
        int count = 0;
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty()
                    && itemId.equals(
                            BuiltInRegistries.ITEM.getKey(stack.getItem()).toString())) {
                count += stack.getCount();
            }
        }
        for (ItemStack stack : List.of(companion.getMainHandItem(), companion.getOffhandItem())) {
            if (!stack.isEmpty()
                    && itemId.equals(
                            BuiltInRegistries.ITEM.getKey(stack.getItem()).toString())) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private static String carriedFuel(CompanionEntity companion) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && FuelPolicy.isFuel(stack)) {
                return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            }
        }
        for (ItemStack stack : List.of(companion.getMainHandItem(), companion.getOffhandItem())) {
            if (!stack.isEmpty() && FuelPolicy.isFuel(stack)) {
                return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            }
        }
        return "";
    }

    private static boolean named(java.util.List<String> approved, Place place) {
        if (place == null) return false;
        String name = place.name().strip().toLowerCase(java.util.Locale.ROOT);
        if (approved.contains(name)) return true;
        for (String alias : place.aliases()) {
            if (alias != null && approved.contains(alias.strip().toLowerCase(java.util.Locale.ROOT))) return true;
        }
        return false;
    }

    /** Remaining durability of one stack, 1 for anything that cannot wear out. */
    private static double wear(ItemStack stack) {
        if (!stack.isDamageableItem() || stack.getMaxDamage() <= 0) {
            return 1.0;
        }
        return (stack.getMaxDamage() - stack.getDamageValue()) / (double) stack.getMaxDamage();
    }

    /** Whether a place contains a block matching the id or #tag, within a small radius of its anchor. */
    private boolean hasBlock(ServerLevel level, Place place, String idOrTag) {
        Optional<BlockMatcher> matcher = BlockMatcher.parse(idOrTag);
        if (matcher.isEmpty()) {
            return false;
        }
        BlockPos anchor = anchor(place);
        int radius = Math.min(place.radius(), 12);
        return cached(
                level,
                new CacheKey("block", dimension(level), anchor.getX(), anchor.getY(), anchor.getZ(), radius, idOrTag),
                () -> !BlockSearch.nearestN(level, anchor, radius, matcher.get(), Set.of(), 1)
                        .isEmpty());
    }

    private String dimension(ServerLevel level) {
        return level.dimension().identifier().toString();
    }

    private void syncSiteCache(ServerLevel level) {
        long tick = level.getGameTime();
        int identity = System.identityHashCode(level);
        if (siteCacheTick != tick || siteCacheLevel != identity) {
            siteCache.clear();
            siteCacheTick = tick;
            siteCacheLevel = identity;
        }
    }

    @SuppressWarnings("unchecked")
    private <T> T cached(ServerLevel level, CacheKey key, java.util.function.Supplier<T> load) {
        syncSiteCache(level);
        Object hit = siteCache.get(key.kind() + "|" + key.dimension() + "|" + key.x() + "|" + key.y() + "|" + key.z()
                + "|" + key.radius() + "|" + key.detail());
        if (hit != null) return (T) hit;
        T value = load.get();
        if (siteCache.size() < 512) {
            siteCache.put(
                    key.kind() + "|" + key.dimension() + "|" + key.x() + "|" + key.y() + "|" + key.z() + "|"
                            + key.radius() + "|" + key.detail(),
                    value);
        }
        return value;
    }

    private static Optional<StockKind> stockOf(ItemStack stack) {
        if (stack.is(ItemTags.LOGS)) return Optional.of(StockKind.LOGS);
        if (stack.is(ItemTags.PLANKS)) return Optional.of(StockKind.PLANKS);
        if (stack.is(Items.COBBLESTONE) || stack.is(Items.COBBLED_DEEPSLATE)) return Optional.of(StockKind.COBBLE);
        if (stack.is(ItemTags.COALS)) return Optional.of(StockKind.COAL);
        if (stack.is(Items.RAW_IRON) || stack.is(Items.RAW_GOLD) || stack.is(Items.RAW_COPPER)) {
            return Optional.of(StockKind.RAW_ORE);
        }
        if (stack.is(Items.IRON_INGOT)) return Optional.of(StockKind.IRON_INGOT);
        if (stack.is(Items.DIAMOND)) return Optional.of(StockKind.DIAMOND);
        if (stack.is(Items.TORCH)) return Optional.of(StockKind.TORCHES);
        if (stack.is(Items.WHEAT_SEEDS) || stack.is(Items.BEETROOT_SEEDS)) return Optional.of(StockKind.SEEDS);
        if (stack.is(Items.BONE_MEAL)) return Optional.of(StockKind.BONEMEAL);
        return Optional.empty();
    }

    private static List<PlaceQuery.Result> places(
            PlaceService placeService, CompanionEntity companion, PlaceKind kind) {
        return placeService.find(
                companion,
                new PlaceQuery.Request(Optional.empty(), Set.of(kind), Optional.empty(), PlaceQuery.LIMIT_MAX, true));
    }

    private static PlaceRef ref(PlaceQuery.Result r) {
        return new PlaceRef(r.place().id(), r.place().name(), r.distance(), r.sameDimension());
    }

    /** Empty slots in the storage containers inside the place's box, in loaded chunks. */
    private int freeSlots(ServerLevel level, Place place) {
        BlockPos anchor = anchor(place);
        return cached(
                level,
                new CacheKey("free", dimension(level), anchor.getX(), anchor.getY(), anchor.getZ(), place.radius(), ""),
                () -> freeSlotsNow(level, place));
    }

    private static int freeSlotsNow(ServerLevel level, Place place) {
        int free = 0;
        for (BlockPos pos : containersIn(level, place)) {
            Optional<Container> container = ContainerAccess.at(level, pos);
            if (container.isEmpty()) {
                continue;
            }
            for (int i = 0; i < container.get().getContainerSize(); i++) {
                if (container.get().getItem(i).isEmpty()) {
                    free++;
                }
            }
        }
        return free;
    }

    static List<BlockPos> containersIn(ServerLevel level, Place place) {
        BlockPos anchor = anchor(place);
        int r = place.radius();
        return ContainerAccess.all(level, anchor, r * 2).stream()
                .filter(pos -> place.contains(new Pos(pos.getX(), pos.getY(), pos.getZ())))
                .limit(MAX_CONTAINERS)
                .toList();
    }

    /** Furnaces inside the place's box whose result slot holds something. */
    private int readyFurnaces(ServerLevel level, Place place) {
        BlockPos anchor = anchor(place);
        return cached(
                level,
                new CacheKey(
                        "furnaces", dimension(level), anchor.getX(), anchor.getY(), anchor.getZ(), place.radius(), ""),
                () -> readyFurnacesNow(level, place));
    }

    private static int readyFurnacesNow(ServerLevel level, Place place) {
        BlockPos anchor = anchor(place);
        int r = place.radius();
        int ready = 0;
        for (int cx = (anchor.getX() - r) >> 4; cx <= (anchor.getX() + r) >> 4; cx++) {
            for (int cz = (anchor.getZ() - r) >> 4; cz <= (anchor.getZ() + r) >> 4; cz++) {
                BlockPos sample = new BlockPos(cx << 4, anchor.getY(), cz << 4);
                if (!level.hasChunkAt(sample)) {
                    continue;
                }
                for (BlockEntity entity :
                        level.getChunkAt(sample).getBlockEntities().values()) {
                    BlockPos at = entity.getBlockPos();
                    if (entity instanceof AbstractFurnaceBlockEntity furnace
                            && place.contains(new Pos(at.getX(), at.getY(), at.getZ()))
                            && !furnace.getItem(2).isEmpty()) {
                        ready++;
                    }
                }
            }
        }
        return ready;
    }

    static BlockPos anchor(Place place) {
        return new BlockPos(
                place.anchor().x(), place.anchor().y(), place.anchor().z());
    }
}
