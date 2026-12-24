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
final class DevelopmentFactsBuilder {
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
        var places = placeService.book(companion).all();
        boolean sheltered = false;
        BlockPos base = null;
        int storagePlaces = 0;
        for (Place place : places) {
            if (place.kind() == PlaceKind.STORAGE) storagePlaces++;
            if (place.kind() == PlaceKind.HOUSE) {
                sheltered = true;
                if (base == null
                        && place.dimension()
                                .equals(companion
                                        .level()
                                        .dimension()
                                        .identifier()
                                        .toString())) {
                    base = new BlockPos(
                            place.anchor().x(),
                            place.anchor().y(),
                            place.anchor().z());
                }
            }
        }
        int beds = 0;
        int lights = 0;
        int stations = 0;
        boolean tableSeen = false;
        boolean furnaceSeen = false;
        if (base != null && companion.level() instanceof ServerLevel level) {
            for (int dx = -BASE_RADIUS; dx <= BASE_RADIUS; dx++) {
                for (int dz = -BASE_RADIUS; dz <= BASE_RADIUS; dz++) {
                    for (int dy = -2; dy <= 4; dy++) {
                        BlockPos at = base.offset(dx, dy, dz);
                        if (!level.hasChunkAt(at)) continue;
                        var state = level.getBlockState(at);
                        if (state.is(BlockTags.BEDS)) beds++;
                        if (state.getLightEmission() > 0) lights++;
                        if (state.is(Blocks.CRAFTING_TABLE)
                                || state.is(Blocks.FURNACE)
                                || state.is(Blocks.SMOKER)
                                || state.is(Blocks.BLAST_FURNACE)
                                || state.is(Blocks.STONECUTTER)) {
                            stations++;
                            if (state.is(Blocks.CRAFTING_TABLE)) tableSeen = true;
                            if (state.is(Blocks.FURNACE) || state.is(Blocks.SMOKER) || state.is(Blocks.BLAST_FURNACE)) {
                                furnaceSeen = true;
                            }
                        }
                    }
                }
            }
        }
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
        var facilities =
                new BaseAgenda.Facilities(sheltered, beds, crewSize, food, lights, storagePlaces * 27, stations);
        ProgressionLadder.Stage stage = ProgressionLadder.current(f);
        return new DevelopmentPlan.Facts(
                facilities,
                crewSize,
                stage.name(),
                ProgressionLadder.missingGearItemIds(f),
                settings.allowBuilding(),
                tableSeen || f.craftingTable(),
                furnaceSeen || f.furnace(),
                f.nowMillis(),
                priority);
    }
}
