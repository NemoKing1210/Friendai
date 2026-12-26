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

    /** Owner-wide places, crew size and crew food, independent of which sibling asked for the facts. */
    record CrewFacts(BaseAgenda.Facilities facilities, int crewSize) {}

    static CrewFacts probeCrew(MinecraftServer server, PlaceService placeService, CompanionEntity companion) {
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
                    facilities.craftingStations(),
                    facilities.hasCraftingTable(),
                    facilities.hasFurnace(),
                    facilities.storageUsable(),
                    facilities.farmUsable(),
                    facilities.mineReachable());
        }
        return new CrewFacts(facilities, crewSize);
    }

    static DevelopmentPlan.Facts build(
            MinecraftServer server,
            PlaceService placeService,
            CompanionEntity companion,
            AutonomyFacts f,
            AutonomySettings settings,
            dev.friendai.agent.autonomy.FreeTimePriority priority) {
        return build(probeCrew(server, placeService, companion), f, settings, priority);
    }

    static DevelopmentPlan.Facts build(
            CrewFacts crewFacts,
            AutonomyFacts f,
            AutonomySettings settings,
            dev.friendai.agent.autonomy.FreeTimePriority priority) {
        BaseAgenda.Facilities facilities = crewFacts.facilities();
        ProgressionLadder.Stage stage = ProgressionLadder.current(f);
        return new DevelopmentPlan.Facts(
                facilities,
                crewFacts.crewSize(),
                stage.name(),
                ProgressionLadder.missingGearItemIds(f),
                settings.allowBuilding(),
                (facilities != null && facilities.hasCraftingTable()) || f.craftingTable(),
                (facilities != null && facilities.hasFurnace()) || f.furnace(),
                f.nowMillis(),
                priority,
                f.homeBuildBlocker());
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
        boolean storageUsable = false;
        boolean farmUsable = false;
        boolean mineReachable = false;
        for (Place place : places) {
            boolean relevant = place.kind() == PlaceKind.HOUSE
                    || place.kind() == PlaceKind.STORAGE
                    || place.kind() == PlaceKind.FARM
                    || place.kind() == PlaceKind.MINE;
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
                if (hasRoofedShelter(level, anchor, r, place.above())) sheltered = true;
            } else if (place.kind() == PlaceKind.STORAGE) {
                int slots = liveStorageSlots(level, anchor, r, place.above());
                if (slots > 0) {
                    storageSlots += slots;
                    storageUsable = true;
                }
            } else if (place.kind() == PlaceKind.FARM) {
                if (hasFarmCycle(level, anchor, r, place.above())) farmUsable = true;
            } else if (place.kind() == PlaceKind.MINE) {
                if (hasMineReturnRoute(level, anchor, r, place.above())) mineReachable = true;
            }
        }
        int beds = 0;
        int lights = 0;
        int stations = 0;
        boolean hasCraftingTable = false;
        boolean hasFurnace = false;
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
                        boolean station = state.is(Blocks.CRAFTING_TABLE)
                                || state.is(Blocks.FURNACE)
                                || state.is(Blocks.SMOKER)
                                || state.is(Blocks.BLAST_FURNACE)
                                || state.is(Blocks.STONECUTTER);
                        if (station && hasUsableStance(level, at)) {
                            stations++;
                            if (state.is(Blocks.CRAFTING_TABLE)) hasCraftingTable = true;
                            else hasFurnace = true;
                        }
                    }
                }
            }
            beds = countBedGroups(level, bedBlocks);
        }
        return new BaseAgenda.Facilities(
                sheltered,
                beds,
                Math.max(1, crew.size()),
                0,
                lights,
                storageSlots,
                stations,
                hasCraftingTable,
                hasFurnace,
                storageUsable,
                farmUsable,
                mineReachable);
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

    /**
     * A real roofed shelter: a standable interior cell with headroom, a solid floor under it and a solid roof over
     * it inside the remembered area. One lone solid block or an open floor no longer counts as a house.
     */
    private static boolean hasRoofedShelter(ServerLevel level, BlockPos anchor, int radius, int above) {
        int top = Math.max(2, Math.min(8, above));
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dy = 0; dy + 2 <= top; dy++) {
                    BlockPos floor = anchor.offset(dx, dy - 1, dz);
                    BlockPos feet = anchor.offset(dx, dy, dz);
                    BlockPos head = anchor.offset(dx, dy + 1, dz);
                    if (!solid(level, floor)) continue;
                    if (!passable(level, feet) || !passable(level, head)) continue;
                    boolean roofed = false;
                    for (int up = dy + 2; up <= top; up++) {
                        if (solid(level, anchor.offset(dx, up, dz))) {
                            roofed = true;
                            break;
                        }
                    }
                    if (roofed) return true;
                }
            }
        }
        return false;
    }

    private static boolean solid(ServerLevel level, BlockPos at) {
        var state = level.getBlockState(at);
        return !state.isAir() && !state.getCollisionShape(level, at).isEmpty();
    }

    private static boolean passable(ServerLevel level, BlockPos at) {
        return level.getBlockState(at).getCollisionShape(level, at).isEmpty();
    }

    private static boolean hasUsableStance(ServerLevel level, BlockPos station) {
        for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos side = station.relative(direction);
            if (passable(level, side) && passable(level, side.above()) && solid(level, side.below())) {
                return true;
            }
        }
        return false;
    }

    /** A farm cycle needs tilled soil, water nearby and a planted crop in the remembered farm area. */
    private static boolean hasFarmCycle(ServerLevel level, BlockPos anchor, int radius, int above) {
        int top = Math.max(0, Math.min(8, above));
        boolean farmland = false;
        boolean water = false;
        boolean crop = false;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dy = -1; dy <= top; dy++) {
                    BlockPos at = anchor.offset(dx, dy, dz);
                    var state = level.getBlockState(at);
                    if (state.is(Blocks.FARMLAND)) farmland = true;
                    if (state.is(Blocks.WATER)) water = true;
                    if (state.is(BlockTags.CROPS)) crop = true;
                }
            }
        }
        return farmland && water && crop;
    }

    /** A mine needs a standable entrance cell with a clear horizontal way out back to the base level. */
    private static boolean hasMineReturnRoute(ServerLevel level, BlockPos anchor, int radius, int above) {
        if (!passable(level, anchor) || !passable(level, anchor.above()) || !solid(level, anchor.below())) {
            return false;
        }
        for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos out = anchor.relative(direction);
            if (passable(level, out) && passable(level, out.above()) && solid(level, out.below())) {
                return true;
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
                    // A container whose top is covered cannot be opened in normal play, so it is not usable storage.
                    if (!passable(level, at.above())) continue;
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
