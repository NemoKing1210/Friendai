package dev.friendai.features.construction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.construction.CobbleGenPlan;
import dev.friendai.features.construction.minecraft.build.NaturalBlocks;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.task.autonomy.ProtectionText;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.block.BreakAction;
import dev.friendai.world.movement.MoveHelper;
import dev.friendai.world.movement.Reach;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Builds a small cobblestone generator on flat natural ground near the owner and collects its first cobblestone.
 * Every step is re-read from the world before acting and the world layout is the only progress record, so a stop
 * followed by a restart never places a cell, consumes a bucket or mines the output twice. The pure layout and
 * refusal rules live in {@link CobbleGenPlan}; this adapter only answers world questions and drives the companion's
 * real hands and tools.
 */
public final class CobbleGenTask implements Task {
    public static final String TYPE = "build_cobblestone_generator";
    public static final int DEFAULT_TARGET = 1;

    private static final ItemMatcher COBBLESTONE = matcher("minecraft:cobblestone");
    private static final ItemMatcher LAVA_BUCKET = matcher("minecraft:lava_bucket");
    private static final ItemMatcher WATER_BUCKET = matcher("minecraft:water_bucket");
    private static final ItemMatcher EMPTY_BUCKET = matcher("minecraft:bucket");
    private static final ItemMatcher ICE = matcher("minecraft:ice");

    private static final int SEARCH_RADIUS = 5;
    private static final int CANDIDATES_PER_TICK = 3;
    private static final int DIG_SETTLE_TICKS = 16;
    private static final int WAIT_COBBLE_TICKS = 240;
    private static final int COLLECT_TICKS = 60;
    private static final int MAX_TICKS = 4_000;

    private BlockPos siteGround;
    private final int target;
    private final boolean restored;
    private int collected;
    private boolean validated;
    private String dimension = "";
    private String summary = "";

    // Site search is incremental so one tick never scans an unbounded area.
    private List<int[]> scanOffsets;
    private int scanIndex;
    private CobbleGenPlan.Refusal lastRefusal;

    private BlockPos activeBreakPos;
    private BreakAction activeBreak;
    private boolean activeBreakVegetation;
    private MoveHelper mover;
    private Vec3 moveTarget;
    private boolean digSettled;
    private int settleTicks;
    private int waitTicks;
    private int collectTicks;
    private int baselineCobble;
    private boolean sawOutputCobble;
    private int ticks;

    public CobbleGenTask() {
        this(null, DEFAULT_TARGET, 0, false);
    }

    public CobbleGenTask(BlockPos siteGround) {
        this(siteGround, DEFAULT_TARGET, 0, false);
    }

    public CobbleGenTask(BlockPos siteGround, int target) {
        this(siteGround, target, 0, false);
    }

    private CobbleGenTask(BlockPos siteGround, int target, int collected, boolean restored) {
        this.siteGround = siteGround == null ? null : siteGround.immutable();
        this.target = Math.clamp(target, 1, 16);
        this.collected = Math.max(0, collected);
        this.restored = restored;
        if (restored && this.siteGround != null) {
            this.validated = true;
            this.digSettled = true;
        }
    }

    /** Restores a task from a checkpoint; the level dimension must still match the saved site. */
    public static CobbleGenTask resume(
            BlockPos siteGround, int target, int collected, String savedDimension, TaskContext context) {
        String here = context.level().dimension().identifier().toString();
        if (!here.equals(savedDimension)) return null;
        CobbleGenTask task = new CobbleGenTask(siteGround, target, collected, true);
        task.dimension = savedDimension;
        return task;
    }

    public BlockPos siteGround() {
        return siteGround;
    }

    @Override
    public boolean ownsDropCollection() {
        return true;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public boolean hasTimeout() {
        return false;
    }

    @Override
    public void start(TaskContext c) {
        if (dimension.isBlank()) {
            dimension = c.level().dimension().identifier().toString();
        }
        if (restored && siteGround == null) {
            siteGround = c.companion().blockPosition();
        }
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (++ticks > MAX_TICKS) {
            stop(c);
            return fail("I could not finish the cobblestone generator in time");
        }
        if (!validated) {
            TaskStatus preparing = locateAndValidate(c);
            if (preparing != null) return preparing;
        }
        if (siteGround == null) {
            return fail("I could not find a flat natural site for a cobblestone generator");
        }
        ServerLevel level = c.level();
        BlockPos anchor = siteGround.above();
        BlockPos lavaPos = pos(anchor, CobbleGenPlan.Role.LAVA_CELL);
        BlockPos waterPos = pos(anchor, CobbleGenPlan.Role.WATER_SOURCE);
        BlockPos outputPos = pos(anchor, CobbleGenPlan.Role.OUTPUT);

        if (iceInBasin(level, waterPos)) {
            return breakIceInBasin(c, anchor, waterPos);
        }
        if (lavaSource(level, lavaPos)) {
            return afterLava(c, anchor, outputPos);
        }

        // Clear natural cover, dig the channel and the one-block water hole, then build the walls.
        BlockPos cover = clearableCover(level, anchor);
        if (cover != null) {
            TaskStatus movement = moveToStand(c, anchor, cover.getX() - anchor.getX());
            if (movement != null) return movement;
            if (!withinReach(c.companion(), cover)) {
                return fail("I can't reach the cover at " + coords(cover));
            }
            TaskStatus cleared = breakVegetationOrBlock(c, cover, true);
            return cleared == null ? TaskStatus.RUNNING : cleared;
        }
        BlockPos dig = diggableCell(level, anchor);
        if (dig != null) {
            if (!hasPickaxe(c.companion())) {
                return fail(refusal(CobbleGenPlan.Refusal.MISSING_TOOL));
            }
            TaskStatus movement = moveToStand(c, anchor, dig.getX() - anchor.getX());
            if (movement != null) return movement;
            if (!withinReach(c.companion(), dig)) {
                return fail("I can't reach the channel at " + coords(dig));
            }
            TaskStatus dug = breakVegetationOrBlock(c, dig, false);
            return dug == null ? TaskStatus.RUNNING : dug;
        }
        if (!digSettled) {
            if (++settleTicks >= DIG_SETTLE_TICKS) {
                DropCollector.pickupAtFeet(c, 8.0, null);
                digSettled = true;
            }
            return TaskStatus.RUNNING;
        }
        if (!allWallsPresent(level, anchor)) {
            TaskStatus walls = placeNextWall(c, anchor);
            return walls == null ? TaskStatus.RUNNING : walls;
        }
        TaskStatus lava = pourLava(c, anchor, lavaPos);
        return lava == null ? TaskStatus.RUNNING : lava;
    }

    private TaskStatus locateAndValidate(TaskContext c) {
        if (siteGround != null) {
            CobbleGenPlan.Refusal refusal = validate(c, siteGround);
            if (refusal != null) {
                return fail(refusal(refusal));
            }
            validated = true;
            return null;
        }
        if (scanOffsets == null) {
            scanOffsets = candidateOffsets(c);
            scanIndex = 0;
        }
        for (int checked = 0; checked < CANDIDATES_PER_TICK && scanIndex < scanOffsets.size(); checked++) {
            int[] offset = scanOffsets.get(scanIndex++);
            BlockPos candidate = new BlockPos(offset[0], offset[1], offset[2]);
            CobbleGenPlan.Refusal refusal = validate(c, candidate);
            if (refusal == null) {
                siteGround = candidate;
                validated = true;
                return null;
            }
            if (lastRefusal == null || refusal.ordinal() < lastRefusal.ordinal()) lastRefusal = refusal;
        }
        if (scanIndex >= scanOffsets.size()) {
            return fail(refusal(lastRefusal == null ? CobbleGenPlan.Refusal.NOT_FLAT : lastRefusal));
        }
        return TaskStatus.RUNNING;
    }

    /**
     * Nearby ground-top candidates around the owner (or the companion), nearest first. Candidate positions are
     * bounded to the same ground height as the entity's feet; a slope is simply passed over by the site check.
     */
    private List<int[]> candidateOffsets(TaskContext c) {
        CompanionEntity companion = c.companion();
        BlockPos center = companion
                .owner()
                .filter(owner -> owner.level() == c.level())
                .map(Entity::blockPosition)
                .orElseGet(companion::blockPosition);
        int groundY = center.getY() - 1;
        List<int[]> offsets = new ArrayList<>();
        for (int dx = -SEARCH_RADIUS; dx <= SEARCH_RADIUS; dx++) {
            for (int dz = -SEARCH_RADIUS; dz <= SEARCH_RADIUS; dz++) {
                if (dx * dx + dz * dz > SEARCH_RADIUS * SEARCH_RADIUS) continue;
                offsets.add(new int[] {center.getX() + dx, groundY, center.getZ() + dz});
            }
        }
        offsets.sort(Comparator.comparingInt((int[] p) -> {
                    int dx = p[0] - center.getX();
                    int dz = p[2] - center.getZ();
                    return dx * dx + dz * dz;
                })
                .thenComparingInt(p -> p[0])
                .thenComparingInt(p -> p[2]));
        return offsets;
    }

    /** Checks the planned footprint from the world; null when the site is usable. */
    private CobbleGenPlan.Refusal validate(TaskContext c, BlockPos ground) {
        ServerLevel level = c.level();
        String dim = level.dimension().identifier().toString();
        if (dim.toLowerCase(Locale.ROOT).contains("nether")) return CobbleGenPlan.Refusal.NETHER;
        CobbleGenPlan.Plan layout = CobbleGenPlan.layout();
        BlockPos anchor = ground.above();
        boolean flat = true;
        boolean water = false;
        boolean protectedOrForeign = false;
        CompanionEntity companion = c.companion();

        // The footprint is the 4x3 columns of the generator: wall row, fluid row and the safe standing row.
        for (int dx = 0; dx <= 5; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                BlockPos top = new BlockPos(ground.getX() + dx, ground.getY(), ground.getZ() + dz);
                if (!level.hasChunkAt(top)) {
                    flat = false;
                    continue;
                }
                BlockState topState = level.getBlockState(top);
                FluidState topFluid = topState.getFluidState();
                BlockPos above = top.above();
                BlockState aboveState = level.getBlockState(above);
                FluidState aboveFluid = aboveState.getFluidState();
                BlockPos below = top.below();
                BlockState belowState = level.getBlockState(below);
                FluidState belowFluid = belowState.getFluidState();
                if (!companion.hands().canInteract(top)
                        || !companion.hands().canInteract(above)
                        || !companion.hands().canInteract(below)
                        || PlaceGuard.protects(c, top)
                        || PlaceGuard.protects(c, above)
                        || PlaceGuard.protects(c, below)) {
                    protectedOrForeign = true;
                }
                if (!topFluid.isEmpty() || !aboveFluid.isEmpty() || !belowFluid.isEmpty()) water = true;
                if (!topFluid.isEmpty()) {
                    // A pool over the ground still reports water at the site rather than a slope.
                } else if (!solid(topState)) {
                    flat = false;
                } else if (!NaturalBlocks.isNatural(topState)) {
                    protectedOrForeign = true;
                }
                if (!aboveFluid.isEmpty()) {
                    // The fluid check above decides the typed refusal.
                } else if (solid(aboveState)) {
                    if (!NaturalBlocks.isNatural(aboveState) || aboveState.hasBlockEntity()) {
                        protectedOrForeign = true;
                    } else {
                        flat = false;
                    }
                } else if (!aboveState.isAir() && !aboveState.canBeReplaced() && !NaturalBlocks.isNatural(aboveState)) {
                    protectedOrForeign = true;
                }
                if (belowFluid.isEmpty()) {
                    if (!solid(belowState)) {
                        flat = false;
                    } else if (!NaturalBlocks.isNatural(belowState)) {
                        protectedOrForeign = true;
                    }
                }
            }
        }
        BlockPos holeFloor = new BlockPos(ground.getX() + 3, ground.getY() - 2, ground.getZ());
        BlockState floorState = level.getBlockState(holeFloor);
        if (!companion.hands().canInteract(holeFloor) || PlaceGuard.protects(c, holeFloor)) protectedOrForeign = true;
        if (!floorState.getFluidState().isEmpty()) {
            water = true;
        } else if (!solid(floorState)) {
            flat = false;
        } else if (!NaturalBlocks.isNatural(floorState)) {
            protectedOrForeign = true;
        }

        AABB generatorBox = new AABB(
                ground.getX(),
                ground.getY(),
                ground.getZ() - 1,
                ground.getX() + 6,
                ground.getY() + 3,
                ground.getZ() + 1);
        boolean busy = !level.getEntities(
                        (Entity) null, generatorBox, entity -> entity instanceof LivingEntity && entity.isAlive())
                .isEmpty();

        int wallsPresent = 0;
        for (CobbleGenPlan.Cell cell : layout.cells()) {
            if (cell.role() != CobbleGenPlan.Role.WALL) continue;
            BlockPos wallPos = anchor.offset(cell.x(), cell.y(), cell.z());
            if (isWall(level.getBlockState(wallPos))) wallsPresent++;
        }
        int carriedWalls = 0;
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (isWallItem(stack)) carriedWalls += stack.getCount();
        }
        boolean lavaPlaced = lavaSource(level, pos(anchor, CobbleGenPlan.Role.LAVA_CELL));
        boolean waterPlaced = waterOrIce(level, pos(anchor, CobbleGenPlan.Role.WATER_SOURCE));
        CobbleGenPlan.SiteFacts facts = new CobbleGenPlan.SiteFacts(
                dim,
                flat,
                water,
                protectedOrForeign,
                busy,
                carriedCount(c, LAVA_BUCKET) > 0 || lavaPlaced,
                carriedCount(c, WATER_BUCKET) > 0 || waterPlaced,
                carriedCount(c, ICE) > 0 || waterPlaced,
                carriedWalls + wallsPresent,
                hasPickaxe(companion));
        CobbleGenPlan.Result result = CobbleGenPlan.plan(facts);
        if (result instanceof CobbleGenPlan.Refused refused) return refused.reason();
        return null;
    }

    private TaskStatus afterLava(TaskContext c, BlockPos anchor, BlockPos outputPos) {
        ServerLevel level = c.level();
        CobbleGenPlan.State state = CobbleGenPlan.reconstruct(
                digCellsAir(level, anchor),
                allWallsPresent(level, anchor),
                waterSource(level, pos(anchor, CobbleGenPlan.Role.WATER_SOURCE)),
                lavaSource(level, pos(anchor, CobbleGenPlan.Role.LAVA_CELL)),
                collected);
        BlockPos waterPos = pos(anchor, CobbleGenPlan.Role.WATER_SOURCE);
        if (!waterSource(level, waterPos)) {
            BlockState output = level.getBlockState(outputPos);
            if (level.getFluidState(outputPos).getType().isSame(Fluids.LAVA)) {
                TaskStatus water = pourWater(c, anchor, waterPos);
                return water == null ? TaskStatus.RUNNING : water;
            }
            if (!output.isAir()
                    && output.getFluidState().isEmpty()
                    && solid(output)
                    && !output.is(Blocks.COBBLESTONE)) {
                return fail("the output turned into " + blockName(output) + " instead of minecraft:cobblestone");
            }
            if (++waitTicks > WAIT_COBBLE_TICKS) {
                return fail("lava did not reach the generator output");
            }
            return TaskStatus.RUNNING;
        }
        if (collectTicks > 0) {
            return collectDrops(c);
        }
        waitTicks = 0;
        boolean outputCobble = level.getBlockState(outputPos).is(Blocks.COBBLESTONE);
        if (CobbleGenPlan.finished(state, outputCobble || sawOutputCobble, target)) {
            stop(c);
            summary = "built a cobblestone generator at " + coords(siteGround) + " and collected "
                    + Math.max(collected, 1) + " minecraft:cobblestone";
            return TaskStatus.SUCCESS;
        }
        if (!outputCobble) {
            BlockState output = level.getBlockState(outputPos);
            if (!output.isAir() && solid(output) && output.getFluidState().isEmpty()) {
                return fail("the output turned into " + blockName(output) + " instead of minecraft:cobblestone");
            }
            if (++waitTicks > WAIT_COBBLE_TICKS) {
                return fail("no cobblestone appeared at the generator output");
            }
            return TaskStatus.RUNNING;
        }
        return mineOutput(c, anchor, outputPos);
    }

    private TaskStatus mineOutput(TaskContext c, BlockPos anchor, BlockPos outputPos) {
        CompanionEntity companion = c.companion();
        TaskStatus movement = moveToStand(c, anchor, outputPos.getX() - anchor.getX());
        if (movement != null) return movement;
        if (!companion.hands().canInteract(outputPos) || PlaceGuard.protects(c, outputPos)) {
            return fail("the generator output is " + ProtectionText.describe(c, outputPos));
        }
        if (!withinReach(companion, outputPos)) {
            return fail("I can't reach the cobblestone at the generator output");
        }
        TaskStatus broken = breakVegetationOrBlock(c, outputPos, false);
        if (broken != null) return broken;
        if (!c.level().getBlockState(outputPos).isAir()) {
            return TaskStatus.RUNNING;
        }
        sawOutputCobble = true;
        baselineCobble = InventoryOps.count(companion.inventory(), COBBLESTONE);
        collectTicks = 1;
        return TaskStatus.RUNNING;
    }

    private TaskStatus collectDrops(TaskContext c) {
        CompanionEntity companion = c.companion();
        DropCollector.pickupAtFeet(c, 6.0, COBBLESTONE);
        int now = InventoryOps.count(companion.inventory(), COBBLESTONE);
        if (now > baselineCobble) {
            collected += Math.min(target - collected, now - baselineCobble);
            collectTicks = 0;
            digSettled = true;
            return TaskStatus.RUNNING;
        }
        if (++collectTicks > COLLECT_TICKS) {
            collectTicks = 0;
            stop(c);
            return fail("the generated cobblestone drop was not collected");
        }
        return TaskStatus.RUNNING;
    }

    private BlockPos clearableCover(ServerLevel level, BlockPos anchor) {
        for (int dx = 0; dx <= 5; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                BlockPos pos = anchor.offset(dx, 0, dz);
                BlockState state = level.getBlockState(pos);
                if (clearableVegetation(state)) return pos;
            }
        }
        return null;
    }

    private BlockPos diggableCell(ServerLevel level, BlockPos anchor) {
        for (CobbleGenPlan.Cell cell : CobbleGenPlan.layout().cells()) {
            if (!isDigRole(cell.role())) continue;
            BlockPos pos = anchor.offset(cell.x(), cell.y(), cell.z());
            BlockState state = level.getBlockState(pos);
            if (solid(state)
                    && NaturalBlocks.isNatural(state)
                    && state.getFluidState().isEmpty()) {
                return pos;
            }
        }
        return null;
    }

    private static boolean isDigRole(CobbleGenPlan.Role role) {
        return switch (role) {
            case LAVA_CELL, CHANNEL, OUTPUT, HOLE, WATER_SOURCE -> true;
            default -> false;
        };
    }

    private boolean digCellsAir(ServerLevel level, BlockPos anchor) {
        for (CobbleGenPlan.Cell cell : CobbleGenPlan.layout().cells()) {
            if (!isDigRole(cell.role())) continue;
            BlockPos pos = anchor.offset(cell.x(), cell.y(), cell.z());
            BlockState state = level.getBlockState(pos);
            if (solid(state)
                    && NaturalBlocks.isNatural(state)
                    && state.getFluidState().isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private boolean allWallsPresent(ServerLevel level, BlockPos anchor) {
        for (CobbleGenPlan.Cell cell : CobbleGenPlan.layout().cells()) {
            if (cell.role() != CobbleGenPlan.Role.WALL) continue;
            BlockPos pos = anchor.offset(cell.x(), cell.y(), cell.z());
            if (!isWall(level.getBlockState(pos))) return false;
        }
        return true;
    }

    private TaskStatus placeNextWall(TaskContext c, BlockPos anchor) {
        ServerLevel level = c.level();
        CompanionEntity companion = c.companion();
        for (CobbleGenPlan.Cell cell : CobbleGenPlan.layout().cells()) {
            if (cell.role() != CobbleGenPlan.Role.WALL) continue;
            BlockPos wallPos = anchor.offset(cell.x(), cell.y(), cell.z());
            if (isWall(level.getBlockState(wallPos))) continue;
            BlockState current = level.getBlockState(wallPos);
            if (!current.isAir() && !current.canBeReplaced()) {
                return fail("the wall cell at " + coords(wallPos) + " is occupied by " + blockName(current));
            }
            TaskStatus movement = moveToStand(c, anchor, cell.x());
            if (movement != null) return movement;
            if (!companion.hands().canInteract(wallPos) || PlaceGuard.protects(c, wallPos)) {
                return fail("the generator wall at " + coords(wallPos) + " is " + ProtectionText.describe(c, wallPos));
            }
            if (!withinReach(companion, wallPos)) {
                return fail("I can't reach the generator wall at " + coords(wallPos));
            }
            if (!companion.placement().ready()) return TaskStatus.RUNNING;
            ItemStack wall = takeOneWall(c, companion);
            if (wall.isEmpty()) return fail(refusal(CobbleGenPlan.Refusal.MISSING_WALLS));
            BlockPos support = wallPos.below();
            if (!level.getBlockState(support).isFaceSturdy(level, support, Direction.UP)) {
                companion.hands().place(wall, support, Direction.UP);
                return fail("I couldn't place a wall block at " + coords(wallPos));
            }
            companion.hands().place(wall, support, Direction.UP);
            if (!isWall(level.getBlockState(wallPos))) {
                return fail("the wall block did not stay at " + coords(wallPos));
            }
            return TaskStatus.RUNNING;
        }
        return null;
    }

    private TaskStatus pourWater(TaskContext c, BlockPos anchor, BlockPos waterPos) {
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        TaskStatus movement = moveToStand(c, anchor, waterPos.getX() - anchor.getX());
        if (movement != null) return movement;
        if (!companion.hands().canInteract(waterPos) || PlaceGuard.protects(c, waterPos)) {
            return fail("the generator water cell is " + ProtectionText.describe(c, waterPos));
        }
        if (!withinReach(companion, waterPos)) {
            return fail("I can't reach the water hole at " + coords(waterPos));
        }
        BlockState current = level.getBlockState(waterPos);
        if (!current.isAir() && !current.canBeReplaced()) {
            return fail("the water hole at " + coords(waterPos) + " is occupied by " + blockName(current));
        }
        if (carriedCount(c, WATER_BUCKET) > 0) {
            int emptyBefore = InventoryOps.count(companion.inventory(), EMPTY_BUCKET);
            ItemStack bucket = takeOne(c, companion, WATER_BUCKET);
            if (bucket.isEmpty()) return fail(refusal(CobbleGenPlan.Refusal.MISSING_WATER_OR_ICE));
            companion.hands().useItem(bucket, Vec3.atCenterOf(waterPos));
            if (!waterSource(level, waterPos)) {
                return fail("the water bucket did not pour into the hole at " + coords(waterPos));
            }
            if (InventoryOps.count(companion.inventory(), EMPTY_BUCKET) < emptyBefore + 1) {
                return fail("the empty water bucket did not return to the bag");
            }
            return null;
        }
        if (carriedCount(c, ICE) > 0) {
            ItemStack ice = takeOne(c, companion, ICE);
            if (ice.isEmpty()) return fail(refusal(CobbleGenPlan.Refusal.MISSING_WATER_OR_ICE));
            BlockPos support = waterPos.below();
            if (!level.getBlockState(support).isFaceSturdy(level, support, Direction.UP)) {
                companion.hands().place(ice, support, Direction.UP);
                return fail("the water hole at " + coords(waterPos) + " has no solid floor");
            }
            companion.hands().place(ice, support, Direction.UP);
            if (!level.getBlockState(waterPos).is(Blocks.ICE)) {
                return fail("the ice block did not stay in the water hole at " + coords(waterPos));
            }
            return TaskStatus.RUNNING;
        }
        return fail(refusal(CobbleGenPlan.Refusal.MISSING_WATER_OR_ICE));
    }

    private TaskStatus breakIceInBasin(TaskContext c, BlockPos anchor, BlockPos waterPos) {
        CompanionEntity companion = c.companion();
        TaskStatus movement = moveToStand(c, anchor, waterPos.getX() - anchor.getX());
        if (movement != null) return movement;
        if (!companion.hands().canInteract(waterPos) || PlaceGuard.protects(c, waterPos)) {
            return fail("the ice in the water hole is " + ProtectionText.describe(c, waterPos));
        }
        if (!withinReach(companion, waterPos)) return fail("I can't reach the ice in the water hole");
        if (!companion.hands().breakBlock(waterPos)) {
            return fail("the ice block in the water hole could not be broken");
        }
        if (!waterSource(c.level(), waterPos)) {
            return fail("the ice did not melt into a water source in the hole");
        }
        return TaskStatus.RUNNING;
    }

    private TaskStatus pourLava(TaskContext c, BlockPos anchor, BlockPos lavaPos) {
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        TaskStatus movement = moveToStand(c, anchor, lavaPos.getX() - anchor.getX());
        if (movement != null) return movement;
        if (!companion.hands().canInteract(lavaPos) || PlaceGuard.protects(c, lavaPos)) {
            return fail("the generator lava cell is " + ProtectionText.describe(c, lavaPos));
        }
        if (!withinReach(companion, lavaPos)) {
            return fail("I can't reach the lava cell at " + coords(lavaPos));
        }
        BlockState current = level.getBlockState(lavaPos);
        if (!current.isAir() && !current.canBeReplaced()) {
            return fail("the lava cell at " + coords(lavaPos) + " is occupied by " + blockName(current));
        }
        if (carriedCount(c, LAVA_BUCKET) == 0) {
            return fail(refusal(CobbleGenPlan.Refusal.MISSING_LAVA));
        }
        int emptyBefore = InventoryOps.count(companion.inventory(), EMPTY_BUCKET);
        ItemStack bucket = takeOne(c, companion, LAVA_BUCKET);
        if (bucket.isEmpty()) return fail(refusal(CobbleGenPlan.Refusal.MISSING_LAVA));
        companion.hands().useItem(bucket, Vec3.atCenterOf(lavaPos));
        if (!lavaSource(level, lavaPos)) {
            return fail("the lava bucket did not pour into the trench at " + coords(lavaPos));
        }
        if (InventoryOps.count(companion.inventory(), EMPTY_BUCKET) < emptyBefore + 1) {
            return fail("the empty lava bucket did not return to the bag");
        }
        waitTicks = 0;
        return null;
    }

    /** Breaks a cover plant or ground block over time; null when the block is gone. */
    private TaskStatus breakVegetationOrBlock(TaskContext c, BlockPos pos, boolean vegetation) {
        if (activeBreak == null || !pos.equals(activeBreakPos) || vegetation != activeBreakVegetation) {
            if (activeBreak != null) activeBreak.stop(c);
            activeBreakPos = pos;
            activeBreakVegetation = vegetation;
            activeBreak = new BreakAction(pos);
        }
        BreakAction.State state = activeBreak.tick(
                c,
                vegetation
                        ? s -> clearableVegetation(s) || NaturalBlocks.isNatural(s)
                        : s -> solid(s) && (NaturalBlocks.isNatural(s) || s.is(Blocks.COBBLESTONE)));
        return switch (state) {
            case WORKING -> TaskStatus.RUNNING;
            case BROKEN, GONE -> {
                activeBreak.stop(c);
                activeBreak = null;
                activeBreakPos = null;
                yield null;
            }
            case BLOCKED -> {
                String reason = activeBreak.refusal() != null
                        ? activeBreak.refusal().describe()
                        : coords(pos) + " could not be broken";
                activeBreak.stop(c);
                activeBreak = null;
                activeBreakPos = null;
                yield fail(reason);
            }
        };
    }

    /** Moves to the safe standing cell beside the chosen x column; null once standing there. */
    private TaskStatus moveToStand(TaskContext c, BlockPos anchor, int dx) {
        BlockPos stand = anchor.offset(Math.clamp(dx, 0, 5), 0, 1);
        Vec3 target = Vec3.atBottomCenterOf(stand);
        if (c.companion().position().distanceTo(target) <= 0.3) {
            if (mover != null) {
                mover.stop(c);
                mover = null;
                moveTarget = null;
            }
            return null;
        }
        if (mover == null || moveTarget == null || moveTarget.distanceToSqr(target) > 0.04) {
            if (mover != null) mover.stop(c);
            mover = new MoveHelper(1.0, 0.3, false);
            moveTarget = target;
        }
        MoveHelper.State state = mover.tick(c, target);
        return switch (state) {
            case MOVING -> TaskStatus.RUNNING;
            case ARRIVED -> {
                mover.stop(c);
                mover = null;
                moveTarget = null;
                yield null;
            }
            case STUCK -> {
                mover.stop(c);
                mover = null;
                moveTarget = null;
                yield fail("I can't reach the generator site");
            }
        };
    }

    private boolean withinReach(CompanionEntity companion, BlockPos pos) {
        return companion.getEyePosition().distanceTo(Vec3.atCenterOf(pos)) <= Reach.DISTANCE;
    }

    private ItemStack takeOneWall(TaskContext c, CompanionEntity companion) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!isWallItem(stack)) continue;
            ItemStack one = stack.copyWithCount(1);
            stack.shrink(1);
            if (stack.isEmpty()) companion.inventory().setItem(slot, ItemStack.EMPTY);
            companion.inventory().setChanged();
            return one;
        }
        return ItemStack.EMPTY;
    }

    private ItemStack takeOne(TaskContext c, CompanionEntity companion, ItemMatcher matcher) {
        List<ItemStack> removed = InventoryOps.remove(companion.inventory(), matcher, 1);
        return removed.isEmpty() ? ItemStack.EMPTY : removed.getFirst();
    }

    private static boolean isWallItem(ItemStack stack) {
        if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem item)) return false;
        BlockState state = item.getBlock().defaultBlockState();
        if (state.is(Blocks.ICE) || state.is(Blocks.PACKED_ICE) || state.is(Blocks.BLUE_ICE)) return false;
        return solid(state) && !state.hasBlockEntity();
    }

    private static boolean isWall(BlockState state) {
        return solid(state);
    }

    private static boolean solid(BlockState state) {
        return !state.isAir() && !state.canBeReplaced() && state.getFluidState().isEmpty();
    }

    private static boolean clearableVegetation(BlockState state) {
        return !state.isAir() && state.getFluidState().isEmpty() && NaturalBlocks.isNatural(state) && !solid(state);
    }

    private static boolean waterSource(ServerLevel level, BlockPos pos) {
        FluidState fluid = level.getFluidState(pos);
        return fluid.getType().isSame(Fluids.WATER) && fluid.isSource();
    }

    private static boolean waterOrIce(ServerLevel level, BlockPos pos) {
        return waterSource(level, pos) || level.getBlockState(pos).is(Blocks.ICE);
    }

    private static boolean iceInBasin(ServerLevel level, BlockPos pos) {
        return level.getBlockState(pos).is(Blocks.ICE);
    }

    private static boolean lavaSource(ServerLevel level, BlockPos pos) {
        FluidState fluid = level.getFluidState(pos);
        return fluid.getType().isSame(Fluids.LAVA) && fluid.isSource();
    }

    private static BlockPos pos(BlockPos anchor, CobbleGenPlan.Role role) {
        for (CobbleGenPlan.Cell cell : CobbleGenPlan.layout().cells()) {
            if (cell.role() == role) return anchor.offset(cell.x(), cell.y(), cell.z());
        }
        throw new IllegalStateException("missing plan role " + role);
    }

    private static int carriedCount(TaskContext c, ItemMatcher matcher) {
        return InventoryOps.count(c.companion().inventory(), matcher);
    }

    private static boolean hasPickaxe(CompanionEntity companion) {
        if (companion.getMainHandItem().is(ItemTags.PICKAXES)) return true;
        if (companion.getOffhandItem().is(ItemTags.PICKAXES)) return true;
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            if (companion.inventory().getItem(slot).is(ItemTags.PICKAXES)) return true;
        }
        return false;
    }

    private static ItemMatcher matcher(String id) {
        return ItemMatcher.parse(id).orElseThrow();
    }

    private static String blockName(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    private static String refusal(CobbleGenPlan.Refusal reason) {
        return switch (reason) {
            case NETHER -> "I can't build a cobblestone generator in the Nether";
            case NOT_FLAT -> "the ground here is not flat enough for a cobblestone generator";
            case WATER_AT_SITE -> "there is already water at the cobblestone generator site";
            case PROTECTED_OR_FOREIGN -> "the cobblestone generator site is protected or has foreign blocks";
            case MISSING_LAVA -> "I don't have a lava bucket for the cobblestone generator";
            case MISSING_WATER_OR_ICE -> "I don't have a water bucket or ice for the cobblestone generator";
            case MISSING_WALLS -> "I don't have 4 solid blocks for the cobblestone generator walls";
            case MISSING_TOOL -> "I need a pickaxe to dig the cobblestone generator channel and hole";
            case SITE_BUSY -> "something is standing on the cobblestone generator site";
        };
    }

    private TaskStatus fail(String reason) {
        summary = reason;
        return TaskStatus.FAILED;
    }

    @Override
    public void stop(TaskContext c) {
        if (activeBreak != null) {
            activeBreak.stop(c);
            activeBreak = null;
            activeBreakPos = null;
        }
        if (mover != null) {
            mover.stop(c);
            mover = null;
            moveTarget = null;
        }
    }

    @Override
    public String saveData() {
        if (siteGround == null) return null;
        return siteGround.getX() + "|" + siteGround.getY() + "|" + siteGround.getZ() + "|" + target + "|" + collected
                + "|" + dimension;
    }

    @Override
    public String describe() {
        return siteGround == null
                ? "building a cobblestone generator nearby"
                : "building a cobblestone generator at " + coords(siteGround);
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
