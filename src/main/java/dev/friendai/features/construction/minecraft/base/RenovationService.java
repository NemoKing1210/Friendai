package dev.friendai.features.construction.minecraft.base;

import com.google.gson.JsonObject;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.construction.base.BasePlan;
import dev.friendai.features.construction.base.RenovationPlan;
import dev.friendai.features.places.PlaceRegistry;
import dev.friendai.features.places.minecraft.PlaceService;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.task.interact.ContainerAccess;
import dev.friendai.task.interact.RenovationTask;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;

/**
 * Server-thread renovation planning: compares an occupied base facility with a proposed expanded footprint, finds
 * every container that must leave, assigns it to eligible replacement storage inside the new space, and returns an
 * approved task that moves the contents before any source block is removed.
 */
public final class RenovationService {
    private final PlaceService places;

    public RenovationService(PlaceService places) {
        this.places = java.util.Objects.requireNonNull(places, "places");
    }

    public record Prepared(RenovationPlan plan, BasePlan base, BasePlan updated, List<BlockPos> sources) {}

    public Prepared prepare(CompanionEntity companion, JsonObject args) {
        ServerLevel level = (ServerLevel) companion.level();
        String dimension = level.dimension().identifier().toString();
        PlaceRegistry book = places.book(companion);
        String name = text(args, "name");
        BasePlan base = (name.isBlank()
                        ? book.bases().stream()
                                .filter(b -> b.dimension().equals(dimension))
                                .findFirst()
                        : book.base(name, dimension))
                .orElseThrow(() -> new IllegalArgumentException("no base plan found"));
        BasePlan.Facility before = facility(base, text(args, "facility"))
                .orElseThrow(() -> new IllegalArgumentException("no renovatable facility in base " + base.name()));
        int width = args.has("width") && args.get("width").isJsonPrimitive()
                ? args.get("width").getAsInt()
                : before.width() + expand(args);
        int depth = args.has("depth") && args.get("depth").isJsonPrimitive()
                ? args.get("depth").getAsInt()
                : before.depth() + expand(args);
        if (width < before.width() || depth < before.depth() || (width == before.width() && depth == before.depth())) {
            throw new IllegalArgumentException("a renovation must expand the facility footprint");
        }
        if (width > 64 || depth > 64) throw new IllegalArgumentException("the renovated footprint is too large");
        int shiftX = args.has("shiftX") && args.get("shiftX").isJsonPrimitive()
                ? Math.clamp(args.get("shiftX").getAsInt(), -16, 16)
                : 0;
        int shiftZ = args.has("shiftZ") && args.get("shiftZ").isJsonPrimitive()
                ? Math.clamp(args.get("shiftZ").getAsInt(), -16, 16)
                : 0;
        Pos nextAnchor = new Pos(
                before.anchor().x() + shiftX,
                before.anchor().y(),
                before.anchor().z() + shiftZ);
        BasePlan.Facility after = new BasePlan.Facility(
                before.name(),
                before.kind(),
                nextAnchor,
                width,
                depth,
                before.height(),
                before.entrance(),
                BasePlan.Stage.PLANNED,
                before.blueprintType(),
                "renovation");
        if (!base.contains(new Pos(after.minX(), after.minY(), after.minZ()))
                || !base.contains(new Pos(after.maxX(), after.maxY(), after.maxZ()))
                || !base.contains(after.entranceApproach())) {
            throw new IllegalArgumentException("the renovated footprint or entrance leaves the base territory");
        }
        RenovationPlan geometry = RenovationPlan.of(base, before, after, List.of());
        List<BlockPos> sources = new ArrayList<>();
        List<MoveSource> filled = new ArrayList<>();
        for (Pos cell : geometry.removals()) {
            BlockPos pos = new BlockPos(cell.x(), cell.y(), cell.z());
            if (!level.hasChunkAt(pos)) continue;
            Optional<Container> container = ContainerAccess.at(level, pos);
            if (container.isEmpty()) continue;
            BlockPos canonical = canonical(level, pos);
            if (sources.contains(canonical)) continue;
            sources.add(canonical);
            int count = InventoryOps.count(container.get(), ItemMatcher.any());
            if (count > 0) filled.add(new MoveSource(canonical, count));
        }
        List<Destination> destinations = new ArrayList<>();
        for (int x = after.minX(); x <= after.maxX(); x++) {
            for (int y = after.minY(); y <= after.maxY(); y++) {
                for (int z = after.minZ(); z <= after.maxZ(); z++) {
                    Pos cell = new Pos(x, y, z);
                    if (inside(before, cell)) continue;
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!level.hasChunkAt(pos)) continue;
                    Optional<Container> container = ContainerAccess.at(level, pos);
                    if (container.isEmpty()) continue;
                    BlockPos canonical = canonical(level, pos);
                    if (sources.contains(canonical)) continue;
                    if (destinations.stream().anyMatch(d -> d.pos().equals(canonical))) continue;
                    int free = freeCapacity(container.get());
                    if (free <= 0) continue;
                    destinations.add(new Destination(canonical, free));
                }
            }
        }
        List<RenovationPlan.Move> moves = new ArrayList<>();
        Set<BlockPos> used = new HashSet<>();
        for (MoveSource source : filled) {
            Destination chosen = null;
            for (Destination destination : destinations) {
                if (used.contains(destination.pos()) || destination.free() < source.count()) continue;
                chosen = destination;
                break;
            }
            if (chosen == null) {
                throw new IllegalArgumentException("no eligible replacement storage inside the expanded "
                        + before.kind().name().toLowerCase(Locale.ROOT) + " for "
                        + source.count() + " item(s) at " + coords(source.pos()));
            }
            used.add(chosen.pos());
            moves.add(new RenovationPlan.Move(toPos(source.pos()), toPos(chosen.pos()), source.count()));
        }
        RenovationPlan plan = RenovationPlan.of(base, before, after, moves);
        BasePlan updated = base.withFacility(after);
        return new Prepared(plan, base, updated, List.copyOf(sources));
    }

    public String previewText(Prepared prepared) {
        RenovationPlan plan = prepared.plan();
        BasePlan.Facility before = plan.before();
        BasePlan.Facility after = plan.after();
        StringBuilder text = new StringBuilder();
        text.append("renovation of ")
                .append(before.kind().name().toLowerCase(Locale.ROOT))
                .append(' ')
                .append(before.name())
                .append(" in base ")
                .append(plan.baseName())
                .append('\n')
                .append("footprint: ")
                .append(before.width())
                .append('x')
                .append(before.depth())
                .append(" -> ")
                .append(after.width())
                .append('x')
                .append(after.depth())
                .append(" at ")
                .append(after.anchor().x())
                .append(' ')
                .append(after.anchor().y())
                .append(' ')
                .append(after.anchor().z())
                .append('\n')
                .append("removals: ")
                .append(plan.removals().size())
                .append(" cells, ")
                .append(prepared.sources().size())
                .append(" container(s)");
        for (RenovationPlan.Move move : plan.moves()) {
            text.append("\nmove: ")
                    .append(move.source().x())
                    .append(' ')
                    .append(move.source().y())
                    .append(' ')
                    .append(move.source().z())
                    .append(" -> ")
                    .append(move.destination().x())
                    .append(' ')
                    .append(move.destination().y())
                    .append(' ')
                    .append(move.destination().z())
                    .append(" (")
                    .append(move.itemCount())
                    .append(" item(s))");
        }
        text.append("\nroute: entrance at ")
                .append(plan.retainedEntrance().x())
                .append(' ')
                .append(plan.retainedEntrance().y())
                .append(' ')
                .append(plan.retainedEntrance().z())
                .append(" stays usable; ")
                .append(plan.retainedRoute().size())
                .append(" road cell(s) remain");
        return text.toString();
    }

    public RenovationTask apply(CompanionEntity companion, JsonObject args) {
        Prepared prepared = prepare(companion, args);
        places.book(companion)
                .rememberBase(prepared.updated(), companion.level().getGameTime());
        return new RenovationTask(prepared.plan(), prepared.sources());
    }

    private record MoveSource(BlockPos pos, int count) {}

    private record Destination(BlockPos pos, int free) {}

    private static Optional<BasePlan.Facility> facility(BasePlan base, String query) {
        if (query == null || query.isBlank()) {
            for (BasePlan.FacilityKind kind : List.of(BasePlan.FacilityKind.WORKSHOP, BasePlan.FacilityKind.STORAGE)) {
                Optional<BasePlan.Facility> found = base.facility(kind);
                if (found.isPresent()) return found;
            }
            return Optional.empty();
        }
        String wanted = query.strip().toLowerCase(Locale.ROOT);
        return base.facilities().stream()
                .filter(f -> f.name().toLowerCase(Locale.ROOT).equals(wanted)
                        || f.kind().name().toLowerCase(Locale.ROOT).equals(wanted))
                .findFirst();
    }

    private static int expand(JsonObject args) {
        return args.has("expand") && args.get("expand").isJsonPrimitive()
                ? Math.clamp(args.get("expand").getAsInt(), 1, 16)
                : 2;
    }

    private static boolean inside(BasePlan.Facility facility, Pos pos) {
        return pos.x() >= facility.minX()
                && pos.x() <= facility.maxX()
                && pos.y() >= facility.minY()
                && pos.y() <= facility.maxY()
                && pos.z() >= facility.minZ()
                && pos.z() <= facility.maxZ();
    }

    private static BlockPos canonical(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof ChestBlock && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                BlockPos neighbor = pos.relative(direction);
                if (neighbor.asLong() < pos.asLong()
                        && level.getBlockState(neighbor).getBlock() instanceof ChestBlock
                        && ContainerAccess.at(level, neighbor).isPresent()) {
                    return neighbor;
                }
            }
        }
        return pos;
    }

    private static int freeCapacity(Container container) {
        int free = 0;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            var stack = container.getItem(slot);
            if (stack.isEmpty()) free += 64;
            else if (stack.getCount() < stack.getMaxStackSize()) free += stack.getMaxStackSize() - stack.getCount();
        }
        return free;
    }

    private static Pos toPos(BlockPos pos) {
        return new Pos(pos.getX(), pos.getY(), pos.getZ());
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    private static String text(JsonObject args, String name) {
        return args.has(name) && args.get(name).isJsonPrimitive()
                ? args.get(name).getAsString().strip()
                : "";
    }
}
