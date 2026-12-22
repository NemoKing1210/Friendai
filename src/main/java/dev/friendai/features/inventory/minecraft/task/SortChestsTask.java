package dev.friendai.features.inventory.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.storage.ChestSortGroups;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.interact.ContainerAccess;
import dev.friendai.task.interact.ContainerSession;
import dev.friendai.task.interact.ContainerTransfer;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Sorts nearby ordinary chests and barrels by kind through real container interactions. It discovers at most
 * {@link ChestSortGroups#MAX_CONTAINERS} accessible containers, snapshots them by opening each through a
 * {@link ContainerSession}, plans deterministic moves with {@link ChestSortGroups#plan}, and transfers each move by
 * withdrawing receipts from the source and inserting only those stacks into the target. Protected, locked, foreign or
 * unreachable containers are skipped with a typed summary; a blocked/full target is retried from the live snapshot
 * rather than looped on, and a second run on the sorted result moves nothing.
 */
public final class SortChestsTask implements Task {
    public static final String TYPE = "sort_chests";
    public static final int MAX_RADIUS = 16;
    private static final int DEFAULT_RADIUS = 8;
    private static final int MAX_CANDIDATES = 24;
    private static final int MAX_PASSES = 4;
    private static final int MAX_MOVES_PER_PASS = 64;

    private enum Phase {
        DISCOVER,
        SNAPSHOT,
        PLAN,
        MOVE_TAKE,
        MOVE_STORE,
        MOVE_RETURN,
        DONE
    }

    private record Snapshot(BlockPos pos, String id, int slots, List<ChestSortGroups.Stack> contents) {
        Snapshot {
            pos = pos.immutable();
            contents = List.copyOf(contents);
        }
    }

    private final int radius;
    private final Map<String, Snapshot> snapshots = new LinkedHashMap<>();
    private Phase phase = Phase.DISCOVER;
    private List<BlockPos> candidates = List.of();
    private int candidateIndex;
    private ContainerSession session;
    private List<ChestSortGroups.Move> moves = List.of();
    private Map<ChestSortGroups.Group, List<String>> layout = Map.of();
    private int moveIndex;
    private int processedThisPass;
    private int movedThisPass;
    private ChestSortGroups.Move activeMove;
    private BlockPos activeSource;
    private BlockPos activeTarget;
    private List<ItemStack> held = new ArrayList<>();
    private BlockPos heldSource;
    private int passes;
    private int transferred;
    private int movedItems;
    private int returnedItems;
    private int skippedContainers;
    private int failedMoves;
    private String workFailure = "";
    private String lastFailure = "";
    private boolean cleanupClaimed;
    private HolderLookup.Provider registries;
    private boolean finished;
    private boolean success;
    private String summary = "";
    private int ticks;

    public SortChestsTask() {
        this(DEFAULT_RADIUS);
    }

    public SortChestsTask(int radius) {
        this.radius = Math.clamp(radius, 1, MAX_RADIUS);
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public void start(TaskContext c) {
        ticks = 0;
        snapshots.clear();
        candidates = List.of();
        candidateIndex = 0;
        session = null;
        moves = List.of();
        layout = Map.of();
        moveIndex = 0;
        processedThisPass = 0;
        movedThisPass = 0;
        activeMove = null;
        activeSource = null;
        activeTarget = null;
        held = new ArrayList<>();
        heldSource = null;
        passes = 0;
        transferred = 0;
        movedItems = 0;
        returnedItems = 0;
        skippedContainers = 0;
        failedMoves = 0;
        workFailure = "";
        lastFailure = "";
        cleanupClaimed = false;
        finished = false;
        success = false;
        summary = "";
        phase = Phase.DISCOVER;
        registries = c.level() == null ? null : c.level().registryAccess();
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (finished) return success ? TaskStatus.SUCCESS : TaskStatus.FAILED;
        ticks++;
        while (true) {
            switch (phase) {
                case DISCOVER -> {
                    discover(c);
                    phase = Phase.SNAPSHOT;
                    continue;
                }
                case SNAPSHOT -> {
                    TaskStatus status = snapshotNext(c);
                    if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
                    if (status == TaskStatus.FAILED) return TaskStatus.FAILED;
                    continue;
                }
                case PLAN -> {
                    TaskStatus status = planPass(c);
                    if (status != null) return status;
                    continue;
                }
                case MOVE_TAKE -> {
                    TaskStatus status = tickTake(c);
                    if (status != null) return status;
                    continue;
                }
                case MOVE_STORE -> {
                    TaskStatus status = tickStore(c);
                    if (status != null) return status;
                    continue;
                }
                case MOVE_RETURN -> {
                    TaskStatus status = tickReturn(c);
                    if (status != null) return status;
                    continue;
                }
                default -> {
                    return finished ? (success ? TaskStatus.SUCCESS : TaskStatus.FAILED) : TaskStatus.RUNNING;
                }
            }
        }
    }

    private void discover(TaskContext c) {
        ServerLevel level = c.level();
        Set<Long> seen = new HashSet<>();
        List<BlockPos> found = new ArrayList<>();
        for (BlockPos raw : ContainerAccess.all(level, c.companion().blockPosition(), radius)) {
            if (found.size() >= MAX_CANDIDATES) break;
            BlockState state = level.getBlockState(raw);
            if (!state.is(Blocks.CHEST) && !state.is(Blocks.BARREL) && !state.is(BlockTags.SHULKER_BOXES)) {
                skippedContainers++;
                continue;
            }
            BlockPos canonical = ContainerAccess.canonicalChest(level, raw);
            if (!seen.add(canonical.asLong())) continue;
            if (!c.companion().hands().mayReadStorage(canonical)) {
                skippedContainers++;
                continue;
            }
            found.add(canonical);
        }
        candidates = found;
        candidateIndex = 0;
    }

    /** Snapshots candidate containers one at a time through the real walk/open/close session. */
    private TaskStatus snapshotNext(TaskContext c) {
        while (snapshots.size() < ChestSortGroups.MAX_CONTAINERS) {
            if (session == null) {
                if (candidateIndex >= candidates.size()) break;
                BlockPos pos = candidates.get(candidateIndex++);
                session = new ContainerSession(
                        pos,
                        null,
                        false,
                        () -> "no sortable storage container",
                        at -> "the container at " + coords(at) + " is unavailable");
            }
            ContainerSession active = session;
            TaskStatus status = active.tick(c, (context, at, container) -> {
                Snapshot snap = snapshotOf(at, container);
                snapshots.put(snap.id(), snap);
                return TaskStatus.SUCCESS;
            });
            if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
            String failure = active.failureSummary();
            active.stop(c);
            session = null;
            if (status == TaskStatus.FAILED) {
                skippedContainers++;
                if (failure != null && !failure.isBlank()) lastFailure = failure;
            }
        }
        if (snapshots.isEmpty()) {
            return fail("no sortable storage containers within " + radius + " blocks"
                    + (skippedContainers > 0 ? " (" + skippedContainers + " skipped)" : ""));
        }
        List<ChestSortGroups.Move> initial = planMoves(c);
        if (initial.isEmpty()) {
            return finishSuccess();
        }
        passes = 1;
        moves = initial;
        moveIndex = 0;
        processedThisPass = 0;
        movedThisPass = 0;
        activeMove = null;
        phase = Phase.MOVE_TAKE;
        return synced();
    }

    private TaskStatus planPass(TaskContext c) {
        if (processedThisPass > 0 && movedThisPass == 0) {
            return fail("could not sort: no item moved"
                    + (lastFailure.isBlank() ? " (containers are full, blocked or changed)" : ": " + lastFailure));
        }
        List<ChestSortGroups.Move> next = planMoves(c);
        if (next.isEmpty()) {
            return finishSuccess();
        }
        if (passes >= MAX_PASSES) {
            return fail("could not finish sorting within " + MAX_PASSES + " bounded passes"
                    + (lastFailure.isBlank() ? "" : "; last blocker: " + lastFailure));
        }
        passes++;
        moves = next;
        moveIndex = 0;
        processedThisPass = 0;
        movedThisPass = 0;
        activeMove = null;
        phase = Phase.MOVE_TAKE;
        return synced();
    }

    private List<ChestSortGroups.Move> planMoves(TaskContext c) {
        List<ChestSortGroups.Container> containers = new ArrayList<>(snapshots.size());
        for (Snapshot snap : snapshots.values()) {
            containers.add(new ChestSortGroups.Container(snap.id(), snap.slots(), true, snap.contents()));
        }
        ChestSortGroups.Plan plan = ChestSortGroups.plan(containers, carriedStacks(c.companion()));
        layout = plan.layout();
        // Only a destination the plan assigned to the move's group is executed. This keeps kinds out of each
        // other's containers even if a caller changes the planner's moves later.
        return plan.moves().stream()
                .filter(move -> layout.getOrDefault(move.group(), List.of()).contains(move.toContainer()))
                .toList();
    }

    private TaskStatus tickTake(TaskContext c) {
        if (activeMove == null) {
            if (processedThisPass >= MAX_MOVES_PER_PASS || moveIndex >= moves.size()) {
                phase = Phase.PLAN;
                return synced();
            }
            activeMove = moves.get(moveIndex++);
            processedThisPass++;
            Snapshot source = snapshots.get(activeMove.fromContainer());
            Snapshot target = snapshots.get(activeMove.toContainer());
            if (source == null || target == null) {
                activeMove = null;
                return synced();
            }
            activeSource = source.pos();
            activeTarget = target.pos();
            heldSource = activeSource;
            held = new ArrayList<>();
        }
        if (session == null) {
            session = new ContainerSession(
                    activeSource,
                    null,
                    false,
                    () -> "no source container",
                    at -> "the source container at " + coords(at) + " is unavailable");
        }
        ContainerSession active = session;
        workFailure = "";
        int[] moved = {0};
        TaskStatus status = active.tick(c, (context, at, container) -> {
            ItemMatcher matcher = ItemMatcher.parse(activeMove.itemId()).orElse(null);
            if (matcher == null) {
                workFailure = "unknown item: " + activeMove.itemId();
                return TaskStatus.FAILED;
            }
            ContainerTransfer.Result result =
                    ContainerTransfer.take(context, at, container, matcher, activeMove.count());
            moved[0] = result.moved();
            if (result.moved() > 0) held = new ArrayList<>(result.withdrawn());
            updateSnapshot(at, container);
            if (result.status() == TaskStatus.FAILED) workFailure = result.summary();
            return result.status();
        });
        if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
        String failure = status == TaskStatus.FAILED ? firstNonBlank(workFailure, active.failureSummary()) : "";
        active.stop(c);
        session = null;
        if (status == TaskStatus.FAILED) {
            failedMoves++;
            lastFailure = failure.isBlank() ? "could not take " + activeMove.itemId() : failure;
            activeMove = null;
            held = new ArrayList<>();
            return synced();
        }
        if (moved[0] <= 0 || held.isEmpty()) {
            failedMoves++;
            lastFailure = "the source had no " + activeMove.itemId();
            activeMove = null;
            return synced();
        }
        transferred++;
        phase = Phase.MOVE_STORE;
        return synced();
    }

    private TaskStatus tickStore(TaskContext c) {
        if (session == null) {
            session = new ContainerSession(
                    activeTarget,
                    null,
                    false,
                    () -> "no target container",
                    at -> "the target container at " + coords(at) + " is unavailable");
        }
        ContainerSession active = session;
        TaskStatus status = active.tick(c, (context, at, container) -> {
            SortTransfers.Result result = SortTransfers.storeHeld(context.companion(), container, held);
            held = new ArrayList<>(result.remaining());
            movedItems += result.stored();
            movedThisPass += result.stored();
            updateSnapshot(at, container);
            return TaskStatus.SUCCESS;
        });
        if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
        String failure = status == TaskStatus.FAILED ? active.failureSummary() : "";
        active.stop(c);
        session = null;
        if (status == TaskStatus.FAILED) {
            lastFailure = failure.isBlank() ? "could not insert into the target container" : failure;
            failedMoves++;
        }
        if (held.isEmpty()) {
            activeMove = null;
            phase = Phase.MOVE_TAKE;
        } else {
            phase = Phase.MOVE_RETURN;
        }
        return synced();
    }

    private TaskStatus tickReturn(TaskContext c) {
        if (session == null) {
            session = new ContainerSession(
                    heldSource,
                    null,
                    false,
                    () -> "no source container for leftovers",
                    at -> "the source container at " + coords(at) + " is unavailable");
        }
        ContainerSession active = session;
        TaskStatus status = active.tick(c, (context, at, container) -> {
            SortTransfers.Result result = SortTransfers.storeHeld(context.companion(), container, held);
            held = new ArrayList<>(result.remaining());
            returnedItems += result.stored();
            updateSnapshot(at, container);
            return TaskStatus.SUCCESS;
        });
        if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
        String failure = status == TaskStatus.FAILED ? active.failureSummary() : "";
        active.stop(c);
        session = null;
        if (status == TaskStatus.FAILED) {
            lastFailure = failure.isBlank() ? "could not reach the source to return leftovers" : failure;
        }
        if (!held.isEmpty()) {
            int left = held.stream().mapToInt(ItemStack::getCount).sum();
            activeMove = null;
            lastFailure = "could not return " + left + " leftovers to the source; they stay in my inventory";
            return fail(lastFailure);
        }
        activeMove = null;
        phase = Phase.MOVE_TAKE;
        return synced();
    }

    private TaskStatus synced() {
        return finished ? (success ? TaskStatus.SUCCESS : TaskStatus.FAILED) : null;
    }

    private void updateSnapshot(BlockPos pos, Container container) {
        Snapshot snap = snapshotOf(pos, container);
        snapshots.put(snap.id(), snap);
    }

    private static Snapshot snapshotOf(BlockPos pos, Container container) {
        int slots = Math.min(container.getContainerSize(), ChestSortGroups.MAX_SLOTS_PER_CONTAINER);
        List<ChestSortGroups.Stack> contents = new ArrayList<>();
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (stack.isEmpty()) continue;
            contents.add(new ChestSortGroups.Stack(
                    BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                    stack.getCount(),
                    stack.getMaxStackSize()));
        }
        return new Snapshot(pos, idFor(pos), slots, contents);
    }

    private static List<ChestSortGroups.Stack> carriedStacks(CompanionEntity companion) {
        List<ChestSortGroups.Stack> carried = new ArrayList<>();
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (stack.isEmpty()) continue;
            carried.add(new ChestSortGroups.Stack(
                    BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                    stack.getCount(),
                    stack.getMaxStackSize()));
        }
        return carried;
    }

    private static String idFor(BlockPos pos) {
        // Unsigned-looking fixed width keys keep the lexical container order equal to ascending coordinates.
        long x = (long) pos.getX() - Integer.MIN_VALUE;
        long y = (long) pos.getY() - Integer.MIN_VALUE;
        long z = (long) pos.getZ() - Integer.MIN_VALUE;
        return String.format(Locale.ROOT, "%010d:%010d:%010d", x, y, z);
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) return first;
        return second == null ? "" : second;
    }

    private TaskStatus fail(String reason) {
        summary = reason == null || reason.isBlank() ? "could not sort the nearby containers" : reason;
        finish(false);
        return TaskStatus.FAILED;
    }

    private TaskStatus finishSuccess() {
        StringBuilder text = new StringBuilder(movedItems == 0 && transferred == 0 ? "already sorted " : "sorted ")
                .append(snapshots.size())
                .append(snapshots.size() == 1 ? " container" : " containers")
                .append(": moved ")
                .append(movedItems)
                .append(" items in ")
                .append(transferred)
                .append(transferred == 1 ? " transfer" : " transfers");
        if (returnedItems > 0) {
            text.append("; returned ").append(returnedItems).append(" leftovers");
        }
        if (skippedContainers > 0) {
            text.append("; skipped ").append(skippedContainers).append(" protected or unavailable containers");
        }
        if (!lastFailure.isBlank()) {
            text.append("; note: ").append(lastFailure);
        }
        summary = text.toString();
        finish(true);
        return TaskStatus.SUCCESS;
    }

    private void finish(boolean ok) {
        finished = true;
        success = ok;
        phase = Phase.DONE;
    }

    @Override
    public Task cleanupAfterCancel(TaskContext c) {
        if (cleanupClaimed || held.isEmpty() || heldSource == null) return null;
        cleanupClaimed = true;
        List<ItemStack> copy = new ArrayList<>();
        for (ItemStack stack : held) {
            if (stack != null && !stack.isEmpty()) copy.add(stack.copy());
        }
        held = new ArrayList<>();
        return new ReturnSortLeftoversTask(heldSource, copy);
    }

    @Override
    public String saveData() {
        if (finished) return null;
        return SortChestsCheckpoints.encode(radius, heldSource, held, registries);
    }

    @Override
    public void stop(TaskContext c) {
        if (session != null) {
            session.stop(c);
            session = null;
        }
    }

    @Override
    public void onTerminal(TaskContext c) {
        if (session != null) {
            try {
                session.stop(c);
            } finally {
                session = null;
            }
        }
    }

    @Override
    public String describe() {
        return "sorting nearby chests within " + radius + " blocks";
    }

    @Override
    public String debugStatus() {
        return "phase="
                + phase
                + ", containers="
                + snapshots.size()
                + ", moves="
                + moveIndex
                + "/"
                + moves.size()
                + ", held="
                + held.size()
                + ", elapsed="
                + ticks;
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
