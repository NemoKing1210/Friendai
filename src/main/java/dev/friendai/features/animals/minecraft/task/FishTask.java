package dev.friendai.features.animals.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.world.movement.Approach;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** Fishes at nearby open water with a real rod, bobber, bite and retrieved vanilla loot. */
public final class FishTask implements Task {
    public static final String TYPE = "fish";
    private static final int RADIUS = 16;
    private static final int COLLECT_RADIUS = 16;

    private enum Phase {
        CAST,
        WAIT,
        COLLECT
    }

    private final int count;
    private final @Nullable IntSupplier waitSource;
    private final Map<String, Integer> caught = new LinkedHashMap<>();
    private Vec3 origin;
    private boolean preflightDone;
    private boolean failed;
    private boolean finished;
    private String summary = "";
    private BlockPos water;
    private Approach approach;
    private Phase phase = Phase.CAST;
    private int remainingWait = -1;
    private int caughtCount;
    private boolean rodBroke;
    private int rodSlot = -1;
    private @Nullable DropCollector collector;

    public FishTask(int count) {
        this(count, null);
    }

    /** @param waitSource ticks to wait per catch before a deterministic bite; tests pass a fixed value */
    public FishTask(int count, @Nullable IntSupplier waitSource) {
        this.count = count;
        this.waitSource = waitSource;
    }

    private FishTask(int count, int alreadyCaught, boolean resumed) {
        this.count = count;
        this.waitSource = null;
        this.caughtCount = alreadyCaught;
    }

    static FishTask resumed(int count, int alreadyCaught) {
        return new FishTask(count, alreadyCaught, true);
    }

    int requestedCount() {
        return count;
    }

    int caughtSoFar() {
        return caughtCount;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public void start(TaskContext c) {
        origin = c.companion().position();
        phase = Phase.CAST;
        remainingWait = -1;
        collector = null;
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (failed) {
            return TaskStatus.FAILED;
        }
        if (finished) {
            return TaskStatus.SUCCESS;
        }
        if (!preflightDone) {
            preflightDone = true;
            if (findRodSlot(c.companion()) < 0) {
                summary = "I have no minecraft:fishing_rod";
                failed = true;
                return TaskStatus.FAILED;
            }
            WaterSpot spot = findWater(c.level());
            if (spot == null) {
                summary = "no open water nearby";
                failed = true;
                return TaskStatus.FAILED;
            }
            water = spot.water();
            approach = new Approach(spot.stand());
        }
        if (phase != Phase.COLLECT && caughtCount >= count) {
            return finish();
        }
        return switch (phase) {
            case COLLECT -> tickCollecting(c);
            case CAST -> tickCast(c);
            case WAIT -> tickWaiting(c);
        };
    }

    private TaskStatus tickCast(TaskContext c) {
        Approach.State state = approach.tick(c);
        if (state == Approach.State.MOVING) {
            return TaskStatus.RUNNING;
        }
        if (state == Approach.State.UNREACHABLE) {
            return stop(c, "can't reach the water at " + coords(water), false);
        }
        if (!liveWater(c.level(), water)) {
            return stop(c, "the water is no longer there", false);
        }
        rodSlot = findRodSlot(c.companion());
        if (rodSlot < 0) {
            return stop(c, "I have no minecraft:fishing_rod", false);
        }
        CompanionEntity companion = c.companion();
        ItemStack rod = companion.inventory().getItem(rodSlot).copyWithCount(1);
        Vec3 aim = Vec3.atCenterOf(water).add(0.0, 0.8, 0.0);
        if (!companion.hands().castFishingRod(rod, aim)) {
            return stop(c, "could not cast the fishing rod into the water", false);
        }
        remainingWait = waitSource == null ? -1 : Math.max(1, waitSource.getAsInt());
        phase = Phase.WAIT;
        return TaskStatus.RUNNING;
    }

    private TaskStatus tickWaiting(TaskContext c) {
        CompanionEntity companion = c.companion();
        FishingHook hook = companion.hands().fishingHook();
        if (hook == null) {
            return stop(c, "the fishing hook disappeared before the catch", true);
        }
        if (!liveWater(c.level(), water)) {
            return stop(c, "the water is no longer there", true);
        }
        boolean inWater = c.level().getFluidState(hook.blockPosition()).is(FluidTags.WATER);
        if (!inWater) {
            if (hook.onGround() && remainingWait < 0) {
                return stop(c, "the fishing hook missed the water", true);
            }
            if (hook.onGround() && waitSource != null && remainingWait > 0) {
                // Tests use a short fixed wait; a hook that landed on ground has still missed the live water.
                return stop(c, "the fishing hook missed the water", true);
            }
            return TaskStatus.RUNNING;
        }
        if (waitSource != null) {
            if (remainingWait > 0) {
                remainingWait--;
                return TaskStatus.RUNNING;
            }
            companion.hands().lureFishingBite();
        } else if (companion.hands().fishingNibble() <= 0) {
            return TaskStatus.RUNNING;
        }
        return reel(c, companion, hook);
    }

    private TaskStatus reel(TaskContext c, CompanionEntity companion, FishingHook hook) {
        Vec3 hookPosition = hook.position();
        Set<UUID> before = nearbyItemIds(c.level(), hookPosition);
        var reel = companion.hands().reelFishingRod();
        if (!reel.retrieved()) {
            return stop(c, "could not reel the fishing rod", false);
        }
        applyRodWear(companion, reel.rod());
        Set<UUID> spawned = new HashSet<>(nearbyItemIds(c.level(), hookPosition));
        spawned.removeAll(before);
        if (spawned.isEmpty()) {
            return stop(c, "the catch dropped nothing", false);
        }
        caughtCount++;
        collector = new DropCollector(hookPosition, COLLECT_RADIUS, null, spawned);
        phase = Phase.COLLECT;
        return TaskStatus.RUNNING;
    }

    private TaskStatus tickCollecting(TaskContext c) {
        if (collector == null) {
            phase = Phase.CAST;
            return TaskStatus.RUNNING;
        }
        DropCollector.State state = collector.tick(c);
        if (state == DropCollector.State.COLLECTING) {
            return TaskStatus.RUNNING;
        }
        for (ItemStack stack : collector.collectedStacks()) {
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            caught.merge(id, stack.getCount(), Integer::sum);
        }
        int collected = collector.collected();
        collector = null;
        phase = Phase.CAST;
        if (collected == 0) {
            return stop(c, "could not pick up the catch", false);
        }
        if (rodBroke || caughtCount >= count) {
            return finish();
        }
        return TaskStatus.RUNNING;
    }

    private void applyRodWear(CompanionEntity companion, ItemStack remainder) {
        int slot = rodSlot >= 0
                        && rodSlot < companion.inventory().getContainerSize()
                        && companion.inventory().getItem(rodSlot).is(Items.FISHING_ROD)
                ? rodSlot
                : findRodSlot(companion);
        if (remainder == null || remainder.isEmpty()) {
            if (slot >= 0) {
                companion.inventory().setItem(slot, ItemStack.EMPTY);
                companion.inventory().setChanged();
            }
            rodBroke = true;
            return;
        }
        if (slot >= 0) {
            companion.inventory().setItem(slot, remainder);
            companion.inventory().setChanged();
        } else {
            InventoryOps.insertOrDrop(companion, remainder);
        }
    }

    private static Set<UUID> nearbyItemIds(ServerLevel level, Vec3 around) {
        Set<UUID> ids = new HashSet<>();
        for (ItemEntity entity :
                level.getEntitiesOfClass(ItemEntity.class, new AABB(around, around).inflate(COLLECT_RADIUS))) {
            if (entity.isAlive() && !entity.isRemoved()) ids.add(entity.getUUID());
        }
        return ids;
    }

    private static boolean liveWater(ServerLevel level, BlockPos pos) {
        return level.getFluidState(pos).isSource() && level.getFluidState(pos).is(FluidTags.WATER);
    }

    private TaskStatus stop(TaskContext c, String reason, boolean abortCast) {
        if (abortCast && c.companion() != null) {
            c.companion().hands().abortFishingRod();
        }
        if (collector != null) {
            collector.stop(c);
            collector = null;
        }
        summary = caughtCount > 0 ? "caught " + caughtCount + "; " + reason : reason;
        failed = true;
        return TaskStatus.FAILED;
    }

    @Override
    public void stop(TaskContext c) {
        c.companion().getNavigation().stop();
        c.companion().hands().abortFishingRod();
        if (collector != null) {
            collector.stop(c);
            collector = null;
        }
    }

    @Override
    public String describe() {
        return "fishing";
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public String saveData() {
        return developedProgress();
    }

    private String developedProgress() {
        return FishCheckpoints.encode(this);
    }

    private TaskStatus finish() {
        finished = true;
        StringBuilder text = new StringBuilder("caught ").append(caughtCount);
        if (!caught.isEmpty()) {
            text.append(": ");
            boolean first = true;
            for (Map.Entry<String, Integer> entry : caught.entrySet()) {
                if (!first) {
                    text.append(", ");
                }
                text.append(entry.getValue()).append(' ').append(entry.getKey());
                first = false;
            }
        }
        if (rodBroke) {
            text.append("; my fishing rod broke after ").append(caughtCount).append(" catches");
            if (caughtCount == 0) {
                summary = text.toString();
                failed = true;
                return TaskStatus.FAILED;
            }
        }
        summary = text.toString();
        return TaskStatus.SUCCESS;
    }

    private static int findRodSlot(CompanionEntity companion) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            if (companion.inventory().getItem(slot).is(Items.FISHING_ROD)) {
                return slot;
            }
        }
        return -1;
    }

    private WaterSpot findWater(ServerLevel level) {
        BlockPos originPos = BlockPos.containing(origin);
        BlockPos bestWater = null;
        BlockPos bestStand = null;
        double bestDistance = Double.MAX_VALUE;
        for (int dx = -RADIUS; dx <= RADIUS; dx++) {
            for (int dz = -RADIUS; dz <= RADIUS; dz++) {
                if (dx * dx + dz * dz > RADIUS * RADIUS) {
                    continue;
                }
                for (int dy = -4; dy <= 4; dy++) {
                    BlockPos pos = originPos.offset(dx, dy, dz);
                    if (!openWater(level, pos)) {
                        continue;
                    }
                    double distance = Vec3.atCenterOf(pos).distanceToSqr(origin);
                    if (distance >= bestDistance) {
                        continue;
                    }
                    BlockPos stand = standNear(level, pos);
                    if (stand == null) {
                        continue;
                    }
                    bestDistance = distance;
                    bestWater = pos.immutable();
                    bestStand = stand;
                }
            }
        }
        return bestWater == null ? null : new WaterSpot(bestWater, bestStand);
    }

    private static boolean openWater(ServerLevel level, BlockPos pos) {
        if (!level.getFluidState(pos).isSource() || !level.getFluidState(pos).is(FluidTags.WATER)) {
            return false;
        }
        if (!level.getBlockState(pos.above()).isAir()) {
            return false;
        }
        return water(level, pos)
                        && water(level, pos.east())
                        && water(level, pos.south())
                        && water(level, pos.east().south())
                || water(level, pos)
                        && water(level, pos.west())
                        && water(level, pos.south())
                        && water(level, pos.west().south())
                || water(level, pos)
                        && water(level, pos.east())
                        && water(level, pos.north())
                        && water(level, pos.east().north())
                || water(level, pos)
                        && water(level, pos.west())
                        && water(level, pos.north())
                        && water(level, pos.west().north());
    }

    private static boolean water(ServerLevel level, BlockPos pos) {
        return level.getFluidState(pos).isSource() && level.getFluidState(pos).is(FluidTags.WATER);
    }

    private static @Nullable BlockPos standNear(ServerLevel level, BlockPos water) {
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                BlockPos solid = water.offset(dx, 0, dz);
                if (water(level, solid)
                        || level.getBlockState(solid)
                                .getCollisionShape(level, solid)
                                .isEmpty()) {
                    continue;
                }
                BlockPos stand = solid.above();
                if (!level.getBlockState(stand).isAir()
                        || !level.getBlockState(stand.above()).isAir()) {
                    continue;
                }
                double distance = Vec3.atCenterOf(stand).distanceToSqr(Vec3.atCenterOf(water));
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = stand;
                }
            }
        }
        return best;
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    private record WaterSpot(BlockPos water, BlockPos stand) {}
}
