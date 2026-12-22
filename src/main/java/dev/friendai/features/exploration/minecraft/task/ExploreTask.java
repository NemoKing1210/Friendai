package dev.friendai.features.exploration.minecraft.task;

import dev.friendai.debug.DebugAction;
import dev.friendai.debug.WorkCell;
import dev.friendai.debug.WorkKind;
import dev.friendai.debug.WorkSet;
import dev.friendai.debug.WorkStatus;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.acquisition.Spiral;
import dev.friendai.features.knowledge.ResourceObservation;
import dev.friendai.features.mining.MiningBounds;
import dev.friendai.features.mining.minecraft.mining.MiningSession;
import dev.friendai.foundation.spatial.Node;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.interact.ContainerAccess;
import dev.friendai.task.interact.ContainerSession;
import dev.friendai.task.interact.ContainerTransfer;
import dev.friendai.task.interact.PlaceSpot;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.block.BlockMatcher;
import dev.friendai.world.block.MiningRefusal;
import dev.friendai.world.movement.MoveHelper;
import dev.friendai.world.movement.Sight;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Looks for a block that is not nearby: a square spiral over the surface, or a safe staircase down to an ore's
 * depth and a short branch tunnel. Stops at its own radius, block and tick limits; never digs next to lava or
 * flowing water and never steps off a drop deeper than three blocks.
 */
public final class ExploreTask implements Task {
    private static final int LEG = 16;
    private static final int BRANCH = 32;
    private static final int TORCH_EVERY = 8;
    private static final int MAX_NO_PROGRESS = 200;
    /** Check several remembered positions without allowing old, missing blocks to mask a visible one. */
    private static final int MAX_SIGHT_CANDIDATES = 32;

    private static final int MAX_MINING_DIAGNOSTIC_LENGTH = 256;

    private final BlockMatcher target;
    private final boolean down;
    private final int depthY;
    private final int maxRadius;
    private final int undergroundRadius;
    private final int maxBlocks;
    private final int maxTicks;

    private final MoveHelper mover = new MoveHelper(1.0, 1.5);

    private Vec3 origin;
    private String summary = "";
    private int ticks;
    private int blocksDug;
    private int noProgress;
    private int lastTorchBlockCount;
    private int branchSteps;
    private BlockPos previousFoot;
    private boolean failed;
    /** Matching blocks that were visible but refused as unusable, with the reason, bounded for the report. */
    private final java.util.Map<BlockPos, String> refused = new java.util.LinkedHashMap<>();

    private Spiral spiral;
    private Vec3 waypoint;
    private boolean coveredExhausted;
    /** Whether containers passed on the surface route are opened and looted; disable with withContainerLoot(false). */
    private boolean lootContainers = true;

    private ContainerSession lootSession;
    private final java.util.Set<Long> incidentalTried = new java.util.HashSet<>();
    private int incidentalChecked;
    private int incidentalMoved;
    private static final int INCIDENTAL_BUDGET = 4;
    private static final int INCIDENTAL_RADIUS = 4;

    private Direction heading;
    private MiningSession miningSession;
    private MiningSession.State miningState;

    public ExploreTask(BlockMatcher target, boolean down, int depthY, int maxRadius, int maxBlocks, int maxTicks) {
        this.target = target;
        this.down = down;
        this.depthY = depthY;
        this.maxRadius = Math.max(LEG, maxRadius);
        this.undergroundRadius = Math.max(0, maxRadius);
        this.maxBlocks = maxBlocks;
        this.maxTicks = maxTicks;
    }

    /** Enables or disables looting containers found beside the surface route. */
    public ExploreTask withContainerLoot(boolean on) {
        this.lootContainers = on;
        return this;
    }

    @Override
    public String type() {
        return "explore";
    }

    @Override
    public boolean hasTimeout() {
        return false;
    }

    @Override
    public void start(TaskContext c) {
        ServerLevel level = c.level();
        BlockPos start = c.companion().blockPosition();
        origin = Vec3.atBottomCenterOf(start);
        spiral = new Spiral(origin.x, origin.z, LEG, maxRadius);
        heading = c.companion().getDirection();
        waypoint = origin;
        // Progress only goes to the task log: a notice would start a model turn in the middle of the task.
        c.debug(
                down
                        ? "going down to Y " + depthY + " to look for " + target.label()
                        : "exploring up to " + maxRadius + " blocks around to look for " + target.label());
        if (found(c)) {
            return;
        }
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (failed) {
            return TaskStatus.FAILED;
        }
        if (!summary.isEmpty()) {
            return TaskStatus.SUCCESS;
        }
        if (++ticks > maxTicks) {
            return finishFailure(c);
        }
        if (lootSession != null) {
            TaskStatus state = lootSession.tick(c, (context, at, container) -> {
                ContainerTransfer.Result result =
                        ContainerTransfer.take(context, at, container, ItemMatcher.any(), 2304);
                incidentalMoved += result.moved();
                return TaskStatus.SUCCESS;
            });
            if (state == TaskStatus.RUNNING) return TaskStatus.RUNNING;
            lootSession.stop(c);
            lootSession = null;
            incidentalChecked++;
            return TaskStatus.RUNNING;
        }
        if (!down && lootContainers && ticks % 20 == 0) {
            maybeLootNearby(c);
        }
        if ((down ? ticks % 4 == 0 : ticks % 16 == 0) && found(c)) {
            if (miningSession != null) {
                miningSession.stop(c);
            }
            return TaskStatus.SUCCESS;
        }
        return down ? digTick(c) : surfaceTick(c);
    }

    /**
     * Opens one nearby unchecked container when the route passes it and the companion is not fighting or rescuing.
     * The session owns protection, reach and live-content recording; the route resumes after it closes.
     */
    private void maybeLootNearby(TaskContext c) {
        if (incidentalChecked + incidentalTried.size() >= INCIDENTAL_BUDGET) return;
        CompanionEntity companion = c.companion();
        if (companion.combatController().state()
                != dev.friendai.features.combat.minecraft.CombatController.State.IDLE) {
            return;
        }
        if (companion.rescueReflex().busy()) return;
        BlockPos here = companion.blockPosition();
        List<BlockPos> found = ContainerAccess.all(c.level(), here, INCIDENTAL_RADIUS);
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (BlockPos pos : found) {
            BlockPos canonical = ContainerAccess.canonicalChest(c.level(), pos);
            if (incidentalTried.contains(canonical.asLong())) continue;
            if (companion.ownerUuid() != null && ContainerAccess.seenLive(c.ownerKnowledge(), c.level(), canonical))
                continue;
            double distance = canonical.distSqr(here);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = canonical;
            }
        }
        if (best == null) return;
        incidentalTried.add(best.asLong());
        lootSession = new ContainerSession(
                best,
                null,
                true,
                () -> "",
                position -> "there is no container at " + position.getX() + " " + position.getY() + " "
                        + position.getZ() + " any more");
    }

    /** Number of blocks actually removed by this bounded exploration leg. */
    public int excavationBlocks() {
        return blocksDug;
    }

    public List<Pos> returnRoute() {
        return miningSession == null ? List.of() : miningSession.returnRoute();
    }

    @Override
    public java.util.Map<String, Integer> travelMaterialNeeds(TaskContext context) {
        return miningSession == null ? java.util.Map.of() : miningSession.travelMaterialNeeds(context);
    }

    @Override
    public List<WorkSet> debugWorkSets() {
        if (origin == null) return List.of();
        List<WorkCell> cells = new java.util.ArrayList<>();
        BlockPos start = BlockPos.containing(origin);
        cells.add(new WorkCell(
                start.getX(), start.getY(), start.getZ(), DebugAction.USE, WorkStatus.DONE, "Search origin"));
        if (waypoint != null) {
            BlockPos next = BlockPos.containing(waypoint);
            if (!next.equals(start))
                cells.add(new WorkCell(
                        next.getX(),
                        next.getY(),
                        next.getZ(),
                        DebugAction.USE,
                        WorkStatus.NEXT,
                        down ? "Search excavation waypoint" : "Explore waypoint"));
        }
        if (miningSession != null && miningSession.target() != null) {
            BlockPos target = miningSession.target();
            cells.add(new WorkCell(
                    target.getX(),
                    target.getY(),
                    target.getZ(),
                    DebugAction.BREAK,
                    WorkStatus.NEXT,
                    "Excavate while searching"));
        }
        int doneCount = (int)
                cells.stream().filter(cell -> cell.status() == WorkStatus.DONE).count();
        int nextCount = cells.size() - doneCount;
        return List.of(new WorkSet(
                "Search for " + target.label(),
                WorkKind.SECTORS,
                cells.size(),
                doneCount,
                nextCount,
                0,
                0,
                false,
                cells));
    }

    private TaskStatus surfaceTick(TaskContext c) {
        CompanionEntity companion = c.companion();
        if (companion.blockPosition().equals(previousFoot)) {
            noProgress++;
        } else {
            previousFoot = companion.blockPosition();
            noProgress = 0;
            if (ticks % 16 == 0 && found(c)) {
                return TaskStatus.SUCCESS;
            }
        }
        if (noProgress > MAX_NO_PROGRESS) {
            return finishFailure(c);
        }
        if (waypoint == null) {
            waypoint = nextWaypoint(c);
            if (waypoint == null) {
                return finishFailure(c);
            }
        }
        switch (mover.tick(c, waypoint)) {
            case ARRIVED -> {
                recordVisited(c);
                waypoint = null;
                mover.reset(c);
                if (found(c)) {
                    return TaskStatus.SUCCESS;
                }
            }
            case STUCK -> {
                waypoint = null;
                mover.reset(c);
            }
            default -> {}
        }
        return TaskStatus.RUNNING;
    }

    private @Nullable Vec3 nextWaypoint(TaskContext c) {
        boolean skipped = false;
        for (int attempts = 0; attempts < 256; attempts++) {
            var next = spiral.next();
            if (next.isEmpty()) {
                coveredExhausted = skipped;
                return null;
            }
            double[] point = next.get();
            if (alreadyCovered(c, point[0], point[1])) {
                skipped = true;
                continue;
            }
            return new Vec3(point[0], origin.y, point[1]);
        }
        coveredExhausted = skipped;
        return null;
    }

    private boolean alreadyCovered(TaskContext c, double x, double z) {
        if (c.companion().ownerUuid() == null) return false;
        return c.ownerKnowledge()
                .searchCoverage()
                .coveredAcrossFamilies(
                        c.level().dimension().identifier().toString(),
                        new Pos((int) Math.floor(x), (int) Math.floor(origin.y), (int) Math.floor(z)),
                        dev.friendai.features.knowledge.search.ResourceSearchProfile.Strategy.SURFACE,
                        c.level().getGameTime(),
                        dev.friendai.features.knowledge.search.SearchPlanner.COVERAGE_FRESHNESS_TICKS);
    }

    private void recordVisited(TaskContext c) {
        if (c.companion().ownerUuid() == null) return;
        BlockPos at = c.companion().blockPosition();
        c.ownerKnowledge()
                .recordCoverage(
                        c.level().dimension().identifier().toString(),
                        new Pos(at.getX(), at.getY(), at.getZ()),
                        "explore",
                        dev.friendai.features.knowledge.search.ResourceSearchProfile.Strategy.SURFACE,
                        dev.friendai.features.knowledge.search.SearchCoverage.Outcome.INSPECTED,
                        c.level().getGameTime());
    }

    private TaskStatus digTick(TaskContext c) {
        CompanionEntity companion = c.companion();
        if (miningSession == null) {
            BlockPos start = companion.blockPosition();
            miningSession = new MiningSession(
                    companion,
                    new MiningBounds(new Node(start.getX(), start.getY(), start.getZ()), undergroundRadius),
                    maxBlocks,
                    maxTicks);
            int legalTargetY =
                    Math.max(c.level().getMinY() + 1, Math.min(depthY, c.level().getMaxY() - 2));
            miningSession.explore(legalTargetY, headingIndex(heading));
        }
        MiningSession.State state = miningSession.tick(c);
        miningState = state;
        blocksDug = miningSession.brokenBlocks();
        branchSteps = miningSession.completedExplorationSteps();
        if (blocksDug - lastTorchBlockCount >= TORCH_EVERY) {
            placeTorch(c.level(), companion, companion.blockPosition());
            lastTorchBlockCount = blocksDug;
        }
        if (branchSteps >= BRANCH
                || blocksDug >= maxBlocks
                || state == MiningSession.State.EXHAUSTED
                || state == MiningSession.State.FAILED) {
            return finishFailure(c);
        }
        return TaskStatus.RUNNING;
    }

    private static int headingIndex(Direction direction) {
        return switch (direction) {
            case NORTH -> 0;
            case EAST -> 1;
            case SOUTH -> 2;
            case WEST -> 3;
            default -> 0;
        };
    }

    private void placeTorch(ServerLevel level, CompanionEntity companion, BlockPos pos) {
        ItemMatcher torches = ItemMatcher.parse("minecraft:torch").orElseThrow();
        if (InventoryOps.count(companion.inventory(), torches) == 0) {
            return;
        }
        PlaceSpot.spotAt(level, pos).ifPresent(spot -> {
            List<ItemStack> taken = InventoryOps.remove(companion.inventory(), torches, 1);
            if (taken.isEmpty()) {
                return;
            }
            companion.hands().place(taken.get(0), spot.against(), spot.face());
        });
    }

    /**
     * Accepts only a matching block the companion can actually use: a visible candidate that is protected, on the
     * break list, unbreakable, over lava or behind a tool refusal is skipped with its typed reason instead of ending
     * the search on a target the miner would refuse. That lets the search keep walking until it reaches an accessible
     * source, and an all-refused area reports the refusals instead of a generic miss.
     */
    private boolean found(TaskContext context) {
        ServerLevel level = context.level();
        CompanionEntity companion = context.companion();
        var evidence = context.resources();
        List<BlockPos> candidates =
                evidence
                        .knownOrVisible(companion, target, down ? 6 : Math.min(16, maxRadius), MAX_SIGHT_CANDIDATES)
                        .stream()
                        .filter(level::hasChunkAt)
                        .filter(pos -> target.test(level.getBlockState(pos)) && Sight.canSee(level, companion, pos))
                        .toList();
        for (BlockPos pos : candidates) {
            MiningRefusal refusal = MiningRefusal.check(context, pos, true);
            if (refusal != null) {
                if (refused.size() < 8) {
                    refused.putIfAbsent(pos.immutable(), refusal.cause());
                }
                continue;
            }
            BlockState state = level.getBlockState(pos);
            summary = "found " + BuiltInRegistries.BLOCK.getKey(state.getBlock()) + " at " + pos.getX() + " "
                    + pos.getY() + " " + pos.getZ() + lootSuffix();
            evidence.observe(
                    companion,
                    new ResourceObservation(
                            BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(),
                            new ResourceObservation.Location(
                                    level.dimension().identifier().toString(),
                                    new Pos(pos.getX(), pos.getY(), pos.getZ())),
                            new Pos(
                                    companion.blockPosition().getX(),
                                    companion.blockPosition().getY(),
                                    companion.blockPosition().getZ()),
                            level.getServer().overworld().getGameTime()));
            return true;
        }
        return false;
    }

    /** Bounded account of visible candidates the miner would refuse, naming the typed cause and one cell each. */
    private String refusedNote() {
        if (refused.isEmpty()) {
            return "";
        }
        StringBuilder note = new StringBuilder();
        note.append("; ").append(refused.size()).append(" visible candidate");
        if (refused.size() != 1) note.append('s');
        note.append(" refused (");
        int shown = 0;
        for (var entry : refused.entrySet()) {
            if (shown++ > 0) note.append("; ");
            if (shown > 3) {
                note.append("and ").append(refused.size() - 2).append(" more");
                break;
            }
            BlockPos at = entry.getKey();
            note.append(entry.getValue())
                    .append(" at ")
                    .append(at.getX())
                    .append(' ')
                    .append(at.getY())
                    .append(' ')
                    .append(at.getZ());
        }
        note.append(") why=unusable-source");
        return note.toString();
    }

    private String lootSuffix() {
        return incidentalChecked > 0
                ? "; looted " + incidentalChecked + " nearby container" + (incidentalChecked == 1 ? "" : "s") + " ("
                        + incidentalMoved + " items)"
                : "";
    }

    private TaskStatus finishFailure(TaskContext c) {
        failed = true;
        if (miningSession != null) {
            miningSession.stop(c);
        }
        if (down) {
            summary = "dug " + blocksDug + " blocks down to Y "
                    + c.companion().blockPosition().getY() + " without finding " + target.label();
        } else if (coveredExhausted) {
            summary = "every sector within " + maxRadius
                    + " blocks was already inspected; no new ground left to look for " + target.label();
        } else {
            summary = "no " + target.label() + " within " + maxRadius + " blocks";
        }
        summary += refusedNote();
        if (miningSession != null) {
            String why = miningSession.debugReason();
            if (!why.isBlank()) {
                summary += " (" + why + ")";
            }
            String phase = miningSession.phase();
            String diagnostic = "underground explore failed state=" + miningState + " phase="
                    + (phase.isBlank() ? "none" : phase) + " broken=" + blocksDug + " "
                    + (why.isBlank() ? "why=none" : why);
            c.debug(
                    diagnostic.length() <= MAX_MINING_DIAGNOSTIC_LENGTH
                            ? diagnostic
                            : diagnostic.substring(0, MAX_MINING_DIAGNOSTIC_LENGTH));
        }
        return TaskStatus.FAILED;
    }

    @Override
    public void stop(TaskContext c) {
        mover.stop(c);
        c.companion().getNavigation().stop();
        if (miningSession != null) {
            miningSession.stop(c);
        }
    }

    @Override
    public String describe() {
        return down
                ? "digging down to Y " + depthY + " looking for " + target.label()
                : "exploring up to " + maxRadius + " blocks around looking for " + target.label();
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
