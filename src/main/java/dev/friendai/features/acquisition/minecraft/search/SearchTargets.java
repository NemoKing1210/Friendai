package dev.friendai.features.acquisition.minecraft.search;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.knowledge.ResourceObservation;
import dev.friendai.features.knowledge.search.ResourceSearchProfile;
import dev.friendai.features.knowledge.search.StructureMarkers;
import dev.friendai.features.knowledge.search.TargetKind;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.perception.resource.ResourceCandidates;
import dev.friendai.task.TaskContext;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.world.biome.BiomeLookup;
import dev.friendai.world.block.MiningRefusal;
import dev.friendai.world.movement.Sight;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * The Minecraft half of a target search: resolves a requested target into a {@link TargetKind}, builds the facts a
 * kind decides on, and answers the cheap per-tick "is it found" question. The pure layer owns the decision; this
 * class owns the reads.
 */
public final class SearchTargets {
    /**
     * A resolved kind, or a sentence the model can act on. {@code note} carries a caveat about the resolution — a
     * partial source list, for instance — and is empty when the resolution is exhaustive.
     */
    public record Resolution(TargetKind kind, String error, String note) {
        public Resolution {
            error = error == null ? "" : error;
            note = note == null ? "" : note;
        }

        public Resolution(TargetKind kind, String error) {
            this(kind, error, "");
        }

        public boolean ok() {
            return kind != null;
        }

        static Resolution ok(TargetKind kind) {
            return new Resolution(kind, "");
        }

        static Resolution ok(TargetKind kind, String note) {
            return new Resolution(kind, "", note);
        }

        static Resolution fail(String error) {
            return new Resolution(null, error);
        }
    }

    private SearchTargets() {}
    /** Resolves {@code kind}/{@code target} in the companion's current dimension. */
    public static Resolution resolve(TaskContext context, String kind, String target) {
        CompanionEntity companion = context.companion();
        ServerLevel level = (ServerLevel) companion.level();
        String dimension = level.dimension().identifier().toString();
        String requested = target == null ? "" : target.strip();
        if (requested.isEmpty()) return Resolution.fail("the target is missing");
        return switch (kind == null ? "resource" : kind.toLowerCase(Locale.ROOT)) {
            case "resource", "block", "blocks" -> resolveBlock(level, dimension, requested);
            case "structure" -> resolveStructure(context, requested, dimension);
            case "biome" -> resolveBiome(level, requested);
            case "entity" -> resolveEntity(requested);
            case "place" -> resolvePlace(context, dimension, requested);
            default ->
                Resolution.fail("unknown target kind: " + kind + " (use resource, structure, biome, entity or place)");
        };
    }

    private static Resolution resolveBlock(ServerLevel level, String dimension, String target) {
        ResourceResolver.Resolution resolved = ResourceResolver.resolve(level, target);
        if (!resolved.executable() || resolved.blockIds().isEmpty()) return Resolution.fail(resolved.reason());
        ResourceSearchProfile profile = ResourceSearchProfile.builtin(resolved.family(), dimension);
        if (profile.strategies().isEmpty()) {
            return Resolution.fail("no search strategy for " + resolved.family() + " in " + dimension);
        }
        String note = resolved.partial() ? "the source list is partial: " + resolved.reason() : "";
        return Resolution.ok(new TargetKind.BlockFamily(resolved.family(), resolved.blockIds(), profile), note);
    }

    private static Resolution resolveStructure(TaskContext context, String target, String dimension) {
        Optional<StructureMarkers.Entry> entry = StructureMarkers.get(target);
        if (entry.isEmpty()) {
            return Resolution.fail(
                    "unknown structure: " + target + " (known: " + String.join(", ", StructureMarkers.ids()) + ")");
        }
        String id = target.contains(":") ? target : "minecraft:" + target;
        if (!dev.friendai.features.knowledge.search.StructurePolicy.eligible(id, dimension)) {
            return Resolution.fail("no " + id + " in " + dimension + "; it can be found in "
                    + String.join(", ", dev.friendai.features.knowledge.search.StructurePolicy.dimensions(id)));
        }
        String shortId = id.substring(id.indexOf(':') + 1);
        var remembered = context.placeService().book(context.companion()).find("structure " + shortId, dimension);
        if (remembered.isPresent()) {
            return Resolution.ok(new TargetKind.Place(remembered.get().name(), dimension, 64));
        }
        return Resolution.ok(
                new TargetKind.Structure(id, entry.get().markers(), entry.get().minimum(), 64));
    }

    private static Resolution resolveBiome(ServerLevel level, String target) {
        Identifier id = Identifier.tryParse(target);
        if (id == null) return Resolution.fail("biome id is invalid: " + target);
        var biomes = level.registryAccess().lookupOrThrow(Registries.BIOME);
        if (!biomes.containsKey(ResourceKey.create(Registries.BIOME, id))) {
            return Resolution.fail("unknown biome: " + target);
        }
        return Resolution.ok(new TargetKind.Biome(id.toString(), 64));
    }

    private static Resolution resolveEntity(String target) {
        Identifier id = Identifier.tryParse(target);
        if (id == null) return Resolution.fail("entity id is invalid: " + target);
        if (!BuiltInRegistries.ENTITY_TYPE.containsKey(id)) return Resolution.fail("unknown entity: " + target);
        return Resolution.ok(new TargetKind.Entity(id.toString(), 32));
    }

    private static Resolution resolvePlace(TaskContext context, String dimension, String target) {
        var owner = context.companion().ownerUuid();
        if (owner == null) return Resolution.fail("unknown place in this dimension: " + target);
        Optional<Place> place = context.placeService().book(context.companion()).find(target, dimension);
        if (place.isEmpty()) return Resolution.fail("unknown place in this dimension: " + target);
        return Resolution.ok(new TargetKind.Place(place.get().name(), dimension, 64));
    }
    /**
     * The per-tick find check. It builds only the facts the kind decides on — a remembered block is not a find
     * until it is directly seen or newly exposed by the companion's own break — and then lets the pure {@link
     * TargetKind#matches} answer.
     */
    public static boolean found(TaskContext context, TargetKind kind, int radius) {
        CompanionEntity companion = context.companion();
        ServerLevel level = (ServerLevel) companion.level();
        ResourceCandidates resources = context.resources();
        Pos position = blockPosition(companion);
        String dimension = level.dimension().identifier().toString();
        if (kind instanceof TargetKind.Structure) {
            java.util.Map<Pos, String> locations = new java.util.LinkedHashMap<>();
            for (var observation : resources.confirmedDirectSight(companion, radius)) {
                locations.put(observation.location().pos(), observation.blockId());
            }
            return kind.matches(new TargetKind.CandidateFacts(
                    position,
                    dimension,
                    "",
                    new LinkedHashSet<>(locations.values()),
                    Set.of(),
                    Set.of(),
                    Set.of(),
                    locations));
        }
        if (kind instanceof TargetKind.BlockFamily family) {
            // A family is found only through a direct sighting the planner can turn into a usable source (or a
            // concrete remembered visit); an excavation-only sighting or a refused block never ends the search,
            // so a successful Explore cannot leave the next plan with no Mine or Visit step and explore again.
            for (ResourceObservation observation : resources.confirmedDirectSight(companion, radius)) {
                if (!family.blockIds().contains(observation.blockId())) continue;
                var at = observation.location().pos();
                if (MiningRefusal.check(context, new BlockPos(at.x(), at.y(), at.z()), true, true) != null) continue;
                return true;
            }
            return false;
        }
        TargetKind.CandidateFacts facts = switch (kind) {
            case TargetKind.BlockFamily ignored ->
                new TargetKind.CandidateFacts(
                        position,
                        dimension,
                        "",
                        new LinkedHashSet<>(resources
                                .confirmedRecentBlockIds(companion, radius)
                                .values()),
                        Set.of(),
                        Set.of(),
                        Set.of());
            case TargetKind.Biome ignored ->
                new TargetKind.CandidateFacts(
                        position, dimension, biomeAt(level, position), Set.of(), Set.of(), Set.of(), Set.of());
            case TargetKind.Entity entity ->
                new TargetKind.CandidateFacts(
                        position,
                        dimension,
                        "",
                        Set.of(),
                        Set.of(),
                        entitySighted(context, entity, radius)
                                ? Set.of(entity.id())
                                : visibleEntityIds(level, companion, entity.radius()),
                        Set.of());
            case TargetKind.Place ignored ->
                new TargetKind.CandidateFacts(
                        position, dimension, "", Set.of(), Set.of(), Set.of(), placeNamesAt(context, position));
            case TargetKind.Structure ignored -> throw new IllegalStateException("handled above");
        };
        return kind.matches(facts);
    }

    private static boolean entitySighted(TaskContext context, TargetKind.Entity target, int radius) {
        CompanionEntity companion = context.companion();
        ServerLevel level = context.level();
        var observer = context.observations().observer(companion);
        int reach = Math.min(radius, observer.sightRadius());
        long tick = level.getServer().overworld().getGameTime();
        for (var sighting : observer.recentEntitySightings(tick)) {
            if (!target.id().equals(sighting.entityId())
                    || companion.blockPosition().distSqr(sighting.position()) > reach * reach) continue;
            // A mobile target can leave its last known position. Confirm the sighting without tracking it to a
            // new position through cover or treating a dead or unloaded mob as a successful search.
            if (level.getEntity(sighting.entity()) instanceof LivingEntity entity
                    && entity.isAlive()
                    && !entity.isInvisible()
                    && entity.getBoundingBox().getCenter().distanceToSqr(Vec3.atCenterOf(sighting.position())) <= 4.0)
                return true;
        }
        return false;
    }

    public static String biomeAt(ServerLevel level, Pos pos) {
        return BiomeLookup.idAt(level, new BlockPos(pos.x(), pos.y(), pos.z()));
    }

    public static boolean landAt(ServerLevel level, Pos pos) {
        BlockPos feetPos = new BlockPos(pos.x(), pos.y(), pos.z());
        BlockState below = level.getBlockState(feetPos.below());
        BlockState feet = level.getBlockState(feetPos);
        BlockState head = level.getBlockState(feetPos.above());
        if (!below.isSolid()
                || !feet.getCollisionShape(level, feetPos).isEmpty()
                || !head.getCollisionShape(level, feetPos.above()).isEmpty()) return false;
        return !liquid(feet) && !liquid(head) && !liquid(below) && !hazard(feet);
    }

    public static boolean inWorld(ServerLevel level, Pos pos) {
        if (pos.y() <= level.getMinY() || pos.y() >= level.getMaxY()) return false;
        return level.getWorldBorder().isWithinBounds(new BlockPos(pos.x(), pos.y(), pos.z()));
    }

    /** True when the position is inside an owner-known place; the hint may not steer into one. */
    public static boolean protectedAt(TaskContext context, Pos pos) {
        return PlaceGuard.insideAnyPlace(context, new BlockPos(pos.x(), pos.y(), pos.z()));
    }

    private static Set<String> placeNamesAt(TaskContext context, Pos position) {
        CompanionEntity companion = context.companion();
        String dimension = companion.level().dimension().identifier().toString();
        Set<String> names = new LinkedHashSet<>();
        var owner = companion.ownerUuid();
        if (owner == null) return names;
        for (Place place : context.placeService().book(companion).all()) {
            if (place.dimension().equals(dimension) && within(place, position)) names.add(place.name());
        }
        return names;
    }

    private static boolean within(Place place, Pos position) {
        return place.contains(position);
    }

    private static Set<String> visibleEntityIds(ServerLevel level, CompanionEntity companion, int radius) {
        Pos at = blockPosition(companion);
        AABB box =
                new AABB(at.x() - radius, at.y() - 8, at.z() - radius, at.x() + radius, at.y() + 16, at.z() + radius);
        Set<String> ids = new LinkedHashSet<>();
        List<LivingEntity> entities =
                level.getEntitiesOfClass(LivingEntity.class, box, entity -> entity != companion && entity.isAlive());
        for (LivingEntity entity : entities) {
            if (Sight.canSee(level, companion, entity.blockPosition())) {
                ids.add(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
            }
        }
        return ids;
    }

    private static boolean liquid(BlockState state) {
        return state.getFluidState().getType() == Fluids.WATER
                || state.getFluidState().getType() == Fluids.LAVA;
    }

    private static boolean hazard(BlockState state) {
        return state.getFluidState().getType() == Fluids.LAVA || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE);
    }

    private static Pos blockPosition(Entity entity) {
        BlockPos pos = entity.blockPosition();
        return new Pos(pos.getX(), pos.getY(), pos.getZ());
    }
}
