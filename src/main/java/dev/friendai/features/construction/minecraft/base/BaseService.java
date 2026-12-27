package dev.friendai.features.construction.minecraft.base;

import com.google.gson.JsonObject;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.construction.base.BaseBlueprints;
import dev.friendai.features.construction.base.BasePlan;
import dev.friendai.features.construction.base.BasePlanner;
import dev.friendai.features.construction.base.BaseStages;
import dev.friendai.features.construction.blueprint.BlockSpec;
import dev.friendai.features.construction.blueprint.Blueprint;
import dev.friendai.features.construction.blueprint.ParseResult;
import dev.friendai.features.construction.minecraft.build.BlueprintResolver;
import dev.friendai.features.construction.minecraft.task.BaseBuildTask;
import dev.friendai.features.construction.minecraft.task.BuildTask;
import dev.friendai.features.places.PlaceRegistry;
import dev.friendai.features.places.minecraft.PlaceService;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.foundation.places.PlaceProtection;
import dev.friendai.foundation.places.PlaceSource;
import dev.friendai.foundation.spatial.Pos;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.Heightmap;

/** Server-thread base planning: samples terrain, stores the plan in the owner's place book and builds its stages. */
public final class BaseService {
    private final PlaceService places;
    private final BuildTask.ObtainFactory obtainFactory;

    public BaseService(PlaceService places, BuildTask.ObtainFactory obtainFactory) {
        this.places = java.util.Objects.requireNonNull(places, "places");
        this.obtainFactory = java.util.Objects.requireNonNull(obtainFactory, "obtainFactory");
    }

    public record Planned(BasePlan plan, List<BasePlanner.Option> options) {}

    public BasePlan plan(CompanionEntity companion, JsonObject args) {
        return planWithOptions(companion, args).plan();
    }

    public Planned planWithOptions(CompanionEntity companion, JsonObject args) {
        ServerLevel level = (ServerLevel) companion.level();
        String dimension = level.dimension().identifier().toString();
        String name = text(args, "name");
        if (name.isBlank()) name = "base";
        int radius = args.has("radius") && args.get("radius").isJsonPrimitive()
                ? Math.clamp(args.get("radius").getAsInt(), 4, 64)
                : 16;
        BlockPos anchorBlock = anchor(companion, args);
        int anchorY = args.has("y") && args.get("y").isJsonPrimitive()
                ? args.get("y").getAsInt()
                : highestSurface(level, anchorBlock.getX(), anchorBlock.getZ(), radius) + 1;
        Pos anchor = new Pos(anchorBlock.getX(), anchorY, anchorBlock.getZ());
        PlaceRegistry book = places.book(companion);
        List<BasePlan.Facility> existing = new ArrayList<>();
        book.base(name, dimension).ifPresent(base -> existing.addAll(base.facilities()));
        Set<String> reusedNames = new HashSet<>();
        for (Place place : book.all()) {
            if (!place.dimension().equals(dimension)) continue;
            if (!reusable(place)) continue;
            if (Math.abs(place.anchor().x() - anchor.x()) > radius
                    || Math.abs(place.anchor().z() - anchor.z()) > radius) continue;
            BasePlan.FacilityKind kind = kindOf(place.kind());
            if (kind == null) continue;
            int size = Math.max(3, Math.min(9, place.radius() * 2 + 1));
            existing.add(new BasePlan.Facility(
                    place.name(),
                    kind,
                    place.anchor(),
                    size,
                    size,
                    Math.max(4, place.above()),
                    "south",
                    BasePlan.Stage.VERIFIED,
                    kind == BasePlan.FacilityKind.HOME ? "house" : kind.name().toLowerCase(Locale.ROOT),
                    "reused existing place"));
            reusedNames.add(place.name().toLowerCase(Locale.ROOT));
        }
        BasePlanner.Request request = new BasePlanner.Request(
                name,
                dimension,
                anchor,
                radius,
                args.has("below") && args.get("below").isJsonPrimitive()
                        ? Math.max(0, args.get("below").getAsInt())
                        : 2,
                args.has("above") && args.get("above").isJsonPrimitive()
                        ? Math.max(0, args.get("above").getAsInt())
                        : 8,
                text(args, "wood"),
                text(args, "roof"),
                text(args, "trim"),
                !args.has("farm") || args.get("farm").getAsBoolean(),
                !args.has("mine") || args.get("mine").getAsBoolean(),
                !args.has("roads") || args.get("roads").getAsBoolean(),
                existing);
        List<BasePlanner.Option> options =
                BasePlanner.planOptions(request, terrain(companion, level, book, dimension, reusedNames));
        if (options.isEmpty()) throw new IllegalArgumentException("no viable base layout");
        int variant = args.has("variant") && args.get("variant").isJsonPrimitive()
                ? args.get("variant").getAsInt()
                : 0;
        if (variant < 0 || variant >= options.size()) {
            throw new IllegalArgumentException(
                    "base layout variant " + variant + " is not available; " + options.size() + " option(s) exist");
        }
        BasePlan stored =
                book.rememberBase(options.get(variant).plan(), companion.level().getGameTime());
        return new Planned(stored, options);
    }

    /** Recomputes the viable layouts for a saved base so the owner can compare and switch variants in world. */
    public List<BasePlanner.Option> optionsFor(CompanionEntity companion, BasePlan base) {
        if (base == null) return List.of();
        ServerLevel level = (ServerLevel) companion.level();
        String dimension = level.dimension().identifier().toString();
        PlaceRegistry book = places.book(companion);
        List<BasePlan.Facility> fixed = base.facilities().stream()
                .filter(facility -> facility.stage() != BasePlan.Stage.PLANNED)
                .toList();
        Set<String> reusedNames = new HashSet<>();
        for (BasePlan.Facility facility : fixed) reusedNames.add(facility.name().toLowerCase(Locale.ROOT));
        BasePlanner.Request request = new BasePlanner.Request(
                base.name(),
                base.dimension(),
                base.anchor(),
                base.radius(),
                base.below(),
                base.above(),
                base.wood(),
                base.roof(),
                base.trim(),
                base.facility(BasePlan.FacilityKind.FARM).isPresent(),
                base.facility(BasePlan.FacilityKind.MINE).isPresent(),
                !base.corridors().isEmpty(),
                fixed);
        List<BasePlanner.Option> options =
                BasePlanner.planOptions(request, terrain(companion, level, book, dimension, reusedNames));
        if (options.isEmpty()) return List.of(new BasePlanner.Option(base, 0, 0, "current layout"));
        return options;
    }

    /** Rechecks terrain, protection and access for one proposed base before an approved preview starts work. */
    public List<String> validate(CompanionEntity companion, BasePlan plan) {
        if (plan == null) return List.of("a base plan is required");
        ServerLevel level = (ServerLevel) companion.level();
        String dimension = level.dimension().identifier().toString();
        PlaceRegistry book = places.book(companion);
        Set<String> reusedNames = new HashSet<>();
        for (BasePlan.Facility facility : plan.facilities()) {
            if (facility.stage() != BasePlan.Stage.PLANNED) {
                reusedNames.add(facility.name().toLowerCase(Locale.ROOT));
            }
        }
        return BasePlanner.validate(plan, terrain(companion, level, book, dimension, reusedNames));
    }

    /** Replaces the saved base with the owner-confirmed variant, keeping its identity and advancing the revision. */
    public BasePlan saveVariant(CompanionEntity companion, BasePlan selected) {
        return places.book(companion).rememberBase(selected, companion.level().getGameTime());
    }

    /** One line per viable layout with walking, terrain work, materials and the priority it serves. */
    public String optionsText(List<BasePlanner.Option> options) {
        if (options == null || options.isEmpty()) return "no viable layout";
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < options.size(); i++) {
            BasePlanner.Option option = options.get(i);
            Map<String, Integer> materials = BaseStages.materials(option.plan(), BlueprintResolver.knownState());
            text.append("\noption ")
                    .append(i)
                    .append(": ")
                    .append(option.priority())
                    .append(", walk ")
                    .append(option.walkingDistance())
                    .append(", terrain work ")
                    .append(option.terrainWork())
                    .append(", materials ")
                    .append(materials.size())
                    .append(" kinds");
        }
        return text.toString();
    }

    public Optional<BasePlan> find(CompanionEntity companion, JsonObject args) {
        PlaceRegistry book = places.book(companion);
        String dimension = companion.level().dimension().identifier().toString();
        String name = text(args, "name");
        if (!name.isBlank()) return book.base(name, dimension);
        return book.bases().stream()
                .filter(b -> b.dimension().equals(dimension))
                .findFirst();
    }

    public String summary(BasePlan plan) {
        StringBuilder text = new StringBuilder();
        text.append("Base ")
                .append(plan.name())
                .append(" at ")
                .append(plan.anchor().x())
                .append(' ')
                .append(plan.anchor().y())
                .append(' ')
                .append(plan.anchor().z())
                .append(" radius ")
                .append(plan.radius())
                .append(" style ")
                .append(plan.wood())
                .append('/')
                .append(plan.roof())
                .append('/')
                .append(plan.trim());
        for (BasePlan.Facility facility : plan.facilities()) {
            text.append("\n- ")
                    .append(facility.kind().name().toLowerCase(Locale.ROOT))
                    .append(' ')
                    .append(facility.name())
                    .append(" at ")
                    .append(facility.anchor().x())
                    .append(' ')
                    .append(facility.anchor().y())
                    .append(' ')
                    .append(facility.anchor().z())
                    .append(" (")
                    .append(facility.stage().name().toLowerCase(Locale.ROOT))
                    .append(")");
        }
        for (BasePlan.Corridor corridor : plan.corridors()) {
            text.append("\n- road ")
                    .append(corridor.name())
                    .append(" from ")
                    .append(corridor.from().x())
                    .append(' ')
                    .append(corridor.from().z())
                    .append(" to ")
                    .append(corridor.to().x())
                    .append(' ')
                    .append(corridor.to().z())
                    .append(" (")
                    .append(corridor.stage().name().toLowerCase(Locale.ROOT))
                    .append(")");
        }
        Map<String, Integer> materials = BaseStages.materials(plan, BlueprintResolver.knownState());
        if (!materials.isEmpty()) {
            text.append("\nmaterials:");
            materials.forEach(
                    (item, count) -> text.append(' ').append(item).append('=').append(count));
        }
        text.append("\nnext stage: ").append(BaseStages.nextStage(plan));
        return text.toString();
    }

    public BaseBuildTask build(CompanionEntity companion, JsonObject args) {
        BasePlan plan = find(companion, args).orElseThrow(() -> new IllegalArgumentException("no base plan found"));
        int stage = args.has("stage") && args.get("stage").isJsonPrimitive()
                ? args.get("stage").getAsInt()
                : BaseStages.nextStage(plan);
        if (stage <= 0) throw new IllegalArgumentException("the base plan is already complete");
        List<BuildTask> delegates = new ArrayList<>();
        for (BasePlan.Facility facility : plan.facilities()) {
            if (BaseStages.stageOf(facility) != stage) continue;
            ParseResult parsed = BaseBlueprints.blueprint(plan, facility, BlueprintResolver.knownState());
            if (parsed.blueprint().isEmpty()) {
                throw new IllegalArgumentException(String.join("; ", parsed.errors()));
            }
            delegates.add(BuildTask.fresh(
                    parsed.blueprint().get(),
                    new BlockPos(
                            facility.anchor().x(),
                            facility.anchor().y(),
                            facility.anchor().z()),
                    Rotation.NONE,
                    true,
                    false,
                    obtainFactory,
                    Set.of(),
                    null));
        }
        for (BasePlan.Corridor corridor : plan.corridors()) {
            if (BaseStages.stageOf(corridor) != stage) continue;
            Blueprint road = roadBlueprint(corridor);
            if (road.blocks().isEmpty()) continue;
            int minX = corridor.cells().stream()
                    .mapToInt(Pos::x)
                    .min()
                    .orElse(corridor.from().x());
            int minY = corridor.cells().stream()
                    .mapToInt(Pos::y)
                    .min()
                    .orElse(corridor.from().y());
            int minZ = corridor.cells().stream()
                    .mapToInt(Pos::z)
                    .min()
                    .orElse(corridor.from().z());
            delegates.add(BuildTask.fresh(
                    road, new BlockPos(minX, minY, minZ), Rotation.NONE, true, false, obtainFactory, Set.of(), null));
        }
        if (delegates.isEmpty()) throw new IllegalArgumentException("stage " + stage + " has no work to build");
        PlaceRegistry book = places.book(companion);
        Runnable onComplete = () -> {
            BasePlan current = book.base(plan.id()).orElse(plan);
            book.rememberBase(
                    current.withStage(stage, BasePlan.Stage.VERIFIED),
                    companion.level().getGameTime());
        };
        return new BaseBuildTask(delegates, onComplete, "build base " + plan.name() + " stage " + stage);
    }

    private static Blueprint roadBlueprint(BasePlan.Corridor corridor) {
        List<Pos> cells = corridor.cells();
        if (cells.isEmpty()) return new Blueprint(corridor.name(), 1, 1, 1, List.of());
        int minX = cells.stream().mapToInt(Pos::x).min().orElse(0);
        int minY = cells.stream().mapToInt(Pos::y).min().orElse(0);
        int minZ = cells.stream().mapToInt(Pos::z).min().orElse(0);
        int maxX = cells.stream().mapToInt(Pos::x).max().orElse(minX);
        int maxY = cells.stream().mapToInt(Pos::y).max().orElse(minY);
        int maxZ = cells.stream().mapToInt(Pos::z).max().orElse(minZ);
        List<BlockSpec> blocks = new ArrayList<>();
        for (Pos cell : cells) {
            blocks.add(new BlockSpec(cell.x() - minX, cell.y() - minY, cell.z() - minZ, "minecraft:stone_bricks"));
        }
        return new Blueprint(corridor.name(), maxX - minX + 1, maxY - minY + 1, maxZ - minZ + 1, blocks);
    }

    private static BasePlanner.Terrain terrain(
            CompanionEntity companion,
            ServerLevel level,
            PlaceRegistry book,
            String dimension,
            Set<String> reusedNames) {
        List<Place> allPlaces = book.all();
        return new BasePlanner.Terrain() {
            @Override
            public boolean loaded(Pos pos) {
                return level.hasChunkAt(new BlockPos(pos.x(), pos.y(), pos.z()));
            }

            @Override
            public int surfaceY(int x, int z) {
                return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            }

            @Override
            public boolean water(Pos pos) {
                return !level.getFluidState(new BlockPos(pos.x(), pos.y(), pos.z()))
                        .isEmpty();
            }

            @Override
            public boolean protectedAt(Pos pos) {
                Optional<Place> blocker = PlaceProtection.blocker(allPlaces, dimension, pos, "build_structure", true);
                return blocker.isPresent()
                        && !reusedNames.contains(blocker.get().name().toLowerCase(Locale.ROOT));
            }

            @Override
            public boolean occupied(Pos pos) {
                return !level.getBlockState(new BlockPos(pos.x(), pos.y(), pos.z()))
                        .isAir();
            }
        };
    }

    private static boolean reusable(Place place) {
        return place.source() == PlaceSource.BUILD
                || place.source() == PlaceSource.STRUCTURE
                || place.source() == PlaceSource.FARM
                || place.source() == PlaceSource.MINE;
    }

    private static BasePlan.FacilityKind kindOf(PlaceKind kind) {
        return switch (kind) {
            case HOUSE -> BasePlan.FacilityKind.HOME;
            case FARM -> BasePlan.FacilityKind.FARM;
            case MINE -> BasePlan.FacilityKind.MINE;
            case STORAGE -> BasePlan.FacilityKind.STORAGE;
            case LANDMARK -> BasePlan.FacilityKind.WORKSHOP;
            default -> null;
        };
    }

    private static int highestSurface(ServerLevel level, int x, int z, int radius) {
        int max = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        int step = Math.max(1, radius / 2);
        for (int dx = -radius; dx <= radius; dx += step) {
            for (int dz = -radius; dz <= radius; dz += step) {
                max = Math.max(max, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x + dx, z + dz));
            }
        }
        return max;
    }

    private static BlockPos anchor(CompanionEntity companion, JsonObject args) {
        if (args.has("x") && args.has("y") && args.has("z")) {
            return new BlockPos(
                    args.get("x").getAsInt(),
                    args.get("y").getAsInt(),
                    args.get("z").getAsInt());
        }
        BlockPos at = companion.blockPosition();
        return new BlockPos(at.getX(), at.getY(), at.getZ());
    }

    private static String text(JsonObject args, String name) {
        return args.has(name) && args.get(name).isJsonPrimitive()
                ? args.get(name).getAsString().strip()
                : "";
    }
}
