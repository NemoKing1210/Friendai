package dev.friendai.server.agent;

import dev.friendai.agent.autonomy.AutonomyFacts;
import dev.friendai.agent.autonomy.AutonomySettings;
import dev.friendai.agent.autonomy.BaseAgenda;
import dev.friendai.agent.autonomy.DevelopmentPlan;
import dev.friendai.agent.autonomy.ProgressionLadder;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.features.places.minecraft.PlaceService;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceKind;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/**
 * Reads the bounded base facilities, crew food stock and progression gear facts used by {@link DevelopmentPlan}. It
 * mirrors the shared base agenda probe (house, beds, light and stations near the remembered base, storage places) and
 * runs on the server thread; no block or entity is changed.
 */
public final class DevelopmentFactsBuilder {
    private static final int BASE_RADIUS = 6;

    private DevelopmentFactsBuilder() {}

    static DevelopmentPlan.Facts build(
            MinecraftServer server,
            PlaceService placeService,
            CompanionEntity companion,
            AutonomyFacts f,
            AutonomySettings settings,
            dev.friendai.agent.autonomy.FreeTimePriority priority) {
        UUID owner = companion.ownerUuid();
        List<CompanionEntity> crew = owner == null
                ? List.of(companion)
                : CompanionManager.get(server).loadedForOwner(owner);
        int crewSize = Math.max(1, crew.size());
        BaseAgenda.Facilities facilities = probeFacilities(placeService, crew, owner);
        int food = 0;
        for (CompanionEntity body : crew) {
            for (int slot = 0; slot < body.inventory().getContainerSize(); slot++) {
                ItemStack stack = body.inventory().getItem(slot);
                if (stack == null || stack.isEmpty()) continue;
                if (stack.is(Items.BREAD)
                        || stack.is(Items.COOKED_BEEF)
                        || stack.is(Items.COOKED_PORKCHOP)
                        || stack.is(Items.COOKED_CHICKEN)
                        || stack.is(Items.COOKED_MUTTON)
                        || stack.is(Items.BAKED_POTATO)
                        || stack.is(Items.CARROT)
                        || stack.is(Items.APPLE)) {
                    food += stack.getCount();
                }
            }
        }
        if (facilities != null) {
            facilities = new BaseAgenda.Facilities(
                    facilities.sheltered(),
                    facilities.beds(),
                    crewSize,
                    food,
                    facilities.lightSources(),
                    facilities.storageSlots(),
                    facilities.craftingStations());
        }
        ProgressionLadder.Stage stage = ProgressionLadder.current(f);
        return new DevelopmentPlan.Facts(
                facilities,
                crewSize,
                stage.name(),
                ProgressionLadder.missingGearItemIds(f),
                settings.allowBuilding(),
                (facilities != null && facilities.craftingStations() > 0) || f.craftingTable(),
                (facilities != null && facilities.craftingStations() > 0) || f.furnace(),
                f.nowMillis(),
                priority);
    }

    /**
     * Live shared base probe: verifies remembered facilities only from loaded chunks and counts each bed once. Returns
     * null (explicit unknown) when a relevant site is unloaded, so callers neither assume absence nor build a duplicate.
     */
    public static BaseAgenda.Facilities probeFacilities(
            PlaceService placeService, List<CompanionEntity> crew, UUID owner) {
        if (crew == null || crew.isEmpty()) return null;
        CompanionEntity companion = crew.getFirst();
        if (!(companion.level() instanceof ServerLevel level)) return null;
        String currentDimension = level.dimension().identifier().toString();
        List<Place> places = placeService.book(companion).all();
        boolean sheltered = false;
        BlockPos base = null;
        int storageSlots = 0;
        for (Place place : places) {
            boolean relevant = place.kind() == PlaceKind.HOUSE || place.kind() == PlaceKind.STORAGE;
            if (!relevant) continue;
            if (!place.dimension().equals(currentDimension)) {
                // A facility remembered in another dimension cannot be verified from here without loading it.
                return null;
            }
            BlockPos anchor = new BlockPos(
                    place.anchor().x(), place.anchor().y(), place.anchor().z());
            int r = Math.max(1, Math.min(8, place.radius()));
            if (!areaLoaded(level, anchor, r, place.above())) return null;
            if (place.kind() == PlaceKind.HOUSE) {
                if (base == null) base = anchor;
                if (hasLiveStructure(level, anchor, r, place.above())) sheltered = true;
            } else {
                storageSlots += liveStorageSlots(level, anchor, r, place.above());
            }
        }
        int beds = 0;
        int lights = 0;
        int stations = 0;
        if (base != null) {
            if (!areaLoaded(level, base, BASE_RADIUS, 4)) return null;
            java.util.Set<BlockPos> bedBlocks = new java.util.HashSet<>();
            for (int dx = -BASE_RADIUS; dx <= BASE_RADIUS; dx++) {
                for (int dz = -BASE_RADIUS; dz <= BASE_RADIUS; dz++) {
                    for (int dy = -2; dy <= 4; dy++) {
                        BlockPos at = base.offset(dx, dy, dz);
                        var state = level.getBlockState(at);
                        if (state.is(BlockTags.BEDS)) bedBlocks.add(at.immutable());
                        if (state.getLightEmission() > 0) lights++;
                        if (state.is(Blocks.CRAFTING_TABLE)
                                || state.is(Blocks.FURNACE)
                                || state.is(Blocks.SMOKER)
                                || state.is(Blocks.BLAST_FURNACE)
                                || state.is(Blocks.STONECUTTER)) stations++;
                    }
                }
            }
            beds = countBedGroups(level, bedBlocks);
        }
        return new BaseAgenda.Facilities(sheltered, beds, Math.max(1, crew.size()), 0, lights, storageSlots, stations);
    }

    private static boolean areaLoaded(ServerLevel level, BlockPos center, int radius, int above) {
        int top = Math.max(0, Math.min(8, above));
        for (int dx = -radius; dx <= radius; dx += Math.max(1, radius)) {
            for (int dz = -radius; dz <= radius; dz += Math.max(1, radius)) {
                for (int dy = -2; dy <= top; dy += Math.max(1, Math.min(2, top + 2))) {
                    if (!level.hasChunkAt(center.offset(dx, dy, dz))) return false;
                }
            }
        }
        return level.hasChunkAt(center);
    }

    private static boolean hasLiveStructure(ServerLevel level, BlockPos anchor, int radius, int above) {
        int top = Math.max(0, Math.min(8, above));
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dy = 0; dy <= top; dy++) {
                    BlockPos at = anchor.offset(dx, dy, dz);
                    var state = level.getBlockState(at);
                    if (!state.isAir() && !state.getCollisionShape(level, at).isEmpty()) return true;
                }
            }
        }
        return false;
    }

    private static int liveStorageSlots(ServerLevel level, BlockPos anchor, int radius, int above) {
        int top = Math.max(0, Math.min(8, above));
        int slots = 0;
        for (int dx = -radius; dx <= radius && slots < 512; dx++) {
            for (int dz = -radius; dz <= radius && slots < 512; dz++) {
                for (int dy = 0; dy <= top && slots < 512; dy++) {
                    BlockPos at = anchor.offset(dx, dy, dz);
                    if (level.getBlockEntity(at) instanceof net.minecraft.world.Container container) {
                        slots = Math.min(512, slots + container.getContainerSize());
                    }
                }
            }
        }
        return slots;
    }

    private static int countBedGroups(ServerLevel level, java.util.Set<BlockPos> bedBlocks) {
        int groups = 0;
        java.util.Set<BlockPos> seen = new java.util.HashSet<>();
        for (BlockPos start : bedBlocks) {
            if (!seen.add(start)) continue;
            groups++;
            java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
            queue.add(start);
            while (!queue.isEmpty()) {
                BlockPos at = queue.remove();
                for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.values()) {
                    if (direction.getAxis() == net.minecraft.core.Direction.Axis.Y) continue;
                    BlockPos next = at.relative(direction);
                    if (bedBlocks.contains(next) && seen.add(next)) queue.add(next);
                }
            }
        }
        return groups;
    }
}
