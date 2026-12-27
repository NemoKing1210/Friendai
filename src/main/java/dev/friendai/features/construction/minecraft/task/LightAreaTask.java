package dev.friendai.features.construction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.Approach;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.LightLayer;

/** Places torches from the inventory in dark spots around where the task started. */
public final class LightAreaTask implements Task {
    public static final int MAX_TORCHES = 64;
    public static final int DARK_BELOW = 8;
    public static final int WAIT_TICKS = 5;
    /** Cells one tick may inspect while looking for the next dark spot, so a wide area never stalls one tick. */
    public static final int SCAN_CELLS_PER_TICK = 512;

    private final int radius;
    private final ItemMatcher torch;
    private final BlockPos requestedOrigin;
    private final int maxLights;
    private final List<BlockPos> placed = new ArrayList<>();
    private final Set<BlockPos> skipped = new HashSet<>();
    private BlockPos origin;
    private BlockPos spot;
    private Approach approach;
    private int waitTicks;
    private String summary = "";
    private boolean scanning;
    private int scanDx;
    private int scanDz;
    private int scanDy;
    private BlockPos scanBest;
    private double scanBestDistance;

    public LightAreaTask(int radius) {
        this(radius, null, ItemMatcher.parse("minecraft:torch").orElseThrow(), MAX_TORCHES);
    }

    public LightAreaTask(int radius, BlockPos requestedOrigin, ItemMatcher light, int maxLights) {
        this.radius = Math.clamp(radius, 1, 16);
        this.requestedOrigin = requestedOrigin;
        this.torch = light;
        this.maxLights = Math.clamp(maxLights, 1, MAX_TORCHES);
    }

    @Override
    public String type() {
        return "light_area";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (origin == null) {
            origin = requestedOrigin != null ? requestedOrigin : c.companion().blockPosition();
        }
        if (waitTicks > 0) {
            waitTicks--;
            return TaskStatus.RUNNING;
        }
        if (approach != null) {
            return act(c);
        }
        Optional<BlockPos> next = findDarkSpot(c);
        if (scanning) {
            return TaskStatus.RUNNING;
        }
        if (next.isEmpty()) {
            if (!skipped.isEmpty()) {
                summary = placed.isEmpty()
                        ? "couldn't reach or place any torch within " + radius + " blocks"
                        : "placed " + placed.size() + " torches; skipped " + skipped.size()
                                + " dark spots I couldn't reach or place on";
                return placed.isEmpty() ? TaskStatus.FAILED : TaskStatus.SUCCESS;
            }
            summary = placed.isEmpty()
                    ? "no dark spots within " + radius + " blocks, so no torch was placed: the area is already lit; "
                            + "to put a torch at a chosen spot anyway, use place_block with minecraft:torch"
                    : "placed " + placed.size() + " torches; no dark spots left within " + radius + " blocks";
            return TaskStatus.SUCCESS;
        }
        if (placed.size() >= maxLights) {
            summary = "placed " + maxLights + " lights (the maximum for one task)";
            return TaskStatus.SUCCESS;
        }
        if (torchesHeld(c.companion()) == 0) {
            summary = placed.isEmpty()
                    ? "I don't have minecraft:torch"
                    : "placed " + placed.size() + " torches, then ran out of torches";
            return placed.isEmpty() ? TaskStatus.FAILED : TaskStatus.SUCCESS;
        }
        spot = next.get();
        approach = new Approach(spot);
        return TaskStatus.RUNNING;
    }

    private TaskStatus act(TaskContext c) {
        var companion = c.companion();
        switch (approach.tick(c)) {
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case UNREACHABLE -> {
                return skip();
            }
            case IN_REACH -> {}
        }
        if (!companion.hands().canInteract(spot) || PlaceGuard.protects(c, spot)) {
            return skip();
        }
        if (!companion.placement().ready()) {
            return TaskStatus.RUNNING;
        }
        ItemStack taken = takeTorch(c);
        if (taken.isEmpty()) {
            approach = null;
            summary = placed.isEmpty()
                    ? "I don't have minecraft:torch"
                    : "placed " + placed.size() + " torches, then ran out of torches";
            return placed.isEmpty() ? TaskStatus.FAILED : TaskStatus.SUCCESS;
        }
        companion.hands().place(taken, spot.below(), Direction.UP);
        if (!(taken.getItem() instanceof BlockItem placedBlock)
                || !c.level().getBlockState(spot).is(placedBlock.getBlock())) {
            skipped.add(spot);
        } else {
            placed.add(spot);
        }
        approach = null;
        spot = null;
        waitTicks = WAIT_TICKS;
        return TaskStatus.RUNNING;
    }

    private int torchesHeld(CompanionEntity companion) {
        int held = InventoryOps.count(companion.inventory(), torch);
        ItemStack mainHand = companion.getMainHandItem();
        return torch.test(mainHand) ? held + mainHand.getCount() : held;
    }

    private ItemStack takeTorch(TaskContext c) {
        List<ItemStack> removed = InventoryOps.remove(c.companion().inventory(), torch, 1);
        if (!removed.isEmpty()) {
            return removed.get(0);
        }
        ItemStack mainHand = c.companion().getMainHandItem();
        return torch.test(mainHand) ? mainHand.split(1) : ItemStack.EMPTY;
    }

    private TaskStatus skip() {
        skipped.add(spot);
        approach = null;
        spot = null;
        return TaskStatus.RUNNING;
    }

    /**
     * Finds the nearest dark torch site around the origin, inspecting at most {@link #SCAN_CELLS_PER_TICK} cells
     * per tick. Returns null while the scan is still running (the caller keeps ticking), and the nearest spot or
     * empty once the bounded scan has finished.
     */
    private Optional<BlockPos> findDarkSpot(TaskContext c) {
        BlockPos from = c.companion().blockPosition();
        if (!scanning) {
            scanning = true;
            scanDx = -radius;
            scanDz = -radius;
            scanDy = -2;
            scanBest = null;
            scanBestDistance = Double.MAX_VALUE;
        }
        for (int steps = 0; scanning && steps < SCAN_CELLS_PER_TICK; steps++) {
            BlockPos pos = origin.offset(scanDx, scanDy, scanDz);
            if (!skipped.contains(pos) && !pos.equals(from) && isDarkTorchSite(c.level(), pos)) {
                double distance = from.distSqr(pos);
                if (distance < scanBestDistance) {
                    scanBestDistance = distance;
                    scanBest = pos;
                }
            }
            if (++scanDy > 2) {
                scanDy = -2;
                if (++scanDz > radius) {
                    scanDz = -radius;
                    if (++scanDx > radius) {
                        scanning = false;
                    }
                }
            }
        }
        if (scanning) return Optional.empty();
        BlockPos found = scanBest;
        scanBest = null;
        return Optional.ofNullable(found);
    }

    public static boolean isDarkTorchSite(ServerLevel level, BlockPos pos) {
        return level.hasChunkAt(pos)
                && level.getBlockState(pos).isAir()
                && level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), Direction.UP)
                && level.getBrightness(LightLayer.BLOCK, pos) < DARK_BELOW
                && level.getBrightness(LightLayer.SKY, pos) == 0;
    }

    @Override
    public void stop(TaskContext c) {
        if (approach != null) {
            approach.stop(c);
        }
    }

    @Override
    public String describe() {
        return "lighting up the area within " + radius + " blocks";
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
