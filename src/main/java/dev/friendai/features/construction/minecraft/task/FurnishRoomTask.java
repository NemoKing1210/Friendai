package dev.friendai.features.construction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.interaction.BuildingInterior;
import dev.friendai.features.interaction.InteriorFurnishing;
import dev.friendai.features.interaction.minecraft.BuildingInteriorScanner;
import dev.friendai.features.navigation.minecraft.task.GoToTask;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.world.movement.Approach;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/** Furnishes a verified interior room and floor of a remembered house with carried furniture. */
public final class FurnishRoomTask implements Task {
    public static final String TYPE = "furnish_room";

    private final List<InteriorFurnishing.Kind> furniture;
    private final String roomHint;
    private final @Nullable String placeName;
    private final @Nullable BlockPos explicitAnchor;

    private int stage;
    private String buildingName = "";
    private BlockPos anchor;
    private BuildingInterior.Result interior;
    private BuildingInterior.Floor floor;
    private BuildingInterior.Room room;
    private List<InteriorFurnishing.Placement> placements = List.of();
    private int index;
    private PlaceBlockTask activePlace;
    private Approach bedApproach;
    private GoToTask roomWalk;
    private List<BuildingInterior.Cell> standingCells = List.of();
    private int standingIndex;
    private boolean standingDone;
    private InteriorFurnishing.Placement activeBed;
    private final List<String> placed = new ArrayList<>();
    private String summary = "";
    private TaskStatus status = TaskStatus.RUNNING;

    public FurnishRoomTask(
            List<InteriorFurnishing.Kind> furniture,
            String roomHint,
            @Nullable String placeName,
            @Nullable BlockPos anchor) {
        this.furniture = furniture == null ? List.of() : List.copyOf(furniture);
        this.roomHint = roomHint == null ? "" : roomHint.strip();
        this.placeName = placeName == null || placeName.isBlank() ? null : placeName.strip();
        this.explicitAnchor = anchor;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (status != TaskStatus.RUNNING) return status;
        if (stage == 0) {
            if (furniture.isEmpty()) return fail(c, "I have no furniture to place");
            if (!prepare(c)) return status;
            standingCells = standingCandidates();
            standingDone = false;
            stage = 1;
        }
        if (stage == 1) {
            if (!standingDone) {
                tickRoomApproach(c);
                if (!standingDone) return status == TaskStatus.FAILED ? status : TaskStatus.RUNNING;
            }
            stage = 2;
        }
        return placeNext(c);
    }

    private boolean prepare(TaskContext c) {
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        List<Place> places = c.placeService().book(companion).all();
        String dimension = level.dimension().identifier().toString();
        Place chosenPlace = null;
        if (explicitAnchor != null) {
            anchor = explicitAnchor.immutable();
            buildingName = "the building at " + coords(anchor);
        } else if (placeName != null) {
            for (Place place : places) {
                if (!place.dimension().equals(dimension)) continue;
                if (place.name().equalsIgnoreCase(placeName)
                        || place.aliases().stream().anyMatch(alias -> alias.equalsIgnoreCase(placeName))) {
                    chosenPlace = place;
                    break;
                }
            }
            if (chosenPlace == null) {
                fail(c, "I don't know a place called " + placeName);
                return false;
            }
        } else {
            List<Place> houses = places.stream()
                    .filter(place -> place.dimension().equals(dimension) && place.kind() == PlaceKind.HOUSE)
                    .toList();
            if (houses.isEmpty()) {
                fail(c, "I don't know a house to furnish; remember one first");
                return false;
            }
            BlockPos self = companion.blockPosition();
            BlockPos owner =
                    companion.owner().map(entity -> entity.blockPosition()).orElse(null);
            for (Place house : houses) {
                if (contains(house, self) || (owner != null && contains(house, owner))) {
                    chosenPlace = house;
                    break;
                }
            }
            if (chosenPlace == null) {
                List<Place> sorted = houses.stream()
                        .sorted(Comparator.comparingDouble(place -> distanceSqr(place, self)))
                        .toList();
                if (sorted.size() > 1 && distanceSqr(sorted.get(1), self) - distanceSqr(sorted.get(0), self) <= 1.0) {
                    fail(c, "There are several houses nearby; which one should I furnish?");
                    return false;
                }
                chosenPlace = sorted.getFirst();
            }
        }
        if (chosenPlace != null) {
            anchor = new BlockPos(
                    chosenPlace.anchor().x(),
                    chosenPlace.anchor().y(),
                    chosenPlace.anchor().z());
            buildingName = chosenPlace.name();
        }
        interior = BuildingInteriorScanner.scan(level, anchor);
        if (!interior.known()) {
            fail(c, "I can't confirm an enclosed interior at " + buildingName + ": " + interior.reason());
            return false;
        }
        if (!resolveRoom(c)) return false;
        if (!floor.connectedToGround()) {
            fail(c, "the stairs to the " + floor.label() + " of " + buildingName + " are blocked");
            return false;
        }
        InteriorFurnishing.Layout layout = InteriorFurnishing.plan(room, furniture);
        if (!layout.ok()) {
            fail(c, "I can't furnish the " + floor.label() + " of " + buildingName + ": " + layout.blocker());
            return false;
        }
        placements = layout.placements();
        String missing = missingFurniture(companion);
        if (!missing.isEmpty()) {
            fail(c, missing);
            return false;
        }
        for (InteriorFurnishing.Placement placement : placements) {
            for (BuildingInterior.Cell cell : cellsOf(placement)) {
                BlockPos pos = pos(cell);
                if (PlaceGuard.protects(c, pos) || !companion.hands().canInteract(pos)) {
                    fail(c, "the " + floor.label() + " room of " + buildingName + " is protected at " + coords(pos));
                    return false;
                }
            }
        }
        return true;
    }

    private boolean resolveRoom(TaskContext c) {
        CompanionEntity companion = c.companion();
        BlockPos companionPos = companion.blockPosition();
        BlockPos ownerPos =
                companion.owner().map(entity -> entity.blockPosition()).orElse(null);
        BuildingInterior.Cell selfCell =
                new BuildingInterior.Cell(companionPos.getX(), companionPos.getY(), companionPos.getZ());
        BuildingInterior.Cell ownerCell =
                ownerPos == null ? null : new BuildingInterior.Cell(ownerPos.getX(), ownerPos.getY(), ownerPos.getZ());
        String hint = roomHint.toLowerCase(Locale.ROOT);
        if (hint.equals("this") || hint.equals("here")) {
            floor = interior.floorContaining(selfCell)
                    .or(() -> ownerCell == null ? java.util.Optional.empty() : interior.floorContaining(ownerCell))
                    .orElse(null);
            if (floor == null) {
                fail(c, "I am not inside " + buildingName);
                return false;
            }
            room = interior.roomContaining(selfCell)
                    .or(() -> ownerCell == null ? java.util.Optional.empty() : interior.roomContaining(ownerCell))
                    .orElse(null);
            if (room == null) {
                fail(c, "I can't tell which room of the " + floor.label() + " I am in");
                return false;
            }
            return true;
        }
        int referenceY = anchor.getY();
        floor = InteriorFurnishing.resolveFloor(interior, hint, referenceY).orElse(null);
        if (floor == null) {
            fail(
                    c,
                    hint.equals("upstairs")
                            ? "I see no reachable upstairs room in " + buildingName
                            : "I see no reachable downstairs room in " + buildingName);
            return false;
        }
        List<BuildingInterior.Room> rooms = floor.rooms();
        if (rooms.size() == 1) {
            room = rooms.getFirst();
            return true;
        }
        List<BuildingInterior.Room> containing = rooms.stream()
                .filter(candidate ->
                        candidate.contains(selfCell) || (ownerCell != null && candidate.contains(ownerCell)))
                .toList();
        if (containing.size() == 1) {
            room = containing.getFirst();
            return true;
        }
        List<BuildingInterior.Room> withStairs = rooms.stream()
                .filter(candidate -> !candidate.stairs().isEmpty())
                .toList();
        if (withStairs.size() == 1) {
            room = withStairs.getFirst();
            return true;
        }
        fail(c, "Which room on the " + floor.label() + " of " + buildingName + " should I furnish?");
        return false;
    }

    private String missingFurniture(CompanionEntity companion) {
        int beds = 0, chests = 0, tables = 0;
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (stack.isEmpty()) continue;
            if (stack.is(ItemTags.BEDS)) beds += stack.getCount();
            if (stack.is(Items.CHEST)) chests += stack.getCount();
            if (stack.is(Items.CRAFTING_TABLE)) tables += stack.getCount();
        }
        int needBeds = 0, needChests = 0, needTables = 0;
        for (InteriorFurnishing.Kind kind : furniture) {
            switch (kind) {
                case BED -> needBeds++;
                case CHEST -> needChests++;
                case CRAFTING_TABLE -> needTables++;
            }
        }
        if (beds < needBeds) return "I don't carry enough beds for " + buildingName;
        if (chests < needChests) return "I don't carry enough chests for " + buildingName;
        if (tables < needTables) return "I don't carry enough crafting tables for " + buildingName;
        return "";
    }

    private TaskStatus placeNext(TaskContext c) {
        if (index >= placements.size()) return verifyStandingAndFinish(c);
        InteriorFurnishing.Placement placement = placements.get(index);
        for (BuildingInterior.Cell cell : cellsOf(placement)) {
            BlockPos pos = pos(cell);
            if (!room.contains(cell) || !c.level().getBlockState(pos).isAir()) {
                return fail(
                        c,
                        "the " + floor.label() + " room changed at " + coords(pos) + " before placing "
                                + placement.kind().id() + placedSuffix());
            }
        }
        return switch (placement.kind()) {
            case BED -> placeBed(c, placement);
            case CHEST -> placeSingle(c, placement, Items.CHEST, Blocks.CHEST.asItem());
            case CRAFTING_TABLE -> placeSingle(c, placement, Items.CRAFTING_TABLE, Blocks.CRAFTING_TABLE.asItem());
        };
    }

    private TaskStatus placeSingle(
            TaskContext c, InteriorFurnishing.Placement placement, Item item, Item expectedItem) {
        if (activePlace == null) {
            if (!(expectedItem instanceof BlockItem blockItem)) return fail(c, "the furniture item is not a block");
            activePlace = new PlaceBlockTask(blockItem, pos(placement.cell()));
            activePlace.start(c);
        }
        TaskStatus result = activePlace.tick(c);
        if (result == TaskStatus.RUNNING) return TaskStatus.RUNNING;
        if (result != TaskStatus.SUCCESS) {
            return fail(
                    c,
                    "I couldn't place the " + placement.kind().id() + " at " + coords(pos(placement.cell())) + ": "
                            + activePlace.resultSummary() + placedSuffix());
        }
        if (!c.level()
                .getBlockState(pos(placement.cell()))
                .is(expectedItem instanceof BlockItem b ? b.getBlock() : Blocks.AIR)) {
            return fail(c, "the " + placement.kind().id() + " did not appear at " + coords(pos(placement.cell())));
        }
        recordPlaced(placement);
        return TaskStatus.RUNNING;
    }

    private TaskStatus placeBed(TaskContext c, InteriorFurnishing.Placement placement) {
        BlockPos foot = pos(placement.cell());
        BlockPos head = pos(placement.secondCell());
        Direction facing = direction(placement.cell(), placement.secondCell());
        if (bedApproach == null && activeBed == null) {
            activeBed = placement;
            bedApproach = new Approach(foot);
        }
        if (bedApproach != null) {
            switch (bedApproach.tick(c)) {
                case MOVING -> {
                    return TaskStatus.RUNNING;
                }
                case UNREACHABLE -> {
                    bedApproach.stop(c);
                    bedApproach = null;
                    activeBed = null;
                    return fail(c, "I can't reach the bed spot at " + coords(foot) + placedSuffix());
                }
                case IN_REACH -> {
                    bedApproach = null;
                }
            }
        }
        if (!c.level().getBlockState(foot).isAir()
                || !c.level().getBlockState(head).isAir()) {
            activeBed = null;
            return fail(c, "the bed spot changed at " + coords(foot) + placedSuffix());
        }
        if (PlaceGuard.protects(c, foot) || !c.companion().hands().canInteract(foot)) {
            activeBed = null;
            return fail(c, "the bed spot is protected at " + coords(foot));
        }
        ItemStack bed = takeBed(c.companion());
        if (bed.isEmpty()) {
            activeBed = null;
            return fail(c, "I lost the bed before placing it");
        }
        c.companion().hands().placeFacing(bed, foot.below(), Direction.UP, facing.toYRot());
        if (!isBedPair(c.level(), foot, head, facing)) {
            activeBed = null;
            return fail(c, "the bed did not appear at " + coords(foot) + placedSuffix());
        }
        recordPlaced(placement);
        activeBed = null;
        return TaskStatus.RUNNING;
    }

    private List<BuildingInterior.Cell> standingCandidates() {
        java.util.Set<BuildingInterior.Cell> occupied = new java.util.HashSet<>();
        for (InteriorFurnishing.Placement placement : placements) occupied.addAll(cellsOf(placement));
        double centerX = room.cells().stream()
                .mapToInt(BuildingInterior.Cell::x)
                .average()
                .orElse(0);
        double centerZ = room.cells().stream()
                .mapToInt(BuildingInterior.Cell::z)
                .average()
                .orElse(0);
        return room.freeCells().stream()
                .filter(cell -> !occupied.contains(cell))
                .sorted(java.util.Comparator.comparingDouble((BuildingInterior.Cell cell) -> {
                            double dx = cell.x() - centerX;
                            double dz = cell.z() - centerZ;
                            return dx * dx + dz * dz;
                        })
                        .thenComparingInt(BuildingInterior.Cell::x)
                        .thenComparingInt(BuildingInterior.Cell::z))
                .toList();
    }

    private void tickRoomApproach(TaskContext c) {
        if (standingDone) return;
        while (standingIndex < standingCells.size()) {
            if (roomWalk == null) {
                roomWalk =
                        new GoToTask(net.minecraft.world.phys.Vec3.atCenterOf(pos(standingCells.get(standingIndex))));
                roomWalk.start(c);
            }
            TaskStatus walk = roomWalk.tick(c);
            if (walk == TaskStatus.RUNNING) return;
            roomWalk = null;
            BlockPos position = c.companion().blockPosition();
            if (walk == TaskStatus.SUCCESS && room.contains(position.getX(), position.getY(), position.getZ())) {
                standingDone = true;
                return;
            }
            standingIndex++;
        }
        if (!standingDone) {
            fail(c, "I can't reach or stand inside the " + floor.label() + " of " + buildingName + placedSuffix());
        }
    }

    private TaskStatus verifyStandingAndFinish(TaskContext c) {
        BlockPos position = c.companion().blockPosition();
        if (!room.contains(position.getX(), position.getY(), position.getZ())) {
            if (standingDone || standingIndex >= standingCells.size()) {
                standingDone = false;
                standingIndex = 0;
                roomWalk = null;
                standingCells = standingCandidates();
            }
            tickRoomApproach(c);
            if (status == TaskStatus.FAILED) return status;
            return TaskStatus.RUNNING;
        }
        summary = "furnished the " + floor.label() + " room of " + buildingName + " at " + coords(anchor)
                + " with " + String.join(", ", placed) + "; standing in the " + floor.label() + " at "
                + coords(position);
        status = TaskStatus.SUCCESS;
        return status;
    }

    private String placedSuffix() {
        return placed.isEmpty() ? "" : " (already placed: " + String.join(", ", placed) + ")";
    }

    private void recordPlaced(InteriorFurnishing.Placement placement) {
        placed.add(placement.kind().id() + " at " + coords(pos(placement.cell())));
        index++;
        activePlace = null;
    }

    private static List<BuildingInterior.Cell> cellsOf(InteriorFurnishing.Placement placement) {
        return placement.secondCell() == null
                ? List.of(placement.cell())
                : List.of(placement.cell(), placement.secondCell());
    }

    private BlockPos pos(BuildingInterior.Cell cell) {
        return new BlockPos(cell.x(), cell.y(), cell.z());
    }

    private static Direction direction(BuildingInterior.Cell foot, BuildingInterior.Cell head) {
        int dx = head.x() - foot.x();
        int dz = head.z() - foot.z();
        if (dx > 0) return Direction.EAST;
        if (dx < 0) return Direction.WEST;
        if (dz > 0) return Direction.SOUTH;
        return Direction.NORTH;
    }

    private static boolean isBedPair(ServerLevel level, BlockPos foot, BlockPos head, Direction facing) {
        BlockState footState = level.getBlockState(foot);
        BlockState headState = level.getBlockState(head);
        return footState.getBlock() instanceof BedBlock
                && headState.getBlock() instanceof BedBlock
                && footState.getValue(HorizontalDirectionalBlock.FACING) == facing
                && headState.getValue(HorizontalDirectionalBlock.FACING) == facing;
    }

    private static ItemStack takeBed(CompanionEntity companion) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && stack.is(ItemTags.BEDS)) {
                ItemStack one = stack.copyWithCount(1);
                stack.shrink(1);
                if (stack.isEmpty()) companion.inventory().setItem(slot, ItemStack.EMPTY);
                companion.inventory().setChanged();
                return one;
            }
        }
        return ItemStack.EMPTY;
    }

    private static boolean contains(Place place, BlockPos pos) {
        return place.contains(new Pos(pos.getX(), pos.getY(), pos.getZ()));
    }

    private static double distanceSqr(Place place, BlockPos pos) {
        double dx = place.anchor().x() - pos.getX();
        double dy = place.anchor().y() - pos.getY();
        double dz = place.anchor().z() - pos.getZ();
        return dx * dx + dy * dy + dz * dz;
    }

    private TaskStatus fail(TaskContext c, String reason) {
        summary = reason;
        status = TaskStatus.FAILED;
        return status;
    }

    @Override
    public void stop(TaskContext c) {
        if (activePlace != null) {
            activePlace.stop(c);
            activePlace = null;
        }
        if (bedApproach != null) {
            bedApproach.stop(c);
            bedApproach = null;
        }
        if (roomWalk != null) {
            roomWalk.stop(c);
            roomWalk = null;
        }
    }

    @Override
    public String describe() {
        return "furnishing a room with "
                + furniture.stream().map(InteriorFurnishing.Kind::id).toList();
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }
}
