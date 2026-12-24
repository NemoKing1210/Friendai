package dev.friendai.features.acquisition.minecraft.task;

import dev.friendai.debug.DebugAction;
import dev.friendai.debug.DebugTarget;
import dev.friendai.features.knowledge.search.StructureMarkers;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.interact.ContainerAccess;
import dev.friendai.task.interact.ContainerTakeRun;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.MoveHelper;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * End city or ship expedition: after the dragon fight, use an available vanilla End gateway to reach the outer
 * islands, travel to a verified remembered city or ship, collect the requested loot through ordinary container
 * interaction, and return to a safe landing on that outer island. City and ship are distinct verified structures;
 * a missing place, void route, changed markers or unavailable container is reported as a blocker instead of assumed.
 */
public final class ExploreEndCityTask implements Task {
    public static final String TYPE = "explore_end_city";
    public static final String END = "minecraft:the_end";
    private static final int MARKER_RADIUS = 16;
    private static final double MAX_PLACE_DISTANCE = 768.0;
    private static final int MAX_TICKS = 16_000;
    private static final double GATEWAY_SEARCH = 24.0;
    private static final double EXIT_REACHED = 2.5;

    private final String structureId;
    private final String item;
    private final int count;
    private final ItemMatcher matcher;
    private String summary = "";
    private BlockPos anchor;
    private int siteRadius = 8;
    private int siteBelow = 16;
    private int siteAbove = 16;
    private int acquired;
    private BlockPos exit;
    private BlockPos gateway;
    private MoveHelper mover;
    private MoveHelper approach;
    private ContainerTakeRun take;
    private boolean reached;
    /** The site's markers were confirmed once after arrival; they do not change while the body loots it. */
    private boolean markersConfirmed;

    private boolean usedGateway;
    private boolean gatewayEntered;
    private int ticks;
    private int gatewayTicks;
    private Vec3 gatewayStart;
    private boolean returningWithLoot;
    private boolean failed;

    public ExploreEndCityTask(String structure, String item, int count) {
        if (structure == null || structure.isBlank()) throw new IllegalArgumentException("a structure is required");
        String normalized = structure.strip().toLowerCase(java.util.Locale.ROOT);
        if (!normalized.contains(":")) normalized = "minecraft:" + normalized;
        if (!normalized.equals("minecraft:end_city") && !normalized.equals("minecraft:end_ship")) {
            throw new IllegalArgumentException("structure must be end_city or end_ship");
        }
        if (item == null || item.isBlank()) throw new IllegalArgumentException("an item to bring back is required");
        if (count < 1 || count > 64) throw new IllegalArgumentException("count must be between 1 and 64");
        this.structureId = normalized;
        this.item = item.strip();
        this.count = count;
        this.matcher = ItemMatcher.parse(this.item)
                .orElseThrow(() -> new IllegalArgumentException("unknown item: " + this.item));
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public void start(TaskContext c) {
        summary = "";
        ticks = 0;
        gatewayTicks = 0;
        failed = false;
        usedGateway = false;
        gatewayEntered = false;
        returningWithLoot = false;
        anchor = null;
        siteRadius = 8;
        siteBelow = 16;
        siteAbove = 16;
        acquired = 0;
        gateway = null;
        take = null;
        mover = null;
        approach = null;
        reached = false;
        markersConfirmed = false;
        exit = c.companion().blockPosition().immutable();
        if (!c.level().dimension().identifier().toString().equals(END)) {
            fail("the End city expedition must start in the End; use travel_through_portal first");
        }
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (failed) return TaskStatus.FAILED;
        if (++ticks > MAX_TICKS) {
            stopChild(c);
            return fail("the End expedition did not finish in time");
        }
        if (anchor == null) {
            if (!findPlace(c)) {
                TaskStatus gatewayStatus = tickGateway(c);
                if (gatewayStatus != TaskStatus.SUCCESS) return gatewayStatus;
            }
            if (anchor == null) return TaskStatus.RUNNING;
        }
        if (returningWithLoot) return tickReturn(c);
        if (!reached) {
            Vec3 target = new Vec3(anchor.getX() + 0.5, anchor.getY(), anchor.getZ() + 0.5);
            if (c.companion().position().distanceTo(target) <= 3.0) {
                reached = true;
            } else {
                if (approach == null) approach = new MoveHelper(1.0, 3.0, false);
                MoveHelper.State state = approach.tick(c, target);
                if (state == MoveHelper.State.STUCK) return fail("cannot reach the remembered " + shortName());
                if (state == MoveHelper.State.MOVING) return TaskStatus.RUNNING;
                reached = true;
            }
        }
        // The markers are a property of the site, not of the work: scanning a 35x35x33 box again on every collection
        // tick read tens of thousands of blocks for an answer that cannot change while the body loots it.
        if (!markersConfirmed) {
            if (!hasMarkers(c.level(), anchor)) {
                return fail("the remembered " + shortName() + " has no confirming markers");
            }
            markersConfirmed = true;
        }
        if (take == null) {
            take = new ContainerTakeRun(
                    matcher,
                    count,
                    null,
                    context -> siteWithdrawals(context),
                    true,
                    () -> "no storage container with " + matcher.label() + " within 16 blocks",
                    new LinkedHashSet<>());
            take.start(c);
        }
        TaskStatus status = take.tick(c);
        if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
        String childSummary = take.resultSummary();
        acquired = take.moved();
        stopChild(c);
        if (status == TaskStatus.SUCCESS && acquired >= count) {
            returningWithLoot = true;
            mover = new MoveHelper(1.0, EXIT_REACHED, false);
            return TaskStatus.RUNNING;
        }
        return fail("could only bring back " + acquired + " of " + count + " " + item + " from the " + shortName()
                + ": " + childSummary);
    }

    /** Bounded storage candidates strictly inside the verified structure site, never unrelated nearby storage. */
    private ContainerAccess.WithdrawalTargets siteWithdrawals(TaskContext context) {
        ContainerAccess.WithdrawalTargets found = ContainerAccess.withdrawals(context, matcher::accepts, 16);
        return new ContainerAccess.WithdrawalTargets(
                found.recorded().stream().filter(this::insideSite).toList(),
                found.visible().stream().filter(this::insideSite).toList());
    }

    private boolean insideSite(BlockPos pos) {
        if (pos == null || anchor == null) return false;
        return Math.abs(pos.getX() - anchor.getX()) <= siteRadius
                && Math.abs(pos.getZ() - anchor.getZ()) <= siteRadius
                && pos.getY() >= anchor.getY() - siteBelow
                && pos.getY() <= anchor.getY() + siteAbove;
    }

    private boolean findPlace(TaskContext c) {
        String dimension = c.level().dimension().identifier().toString();
        String wantedName = "structure " + structureId.substring(structureId.indexOf(':') + 1);
        Place best = null;
        double bestDistance = Double.MAX_VALUE;
        for (Place place : c.placeLookup().all(c.companion())) {
            if (place.kind() != PlaceKind.LANDMARK
                    || !place.dimension().equals(dimension)
                    || !place.name().equalsIgnoreCase(wantedName)) continue;
            BlockPos at = new BlockPos(
                    place.anchor().x(), place.anchor().y(), place.anchor().z());
            double distance = at.distSqr(exit);
            if (distance <= MAX_PLACE_DISTANCE * MAX_PLACE_DISTANCE && distance < bestDistance) {
                best = place;
                bestDistance = distance;
            }
        }
        if (best == null) return false;
        anchor =
                new BlockPos(best.anchor().x(), best.anchor().y(), best.anchor().z());
        siteRadius = Math.max(1, best.radius());
        siteBelow = Math.max(0, best.below());
        siteAbove = Math.max(0, best.above());
        return true;
    }

    /**
     * One gateway route from the central island: walk into a real End gateway and adopt the outer landing. Returns
     * SUCCESS once the place is found after arrival; RUNNING while walking or waiting; FAILED with a concrete reason.
     */
    private TaskStatus tickGateway(TaskContext c) {
        if (usedGateway) {
            return fail("reached the outer islands through a gateway, but no verified " + shortName()
                    + " place is remembered; find it first");
        }
        if (gateway == null) {
            gateway = nearestGateway(c.level(), c.companion().blockPosition());
            if (gateway == null) {
                return fail("I have not found a verified " + shortName()
                        + " yet and no End gateway is nearby; find one first");
            }
            gatewayStart = c.companion().position();
            mover = new MoveHelper(1.0, 1.0, false);
        }
        Vec3 target = new Vec3(gateway.getX() + 0.5, gateway.getY(), gateway.getZ() + 0.5);
        boolean moved = gatewayStart != null && c.companion().position().distanceToSqr(gatewayStart) > 32.0 * 32.0;
        if (moved) {
            usedGateway = true;
            gatewayEntered = true;
            exit = c.companion().blockPosition().immutable();
            gateway = null;
            mover = null;
            return findPlace(c)
                    ? TaskStatus.SUCCESS
                    : fail("reached the outer islands through a gateway, but no verified " + shortName()
                            + " place is remembered; find it first");
        }
        if (++gatewayTicks > 400) return fail("could not enter the nearby End gateway");
        if (c.companion().position().distanceTo(target) > 0.7) {
            if (mover.tick(c, target) == MoveHelper.State.STUCK) {
                return fail("cannot reach the nearby End gateway");
            }
        }
        // Inside the gateway block: vanilla teleports eligible entities on its own schedule; wait for the jump.
        return TaskStatus.RUNNING;
    }

    private TaskStatus tickReturn(TaskContext c) {
        Vec3 target = new Vec3(exit.getX() + 0.5, exit.getY(), exit.getZ() + 0.5);
        if (c.companion().position().distanceTo(target) <= EXIT_REACHED) {
            summary = "reached the " + shortName() + " and brought back " + count + " " + item;
            return TaskStatus.SUCCESS;
        }
        if (!safeExit(c.level(), exit)) return fail("the return landing is no longer safe");
        return switch (mover.tick(c, target)) {
            case ARRIVED -> {
                summary = "reached the " + shortName() + " and brought back " + count + " " + item;
                yield TaskStatus.SUCCESS;
            }
            case STUCK -> fail("could not return safely across the outer End island");
            case MOVING -> TaskStatus.RUNNING;
        };
    }

    private static BlockPos nearestGateway(ServerLevel level, BlockPos origin) {
        BlockPos best = null;
        double bestDistance = GATEWAY_SEARCH * GATEWAY_SEARCH;
        for (int dx = -(int) GATEWAY_SEARCH; dx <= (int) GATEWAY_SEARCH; dx++) {
            for (int dy = -8; dy <= 8; dy++) {
                for (int dz = -(int) GATEWAY_SEARCH; dz <= (int) GATEWAY_SEARCH; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (!level.hasChunkAt(pos) || !level.getBlockState(pos).is(Blocks.END_GATEWAY)) continue;
                    double distance = pos.distSqr(origin);
                    if (distance <= bestDistance) {
                        best = pos.immutable();
                        bestDistance = distance;
                    }
                }
            }
        }
        return best;
    }

    private boolean hasMarkers(ServerLevel level, BlockPos center) {
        Set<String> markers = StructureMarkers.get(structureId)
                .map(StructureMarkers.Entry::markers)
                .orElse(Set.of());
        int minimum = StructureMarkers.get(structureId)
                .map(StructureMarkers.Entry::minimum)
                .orElse(1);
        int seen = 0;
        for (int dx = -MARKER_RADIUS; dx <= MARKER_RADIUS; dx++) {
            for (int dz = -MARKER_RADIUS; dz <= MARKER_RADIUS; dz++) {
                BlockPos column = new BlockPos(center.getX() + dx, center.getY(), center.getZ() + dz);
                if (!level.hasChunkAt(column)) continue;
                for (int dy = -16; dy <= 16; dy++) {
                    BlockPos at = column.offset(0, dy, 0);
                    String id = BuiltInRegistries.BLOCK
                            .getKey(level.getBlockState(at).getBlock())
                            .toString();
                    if (markers.contains(id) && ++seen >= minimum) return true;
                }
            }
        }
        return false;
    }

    private static boolean safeExit(ServerLevel level, BlockPos pos) {
        if (pos == null || !level.hasChunkAt(pos) || pos.getY() <= level.getMinY() + 1) return false;
        BlockState feet = level.getBlockState(pos);
        BlockState head = level.getBlockState(pos.above());
        BlockState below = level.getBlockState(pos.below());
        return !danger(feet)
                && !danger(head)
                && feet.getFluidState().isEmpty()
                && head.getFluidState().isEmpty()
                && below.isFaceSturdy(level, pos.below(), Direction.UP);
    }

    private static boolean danger(BlockState state) {
        return state.is(Blocks.LAVA) || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE);
    }

    private String shortName() {
        return structureId.substring(structureId.indexOf(':') + 1).replace('_', ' ');
    }

    private void stopChild(TaskContext c) {
        if (take != null) {
            take.stop(c);
            take = null;
        }
    }

    private TaskStatus fail(String reason) {
        summary = reason;
        failed = true;
        return TaskStatus.FAILED;
    }

    @Override
    public void stop(TaskContext c) {
        stopChild(c);
        if (mover != null) mover.stop(c);
        if (approach != null) approach.stop(c);
        c.companion().getNavigation().stop();
    }

    @Override
    public String describe() {
        return "looting a verified " + shortName() + " for " + count + " " + item;
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public List<DebugTarget> debugTargets() {
        if (anchor == null) return List.of();
        return List.of(new DebugTarget(anchor.getX(), anchor.getY(), anchor.getZ(), DebugAction.USE, shortName()));
    }

    /** Test seam: whether the entry used a real End gateway to reach the outer islands. */
    public boolean usedGateway() {
        return gatewayEntered;
    }
}
