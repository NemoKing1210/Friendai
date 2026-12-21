package dev.friendai.features.interaction.minecraft;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.interaction.RoomPolicy;
import dev.friendai.features.interaction.minecraft.task.EnterRoomTask;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.task.TaskExecutionPort;
import dev.friendai.world.movement.LevelCellView;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;

/**
 * Bounded room state around the owner: detects an enclosed interior through a wooden door, owns the door a room
 * entry opened, scopes threats to the inside of the held room and triggers an idle follower to come inside when the
 * owner is already home. The scan is bounded to a small box and a cell count and runs every few ticks, so the
 * per-tick path only reads cached fields.
 */
public final class RoomGuard {
    public static final String TOOL = "enter_room";

    private static final int SCAN_INTERVAL = 10;
    private static final int MAX_ROOM_CELLS = 192;
    private static final int SCAN_RADIUS = 8;
    private static final int SCAN_UP = 4;
    private static final int SCAN_DOWN = 3;
    private static final double AUTO_ENTER_RADIUS = 20.0;
    private static final int AUTO_ENTER_COOLDOWN = 120;
    private static final double OCCUPIED_MARGIN = 0.05;

    private final CompanionEntity companion;
    private RoomPolicy.Room room;
    private List<BlockPos> doorPositions = List.of();
    private long scannedAt = Long.MIN_VALUE;
    private boolean holdActive;
    private BlockPos heldDoor;
    private int autoCooldown;

    public RoomGuard(CompanionEntity companion) {
        this.companion = companion;
    }

    /** Advances the cached room state and, when the owner is home and the companion is idle outside, comes inside. */
    public void tick() {
        if (autoCooldown > 0) {
            autoCooldown--;
        }
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }
        long now = level.getGameTime();
        if (scannedAt == Long.MIN_VALUE || now - scannedAt >= SCAN_INTERVAL) {
            scannedAt = now;
            scan(level);
        }
        maybeEnter(level);
    }

    /** Clears the cached room and any hold, such as on death or dismissal. */
    public void reset() {
        room = null;
        doorPositions = List.of();
        scannedAt = Long.MIN_VALUE;
        holdActive = false;
        heldDoor = null;
    }

    /** The enclosed room around the owner, or null when the owner is not inside one. */
    public RoomPolicy.Room room() {
        return room;
    }

    public boolean ownerInside() {
        Optional<ServerPlayer> owner = companion.owner();
        if (owner.isEmpty() || owner.get().level() != companion.level() || room == null) {
            return false;
        }
        BlockPos pos = owner.get().blockPosition();
        return room.contains(pos.getX(), pos.getY(), pos.getZ());
    }

    public boolean companionInside() {
        if (room == null) {
            return false;
        }
        BlockPos pos = companion.blockPosition();
        return room.contains(pos.getX(), pos.getY(), pos.getZ());
    }

    public boolean holdActive() {
        return holdActive;
    }

    public void beginHold() {
        holdActive = true;
        heldDoor = null;
    }

    public void beginHold(BlockPos door) {
        holdActive = true;
        heldDoor = door == null ? null : normalizeDoor(level(), door);
    }

    public void endHold() {
        holdActive = false;
        heldDoor = null;
    }

    /** Whether the active room hold owns the door at pos, so the route close-behind leaves it alone. */
    public boolean ownsDoor(BlockPos raw) {
        if (!holdActive) {
            return false;
        }
        if (heldDoor != null && sameDoor(heldDoor, raw)) {
            return true;
        }
        return companion.doorCloser().ownsDoor(raw);
    }

    /** True while holding a room and the entity is outside its bounds; such threats are ignored until the hold ends. */
    public boolean ignoresThreat(Entity entity) {
        if (!holdActive || room == null || entity == null) {
            return false;
        }
        BlockPos pos = entity.blockPosition();
        return !room.contains(pos.getX(), pos.getY(), pos.getZ());
    }

    /** The room's doors, read from the current world state; empty outside a room. */
    public List<RoomPolicy.Door> doors() {
        if (doorPositions.isEmpty()) {
            return List.of();
        }
        if (!(companion.level() instanceof ServerLevel level)) {
            return List.of();
        }
        List<RoomPolicy.Door> doors = new ArrayList<>(doorPositions.size());
        for (BlockPos pos : doorPositions) {
            if (!level.hasChunkAt(pos)) {
                continue;
            }
            BlockState state = level.getBlockState(pos);
            boolean wooden = state.is(BlockTags.WOODEN_DOORS) || state.is(BlockTags.FENCE_GATES);
            if (!wooden) {
                continue;
            }
            boolean open = state.hasProperty(BlockStateProperties.OPEN) && state.getValue(BlockStateProperties.OPEN);
            boolean powered =
                    state.hasProperty(BlockStateProperties.POWERED) && state.getValue(BlockStateProperties.POWERED);
            boolean openedByUs =
                    companion.doorCloser().ownsDoor(pos) || (holdActive && heldDoor != null && sameDoor(heldDoor, pos));
            doors.add(new RoomPolicy.Door(pos.getX(), pos.getY(), pos.getZ(), true, open, powered, openedByUs));
        }
        return doors;
    }

    /** The nearest wooden door within reach of the room policy. */
    public Optional<RoomPolicy.Door> nearestDoor(int x, int y, int z) {
        return RoomPolicy.chooseDoor(doors(), x, y, z);
    }

    /** Remembers the first door the route opens during a hold, so closing it stays the hold's responsibility. */
    public void noteRouteOpenedDoor(BlockPos pos) {
        if (holdActive && heldDoor == null) {
            heldDoor = normalizeDoor(level(), pos);
        }
    }

    /** Marks the door the room entry is responsible for. */
    public void holdDoor(BlockPos pos) {
        heldDoor = pos == null ? null : normalizeDoor(level(), pos);
    }

    public BlockPos heldDoor() {
        return heldDoor;
    }

    public boolean doorwayClear(ServerLevel level, BlockPos pos) {
        BlockPos lower = normalizeDoor(level, pos);
        AABB box = new AABB(
                lower.getX() - OCCUPIED_MARGIN,
                lower.getY() - OCCUPIED_MARGIN,
                lower.getZ() - OCCUPIED_MARGIN,
                lower.getX() + 1.0 + OCCUPIED_MARGIN,
                lower.getY() + 2.0 + OCCUPIED_MARGIN,
                lower.getZ() + 1.0 + OCCUPIED_MARGIN);
        return level.getEntitiesOfClass(LivingEntity.class, box, entity -> entity.isAlive() && !entity.isSpectator())
                .isEmpty();
    }

    private void maybeEnter(ServerLevel level) {
        if (autoCooldown > 0 || holdActive || room == null || !ownerInside() || companionInside()) {
            return;
        }
        if (!companion.isAlive() || !companion.idle() || !companion.followMode()) {
            return;
        }
        Optional<ServerPlayer> owner = companion.owner();
        if (owner.isEmpty()
                || owner.get().level() != level
                || companion.distanceToSqr(owner.get()) > AUTO_ENTER_RADIUS * AUTO_ENTER_RADIUS) {
            return;
        }
        TaskExecutionPort runner = companion.taskExecution();
        if (runner.automaticBlocked() || TOOL.equals(runner.currentToolName())) {
            return;
        }
        autoCooldown = AUTO_ENTER_COOLDOWN;
        runner.interrupt(new EnterRoomTask(), TOOL);
    }

    /** Bounded flood fill of the owner's interior; an open boundary, oversized space or no wooden door means no room. */
    private void scan(ServerLevel level) {
        Optional<ServerPlayer> owner = companion.owner();
        if (owner.isEmpty() || owner.get().level() != level) {
            room = null;
            doorPositions = List.of();
            return;
        }
        BlockPos start = owner.get().blockPosition();
        if (!level.hasChunkAt(start) || !interior(level, start)) {
            room = null;
            doorPositions = List.of();
            return;
        }
        int minX = start.getX();
        int maxX = start.getX();
        int minY = start.getY();
        int maxY = start.getY();
        int minZ = start.getZ();
        int maxZ = start.getZ();
        Set<Long> visited = new HashSet<>();
        Set<BlockPos> doors = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        queue.add(start.immutable());
        visited.add(Pos.pack(start.getX(), start.getY(), start.getZ()));
        List<int[]> cells = new ArrayList<>();
        boolean bounded = true;
        while (!queue.isEmpty()) {
            BlockPos cell = queue.poll();
            cells.add(new int[] {cell.getX(), cell.getY(), cell.getZ()});
            if (cells.size() > MAX_ROOM_CELLS) {
                bounded = false;
                break;
            }
            for (int[] d : NEIGHBOURS) {
                BlockPos next = cell.offset(d[0], d[1], d[2]);
                long key = Pos.pack(next.getX(), next.getY(), next.getZ());
                if (visited.contains(key)) {
                    continue;
                }
                if (Math.abs(next.getX() - start.getX()) > SCAN_RADIUS
                        || Math.abs(next.getZ() - start.getZ()) > SCAN_RADIUS
                        || next.getY() < start.getY() - SCAN_DOWN
                        || next.getY() > start.getY() + SCAN_UP) {
                    // The filler reached the search box: the space is open, not a bounded room.
                    bounded = false;
                    break;
                }
                if (!level.hasChunkAt(next)) {
                    bounded = false;
                    break;
                }
                BlockState state = level.getBlockState(next);
                if (isWoodenDoorOrGate(state)) {
                    doors.add(normalizeDoor(level, next));
                    visited.add(key);
                    continue;
                }
                if (interior(level, next, state)) {
                    visited.add(key);
                    queue.add(next.immutable());
                    minX = Math.min(minX, next.getX());
                    maxX = Math.max(maxX, next.getX());
                    minY = Math.min(minY, next.getY());
                    maxY = Math.max(maxY, next.getY());
                    minZ = Math.min(minZ, next.getZ());
                    maxZ = Math.max(maxZ, next.getZ());
                } else {
                    visited.add(key);
                }
            }
            if (!bounded) {
                break;
            }
        }
        if (!bounded || cells.isEmpty() || doors.isEmpty()) {
            room = null;
            doorPositions = List.of();
            return;
        }
        room = new RoomPolicy.Room(List.copyOf(cells), minX, minY, minZ, maxX, maxY, maxZ);
        doorPositions = List.copyOf(doors);
    }

    private static final int[][] NEIGHBOURS = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    private static boolean interior(ServerLevel level, BlockPos pos) {
        return interior(level, pos, level.getBlockState(pos));
    }

    private static boolean interior(ServerLevel level, BlockPos pos, BlockState state) {
        if (LevelCellView.hazardous(state)) {
            return false;
        }
        if (state.getFluidState().is(FluidTags.LAVA)) {
            return false;
        }
        return state.getCollisionShape(level, pos).isEmpty();
    }

    private static boolean isWoodenDoorOrGate(BlockState state) {
        return state.is(BlockTags.WOODEN_DOORS) || state.is(BlockTags.FENCE_GATES);
    }

    private BlockPos normalizeDoor(BlockPos pos) {
        return normalizeDoor(level(), pos);
    }

    private static BlockPos normalizeDoor(ServerLevel level, BlockPos pos) {
        if (pos == null) {
            return null;
        }
        BlockState state = level.getBlockState(pos);
        if (state.is(BlockTags.WOODEN_DOORS)
                && state.hasProperty(DoorBlock.HALF)
                && state.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER) {
            return pos.below();
        }
        return pos;
    }

    private ServerLevel level() {
        return (ServerLevel) companion.level();
    }

    private static boolean sameDoor(BlockPos held, BlockPos raw) {
        if (held == null || raw == null) {
            return false;
        }
        return held.getX() == raw.getX() && held.getZ() == raw.getZ() && Math.abs(held.getY() - raw.getY()) <= 1;
    }
}
