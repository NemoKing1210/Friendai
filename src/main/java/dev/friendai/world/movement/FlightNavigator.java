package dev.friendai.world.movement;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.foundation.movement.FlightSearch;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.task.TaskContext;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Collision-aware flight over loaded, body-clear cells with bounded incremental search work. */
public final class FlightNavigator {
    public enum State {
        SEARCHING,
        MOVING,
        ARRIVED,
        UNREACHABLE
    }

    public static final double SPEED = 0.30;
    public static final double ARRIVAL_TOLERANCE = 1.0;
    public static final int EXPANSIONS_PER_TICK = 512;
    public static final int MAX_SEARCH_EXPANSIONS = 16_384;
    private static final int MAX_REPLANS = 3;
    /** Minimum ticks between mid-route retargets so a constantly moving destination cannot starve the search. */
    private static final int RETARGET_COOLDOWN_TICKS = 30;
    /** A destination that moved less than this while a route is flown is not worth a new search. */
    private static final double REAIM_DISTANCE = 2.0;
    /** How many bounded legs one flight may chain; the search box is 60 blocks, so this covers a long journey. */
    private static final int MAX_LEGS = 64;

    private static final double WAYPOINT_TOLERANCE = 0.16;

    private FlightSearch search;
    private List<Pos> route;
    private int routeIndex;
    private Vec3 target;
    private State state = State.SEARCHING;
    private int replans;
    private int blockedTicks;
    private int sinceSearch;
    private int legs;
    private boolean legChained;
    private boolean targetBlocked;
    private FlightSearch.Status lastSearchStatus;
    private int lastSearchExpanded;
    private String lastMovementBlock = "";

    public State tick(TaskContext context, Vec3 requested) {
        return tick(context, requested, false);
    }

    /** {@code passiveFollow} is only used for the system-owned default follow behavior. */
    public State tick(TaskContext context, Vec3 requested, boolean passiveFollow) {
        CompanionEntity companion = context.companion();
        if (!companion.creativeMode() || !passiveFollow && !context.flightAuthorized() || !finite(requested)) {
            stop(context);
            return State.UNREACHABLE;
        }
        companion.beginCreativeFlight();
        companion.getNavigation().stop();
        companion.setPathing(true);
        companion.setDeltaMovement(Vec3.ZERO);
        sinceSearch++;
        if (target == null) {
            target = requested;
            beginSearch(companion);
        } else if (target.distanceToSqr(requested) > REAIM_DISTANCE * REAIM_DISTANCE
                && search == null
                && (routeSettled() || sinceSearch >= RETARGET_COOLDOWN_TICKS)) {
            // The live goal materially moved. Keep the already walked prefix and retarget the remaining suffix from
            // the current checked position, throttled so a continuously moving destination cannot starve progress.
            target = requested;
            beginSearch(companion);
        }
        if (companion.position().distanceToSqr(requested) <= ARRIVAL_TOLERANCE * ARRIVAL_TOLERANCE) {
            state = State.ARRIVED;
            stop(context);
            return state;
        }
        if (search != null) {
            FlightSearch.Progress progress = search.step(EXPANSIONS_PER_TICK);
            if (progress.status() == FlightSearch.Status.RUNNING) {
                state = State.SEARCHING;
                return state;
            }
            if (progress.status() != FlightSearch.Status.FOUND) {
                lastSearchStatus = progress.status();
                lastSearchExpanded = progress.totalExpanded();
                return unreachable(context);
            }
            lastSearchStatus = progress.status();
            lastSearchExpanded = progress.totalExpanded();
            route = search.path();
            routeIndex = Math.min(1, route.size());
            search = null;
        }
        if (route == null) {
            return unreachable(context);
        }
        if (routeIndex < route.size()) {
            Vec3 waypoint = feetCenter(route.get(routeIndex));
            if (companion.position().distanceToSqr(waypoint) <= WAYPOINT_TOLERANCE * WAYPOINT_TOLERANCE) {
                routeIndex++;
                if (routeIndex < route.size()) waypoint = feetCenter(route.get(routeIndex));
            }
            if (routeIndex < route.size() && !moveToward(context, waypoint)) {
                if (++blockedTicks >= 3) {
                    if (++replans > MAX_REPLANS) return unreachable(context);
                    beginSearch(companion);
                }
                state = State.MOVING;
                return state;
            }
        }
        // Keep each movement segment inside the checked A* path. A direct shortcut here can cut through the very
        // wall the route went around and repeatedly cancel progress at the first waypoint.
        if (routeIndex < route.size()) {
            state = State.MOVING;
            return state;
        }
        if (companion.position().distanceToSqr(requested) <= ARRIVAL_TOLERANCE * ARRIVAL_TOLERANCE) {
            state = State.ARRIVED;
            stop(context);
            return state;
        }
        if (target.distanceToSqr(requested) > REAIM_DISTANCE * REAIM_DISTANCE) {
            // The route is spent at an outdated endpoint; retarget from the checked position instead of arriving.
            target = requested;
            beginSearch(companion);
            state = State.MOVING;
            return state;
        }
        // A route that ended at a leg of a longer flight starts the next bounded search from here.
        if (legChained) {
            if (++legs > MAX_LEGS) return unreachable(context);
            beginSearch(companion);
            state = State.MOVING;
            return state;
        }
        Vec3 finalCell = route.isEmpty() ? target : feetCenter(route.getLast());
        Vec3 aim = companion.position().distanceToSqr(requested) <= finalCell.distanceToSqr(requested)
                ? requested
                : finalCell;
        if (companion.position().distanceToSqr(aim) > WAYPOINT_TOLERANCE * WAYPOINT_TOLERANCE) {
            if (!moveToward(context, aim) && ++blockedTicks >= 3) {
                if (++replans > MAX_REPLANS) return unreachable(context);
                beginSearch(companion);
            }
        }
        state = State.MOVING;
        return state;
    }

    public State state() {
        return state;
    }

    public String diagnostic() {
        if (targetBlocked) return "the flight destination is inside a block or an unloaded chunk";
        if (lastSearchStatus == FlightSearch.Status.NO_PATH) {
            return legChained
                    ? "no loaded collision-safe route toward the destination"
                    : "no loaded collision-safe route";
        }
        if (lastSearchStatus == FlightSearch.Status.LIMIT) return "flight search reached its node budget";
        if (replans > MAX_REPLANS)
            return "movement remained blocked after bounded replanning (" + lastMovementBlock + ")";
        return "flight route is unavailable";
    }

    public int lastSearchExpanded() {
        return lastSearchExpanded;
    }

    public String debugStatus() {
        return state + ", route " + routeIndex + "/" + (route == null ? 0 : route.size())
                + ", search=" + (search == null ? "none" : search.status() + "/" + search.expanded())
                + ", blockedTicks=" + blockedTicks + ", replans=" + replans
                + (lastMovementBlock.isEmpty() ? "" : ", lastBlock=" + lastMovementBlock);
    }

    public void stop(TaskContext context) {
        stop(context, state == State.ARRIVED);
    }

    /** Stops movement, optionally keeping no-gravity enabled because the caller accepted this as its destination. */
    public void stop(TaskContext context, boolean keepHovering) {
        search = null;
        route = null;
        routeIndex = 0;
        target = null;
        blockedTicks = 0;
        sinceSearch = 0;
        legs = 0;
        legChained = false;
        context.companion().setPathing(false);
        context.companion().endCreativeFlight(keepHovering);
    }

    private boolean moveToward(TaskContext context, Vec3 aim) {
        CompanionEntity companion = context.companion();
        Vec3 offset = aim.subtract(companion.position());
        double distance = offset.length();
        if (distance <= WAYPOINT_TOLERANCE) return true;
        Vec3 movement = offset.scale(Math.min(SPEED, distance) / distance);
        AABB swept = companion.getBoundingBox().expandTowards(movement);
        if (!canOccupy(context.level(), companion, swept)) {
            lastMovementBlock = "swept body collides with a block or entity";
            return false;
        }
        // Turn toward the leg before the body is moved, so the facing leads the movement instead of trailing it.
        companion.facing().travel(movement);
        Vec3 before = companion.position();
        // The body-sized swept AABB was checked above. Place this small, validated step directly so ground-mob
        // collision resolution cannot clip a vertical step along a wall and leave the route oscillating in place.
        companion.setPos(before.x + movement.x, before.y + movement.y, before.z + movement.z);
        companion.setDeltaMovement(Vec3.ZERO);
        companion.fallDistance = 0;
        double moved = before.distanceTo(companion.position());
        if (moved < movement.length() * 0.5) {
            lastMovementBlock = "Minecraft collision resolution clipped movement";
            return false;
        }
        blockedTicks = 0;
        return true;
    }

    private void beginSearch(CompanionEntity companion) {
        Pos start = cell(companion.position());
        Pos goal = cell(target);
        ServerLevel level = (ServerLevel) companion.level();
        targetBlocked = !freeCell(level, companion, goal);
        Pos leg = targetBlocked ? goal : legCell(level, companion, start, goal);
        legChained = !leg.equals(goal);
        search = new FlightSearch(start, leg, pos -> freeCell(level, companion, pos), MAX_SEARCH_EXPANSIONS);
        route = null;
        routeIndex = 0;
        blockedTicks = 0;
        sinceSearch = 0;
        state = State.SEARCHING;
        lastSearchStatus = null;
        lastSearchExpanded = 0;
    }

    /** Whether no search and no route are in flight, so a moved destination can be adopted without losing work. */
    private boolean routeSettled() {
        return search == null && (route == null || routeIndex >= route.size());
    }

    /**
     * The search goal for this leg. A destination beyond the search box becomes its clamped point; a clamped point
     * inside terrain is walked back toward the start a few times, so a long flight over a mountain falls back to a
     * shorter leg instead of failing outright.
     */
    private Pos legCell(ServerLevel level, CompanionEntity companion, Pos start, Pos goal) {
        Pos leg = FlightSearch.legToward(start, goal);
        if (leg.equals(goal) || freeCell(level, companion, leg)) return leg;
        for (int attempt = 0; attempt < 4; attempt++) {
            Pos shorter = start.offset((leg.x() - start.x()) / 2, (leg.y() - start.y()) / 2, (leg.z() - start.z()) / 2);
            if (shorter.equals(start)) break;
            if (freeCell(level, companion, shorter)) return shorter;
            leg = shorter;
        }
        return leg;
    }

    private State unreachable(TaskContext context) {
        state = State.UNREACHABLE;
        stop(context);
        state = State.UNREACHABLE;
        return state;
    }

    private static boolean freeCell(ServerLevel level, CompanionEntity companion, Pos pos) {
        if (pos.y() < level.getMinY() || pos.y() > level.getMaxY()) return false;
        Vec3 feet = feetCenter(pos);
        AABB box = companion.getBoundingBox().move(feet.subtract(companion.position()));
        return canOccupy(level, companion, box);
    }

    private static boolean canOccupy(ServerLevel level, CompanionEntity companion, AABB box) {
        if (box.minY < level.getMinY() || box.maxY > level.getMaxY() + 1.0) return false;
        var border = level.getWorldBorder();
        if (box.minX < border.getMinX()
                || box.maxX > border.getMaxX()
                || box.minZ < border.getMinZ()
                || box.maxZ > border.getMaxZ()) return false;
        int minX = BlockPos.containing(box.minX, box.minY, box.minZ).getX();
        int maxX = BlockPos.containing(box.maxX, box.maxY, box.maxZ).getX();
        int minY = BlockPos.containing(box.minX, box.minY, box.minZ).getY();
        int maxY = BlockPos.containing(box.maxX, box.maxY, box.maxZ).getY();
        int minZ = BlockPos.containing(box.minX, box.minY, box.minZ).getZ();
        int maxZ = BlockPos.containing(box.maxX, box.maxY, box.maxZ).getZ();
        for (int x : new int[] {minX, maxX}) {
            for (int z : new int[] {minZ, maxZ}) {
                if (!level.hasChunkAt(x, z)) return false;
            }
        }
        return level.noCollision(companion, box);
    }

    private static Vec3 feetCenter(Pos pos) {
        return new Vec3(pos.x() + 0.5, pos.y(), pos.z() + 0.5);
    }

    private static Pos cell(Vec3 position) {
        return new Pos((int) Math.floor(position.x), (int) Math.floor(position.y), (int) Math.floor(position.z));
    }

    private static boolean finite(Vec3 pos) {
        return pos != null && Double.isFinite(pos.x) && Double.isFinite(pos.y) && Double.isFinite(pos.z);
    }
}
