package dev.friendai.features.farming.minecraft.task;

import dev.friendai.debug.DebugTarget;
import dev.friendai.debug.WorkSet;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.farming.FarmReport;
import dev.friendai.features.farming.minecraft.Crops;
import dev.friendai.features.farming.minecraft.FarmPass;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.interact.ContainerAccess;
import dev.friendai.world.movement.Approach;
import dev.friendai.world.movement.MoveHelper;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/** Stays at a farm, harvests every period, and stores the harvest in a nearby chest until stopped. */
public final class TendFarmTask implements Task {
    private static final int DEFAULT_PERIOD = 1200;
    private static final int STORE_RADIUS = 16;
    /** A chest farther than this is not walked to inside one waiting period; the harvest stays in the bag. */
    private static final int STORE_TICKS = 200;

    private static final double STAY_DISTANCE = 3.0;

    private final BlockPos center;
    private final int radius;
    private final int period;

    private final MoveHelper mover = new MoveHelper(1.0, 1.0);
    private FarmPass pass;
    private boolean storePending;
    private BlockPos storeChest;
    private Approach storeApproach;
    /** Bounded reachable storage candidates for the current harvest; the first that refuses falls through to the next. */
    private java.util.List<BlockPos> storeCandidates = java.util.List.of();

    private int storeIndex;
    private int storeTicks;
    private int waitTicks;
    private FarmReport lastReport;
    private String summary = "";
    private boolean fullNotified;
    private boolean noChestNotified;
    private boolean seedsNotified;

    public TendFarmTask(BlockPos center, int radius) {
        this(center, radius, DEFAULT_PERIOD);
    }

    /** @param period ticks between passes; tests use a short period */
    public TendFarmTask(BlockPos center, int radius, int period) {
        this.center = center;
        this.radius = radius;
        this.period = period;
    }

    @Override
    public boolean ownsDropCollection() {
        return true;
    }

    @Override
    public String type() {
        return "tend_farm";
    }

    @Override
    public void start(TaskContext c) {
        // The plot comes from the constructor; tending has nothing else to read when it starts.
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (pass != null) {
            if (pass.tick(c)) {
                lastReport = pass.report();
                pass = null;
                waitTicks = period;
                beginStore();
                updateSeedNotice(c);
            }
            return TaskStatus.RUNNING;
        }
        if (storePending) {
            storeStep(c);
            if (!storePending) {
                stayNear(c);
                return TaskStatus.RUNNING;
            }
            storeTicks++;
            if (storeTicks > STORE_TICKS) {
                // A chest this companion cannot reach in time keeps the harvest in the bag for the next pass.
                stopStore(c);
                storePending = false;
            }
            return TaskStatus.RUNNING;
        }
        if (waitTicks > 0) {
            waitTicks--;
            stayNear(c);
            return TaskStatus.RUNNING;
        }
        pass = new FarmPass(center, radius, null, false);
        return TaskStatus.RUNNING;
    }

    @Override
    public void stop(TaskContext c) {
        mover.stop(c);
        if (pass != null) {
            pass.stop(c);
        }
        stopStore(c);
        storePending = false;
        c.companion().getNavigation().stop();
    }

    @Override
    public String describe() {
        return "tending the farm at " + coords() + " (radius " + radius + ")";
    }

    @Override
    public java.util.List<DebugTarget> debugTargets() {
        return pass == null ? java.util.List.of() : pass.debugTargets();
    }

    @Override
    public java.util.List<BlockPos> workClaims() {
        return pass == null ? java.util.List.of() : pass.workClaims();
    }

    @Override
    public java.util.List<WorkSet> debugWorkSets() {
        return pass == null ? java.util.List.of() : pass.debugWorkSets();
    }

    @Override
    public String resultSummary() {
        return summary.isEmpty() ? "stopped tending the farm at " + coords() : summary;
    }

    @Override
    public boolean hasTimeout() {
        return false;
    }

    @Override
    public String saveData() {
        return coords().replace(' ', ',') + "," + radius;
    }

    private void stayNear(TaskContext c) {
        Vec3 at = Vec3.atCenterOf(center);
        if (c.companion().position().distanceToSqr(at) > STAY_DISTANCE * STAY_DISTANCE) {
            mover.tick(c, at);
        } else {
            c.companion().getNavigation().stop();
        }
    }

    private void beginStore() {
        storePending = true;
        storeTicks = 0;
        storeChest = null;
        storeApproach = null;
        storeCandidates = java.util.List.of();
        storeIndex = 0;
    }

    private void stopStore(TaskContext c) {
        if (storeApproach != null) {
            storeApproach.stop(c);
            storeApproach = null;
        }
        storeChest = null;
    }

    /**
     * One tick of the trip to the farm chest: chooses a real storage block the companion may open, walks into reach of
     * it through the ordinary approach route, and only then deposits. A chest out of reach, locked or of a kind that
     * is not storage is never filled from a distance.
     */
    private void storeStep(TaskContext c) {
        CompanionEntity companion = c.companion();
        Map<Item, Integer> totals = farmOutputs(companion);
        if (storeChest == null) {
            BlockPos chosen = null;
            for (BlockPos pos : ContainerAccess.all(c.level(), companion.blockPosition(), STORE_RADIUS)) {
                if (companion.hands().mayReadStorage(pos)) {
                    chosen = pos;
                    break;
                }
            }
            if (chosen == null) {
                if (!totals.isEmpty()) {
                    notice(c, noChestNotified, "no chest near the farm at " + coords() + "; keeping the harvest");
                    noChestNotified = true;
                } else {
                    noChestNotified = false;
                }
                storePending = false;
                return;
            }
            noChestNotified = false;
            if (totals.isEmpty()) {
                fullNotified = false;
                storePending = false;
                return;
            }
            storeChest = chosen;
            storeApproach = new Approach(chosen);
        }
        if (storeApproach != null) {
            switch (storeApproach.tick(c)) {
                case MOVING -> {
                    return;
                }
                case UNREACHABLE -> {
                    stopStore(c);
                    storePending = false;
                    if (!totals.isEmpty()) {
                        notice(
                                c,
                                noChestNotified,
                                "no reachable chest near the farm at " + coords() + "; keeping the harvest");
                        noChestNotified = true;
                    }
                    return;
                }
                case IN_REACH -> {}
            }
            storeApproach.stop(c);
            storeApproach = null;
        }
        BlockPos selectedChest = storeChest;
        if (selectedChest == null) {
            storePending = false;
            return;
        }
        if (!companion.hands().mayReadStorage(selectedChest)) {
            advanceStoreCandidate(c);
            return;
        }
        Optional<Container> chest = ContainerAccess.at(c.level(), selectedChest);
        if (chest.isEmpty()) {
            advanceStoreCandidate(c);
            return;
        }
        totals = farmOutputs(companion);
        if (totals.isEmpty()) {
            fullNotified = false;
            stopStore(c);
            storePending = false;
            return;
        }
        chest.get().startOpen(companion.hands().player());

        int attempted = 0;
        int moved = 0;
        for (Map.Entry<Item, Integer> entry : totals.entrySet()) {
            Item item = entry.getKey();
            int keep = Crops.isPlantableSeed(item) ? new ItemStack(item).getMaxStackSize() : 0;
            int storeable = Math.max(0, entry.getValue() - keep);
            if (storeable == 0) {
                continue;
            }
            attempted += storeable;
            for (int slot = 0; slot < companion.inventory().getContainerSize() && storeable > 0; slot++) {
                ItemStack stack = companion.inventory().getItem(slot);
                if (!stack.is(item) || stack.isEmpty()) {
                    continue;
                }
                int take = Math.min(storeable, stack.getCount());
                ItemStack leftover = ContainerAccess.insert(chest.get(), stack.copyWithCount(take));
                int inserted = take - leftover.getCount();
                if (inserted > 0) {
                    stack.shrink(inserted);
                    if (stack.isEmpty()) {
                        companion.inventory().setItem(slot, ItemStack.EMPTY);
                    }
                    moved += inserted;
                    storeable -= inserted;
                }
            }
        }
        companion.inventory().setChanged();
        chest.get().setChanged();
        ContainerAccess.recordContents(c, selectedChest, chest.get());
        chest.get().stopOpen(companion.hands().player());
        if (hasStoreable(companion)) {
            // This chest could not take the whole harvest: keep the surplus in the bag and try the next candidate.
            advanceStoreCandidate(c);
            return;
        }
        if (moved > 0) {
            fullNotified = false;
            summary = "harvested " + moved + " items and stored them near the farm at " + coords();
        }
        stopStore(c);
        storePending = false;
    }

    /** Moves to the next bounded storage candidate, or settles with the remaining harvest in the bag. */
    private void advanceStoreCandidate(TaskContext c) {
        stopStore(c);
        storeIndex++;
        if (storeIndex >= storeCandidates.size()) {
            finishStoreAttempts(c);
        }
    }

    private void finishStoreAttempts(TaskContext c) {
        if (hasStoreable(c.companion())) {
            notice(c, fullNotified, "the chests near the farm at " + coords() + " could not take the harvest");
            fullNotified = true;
        }
        stopStore(c);
        storePending = false;
    }

    private static boolean hasStoreable(CompanionEntity companion) {
        for (Map.Entry<Item, Integer> entry : farmOutputs(companion).entrySet()) {
            int keep = Crops.isPlantableSeed(entry.getKey()) ? new ItemStack(entry.getKey()).getMaxStackSize() : 0;
            if (entry.getValue() > keep) return true;
        }
        return false;
    }

    private static Map<Item, Integer> farmOutputs(CompanionEntity companion) {
        Map<Item, Integer> totals = new LinkedHashMap<>();
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && isFarmOutput(stack.getItem())) {
                totals.merge(stack.getItem(), stack.getCount(), Integer::sum);
            }
        }
        return totals;
    }

    private static boolean isFarmOutput(Item item) {
        return Crops.isPlantableSeed(item)
                || item == Items.WHEAT
                || item == Items.MELON_SLICE
                || item == Items.PUMPKIN
                || item == Items.SUGAR_CANE
                || item == Items.SWEET_BERRIES
                || item == Items.BEETROOT;
    }

    private void updateSeedNotice(TaskContext c) {
        boolean outOfSeeds = lastReport != null && lastReport.noSeeds() > 0;
        if (outOfSeeds) {
            StringBuilder need = new StringBuilder();
            lastReport
                    .seedShortfall()
                    .forEach((item, count) -> need.append(need.isEmpty() ? "" : ", ")
                            .append("need ")
                            .append(count)
                            .append(' ')
                            .append(item));
            notice(
                    c,
                    seedsNotified,
                    "I'm out of seeds for the farm at " + coords() + (need.isEmpty() ? "" : " (" + need + ")"));
            seedsNotified = true;
        } else {
            seedsNotified = false;
        }
    }

    private void notice(TaskContext c, boolean alreadySent, String text) {
        if (!alreadySent) {
            c.notice(text);
        }
    }

    private String coords() {
        return center.getX() + " " + center.getY() + " " + center.getZ();
    }
}
