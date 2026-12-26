package dev.friendai.features.navigation.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.navigation.WaterRoute;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.ProtectionText;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.MoveHelper;
import dev.friendai.world.movement.Reach;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Boards a real boat or minecart, travels to a destination and dismounts safely. A boat can be launched from
 * carried stock on a nearby bank or boarded empty nearby, is steered with player-like input physics along a
 * bounded water route, docks through vanilla dismount rules and (when the companion launched it) is broken and
 * picked up again. The passenger role takes only a free seat in the boat the owner is rowing.
 */
public final class RideVehicleTask implements Task {
    public enum Kind {
        ANY,
        BOAT,
        MINECART;

        public static Kind parse(String raw) {
            if (raw == null || raw.isBlank()) return ANY;
            return switch (raw.toLowerCase(Locale.ROOT)) {
                // The default order omits the vehicle, and its checkpoint writes the enum name: reading "any" back
                // is what lets that checkpoint restore instead of failing as an unknown kind.
                case "any" -> ANY;
                case "boat", "chest_boat" -> BOAT;
                case "minecart", "chest_minecart" -> MINECART;
                default -> throw new IllegalArgumentException("vehicle must be boat or minecart");
            };
        }
    }

    public enum Role {
        HELM,
        PASSENGER;

        public static Role parse(String raw) {
            if (raw == null || raw.isBlank()) return HELM;
            return switch (raw.toLowerCase(Locale.ROOT)) {
                case "helm", "row", "rower" -> HELM;
                case "passenger", "ride" -> PASSENGER;
                default -> throw new IllegalArgumentException("role must be helm or passenger");
            };
        }
    }

    private static final double SEARCH_RADIUS = 8.0;
    private static final double ARRIVE_DISTANCE = 1.5;
    private static final double CART_STEP = 0.25;
    private static final int STALLED_TICKS = 160;
    private static final int MAX_TICKS = 2_400;
    private static final int LAUNCH_RADIUS = 4;
    private static final int WAIT_SPAWN_TICKS = 10;
    private static final int RETRIEVE_TICKS = 200;
    private static final float MAX_TURN_DEGREES = 10.0F;
    private static final double FORWARD_ACCELERATION = 0.04;
    private static final double TURN_ACCELERATION = 0.005;
    private static final double MAX_BOAT_SPEED = 0.32;
    private static final double DOCK_DISTANCE = 1.15;
    private static final double DOCK_SPEED = 0.06;
    private static final int CRUISE_WAIT_OWNER_TICKS = 200;
    private static final int CRUISE_MAX_TICKS = 12_000;
    private static final double COAST_SCAN = 8.0;

    private static final ItemMatcher BOAT_ITEM = new ItemMatcher() {
        @Override
        public boolean test(ItemStack stack) {
            if (stack.isEmpty()) return false;
            String path = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
            return path.endsWith("_boat") || path.endsWith("_raft");
        }

        @Override
        public String label() {
            return "boat";
        }
    };

    private final Vec3 destination;
    private final Kind kind;
    private final Role role;
    /**
     * An automatic travel leg uses only the boat the companion carries, never an empty boat left nearby by someone
     * else, and retrieves only the hull it launched itself.
     */
    private final boolean carriedOnly;

    private final boolean cruise;
    private final double coastOffset;
    private double cruiseHeading;
    private boolean cruisePaused;
    private boolean dockRequested;
    private boolean ownerBoarded;
    private int cruiseWaitOwnerTicks;

    private boolean ownBoat;
    private @Nullable BlockPos launchWater;
    private @Nullable BlockPos launchAim;
    private @Nullable BlockPos launchStand;
    private @Nullable UUID vehicleId;
    private @Nullable Entity vehicle;
    private boolean riding;
    private boolean boardedOnce;
    private boolean failed;
    private boolean launchedFromStock;
    private boolean routeResolved;
    private boolean retrieving;
    private boolean retrieved;
    private boolean docking;
    private int dockTicks;
    private int launchTicks;
    private boolean launchPending;
    private @Nullable BlockPos launchSpot;
    private int retrieveTicks;
    private @Nullable DropCollector retrieveCollector;
    private @Nullable Vec3 retrieveOrigin;
    /** Explicit drops created when this task broke its own launched boat; unrelated drops are never collected. */
    private final Set<UUID> ownedBoatDropIds = new HashSet<>();

    private int dockTicksWaited;
    private TaskStatus terminal;
    private int stalled;
    private int ticks;
    private Vec3 lastPosition;
    private String summary = "";
    private List<WaterRoute.Cell> route = List.of();
    private @Nullable WaterRoute.Cell dockCell;
    private int waypoint;
    private final MoveHelper boardMover = new MoveHelper(1.0, 2.5);
    private @Nullable MoveHelper standMover;
    private @Nullable Vec3 standTarget;

    public RideVehicleTask(Vec3 destination, Kind kind) {
        this(destination, kind, Role.HELM, false, null);
    }

    public RideVehicleTask(Vec3 destination, Kind kind, Role role) {
        this(destination, kind, role, false, null);
    }

    public RideVehicleTask(Vec3 destination, Kind kind, Role role, boolean ownBoat, @Nullable UUID vehicleId) {
        this(destination, kind, role, ownBoat, vehicleId, false);
    }

    public RideVehicleTask(
            Vec3 destination, Kind kind, Role role, boolean ownBoat, @Nullable UUID vehicleId, boolean carriedOnly) {
        this(destination, kind, role, ownBoat, vehicleId, carriedOnly, false, 0.0);
    }

    private RideVehicleTask(
            Vec3 destination,
            Kind kind,
            Role role,
            boolean ownBoat,
            @Nullable UUID vehicleId,
            boolean carriedOnly,
            boolean cruise,
            double coastOffset) {
        this.destination = destination;
        this.kind = kind == null ? Kind.ANY : kind;
        this.role = role == null ? Role.HELM : role;
        this.carriedOnly = carriedOnly;
        this.cruise = cruise;
        this.coastOffset = Double.isFinite(coastOffset) ? Math.max(0.0, Math.min(8.0, coastOffset)) : 0.0;
        this.ownBoat = ownBoat || carriedOnly;
        this.vehicleId = vehicleId;
        if (this.role == Role.PASSENGER && this.kind == Kind.MINECART) {
            throw new IllegalArgumentException("the passenger role only applies to boats");
        }
        if (cruise && this.kind == Kind.MINECART) {
            throw new IllegalArgumentException("a boat cruise needs a boat, not a minecart");
        }
    }

    /** Starts an interactive owner-steered boat cruise using the same launch, boarding, docking and retrieve path. */
    public static RideVehicleTask cruise(Kind kind, double coastOffset) {
        return new RideVehicleTask(Vec3.ZERO, kind, Role.HELM, false, null, false, true, coastOffset);
    }

    @Override
    public boolean ownsDropCollection() {
        return true;
    }

    @Override
    public String type() {
        return cruise ? "cruise_boat" : "ride_to";
    }

    public boolean cruise() {
        return cruise;
    }

    public boolean cruisePaused() {
        return cruisePaused;
    }

    @Override
    public boolean hasTimeout() {
        return role != Role.PASSENGER;
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (terminal != null) return terminal;
        CompanionEntity companion = c.companion();
        if (role == Role.PASSENGER) {
            return tickPassenger(c, companion);
        }
        if (++ticks > (cruise ? CRUISE_MAX_TICKS : MAX_TICKS)) {
            return fail(
                    cruise
                            ? "I could not finish the boat cruise in time"
                            : "I could not reach the destination by " + kindName() + " in time");
        }
        if (retrieving) {
            return tickRetrieve(c, companion);
        }
        Resolve resolved = resolveVehicle(c, companion);
        if (resolved == Resolve.WAITING) return TaskStatus.RUNNING;
        if (resolved == Resolve.FAILED) return fail(summary);
        if (!riding) {
            if (companion.getVehicle() == vehicle) {
                riding = true;
                boardedOnce = true;
            } else {
                if (!vehicle.getPassengers().isEmpty()) {
                    return fail("the " + label(vehicle) + " is occupied");
                }
                if (companion.distanceTo(vehicle) > 2.5
                        || !dev.friendai.world.movement.EntityApproach.hasContact(c, vehicle)) {
                    return switch (boardMover.tick(c, vehicle.position())) {
                        case ARRIVED, STUCK -> fail("I can't reach the " + label(vehicle));
                        default -> TaskStatus.RUNNING;
                    };
                }
                if (!companion.startRiding(vehicle)) {
                    return fail("I can't get on the " + label(vehicle));
                }
                riding = true;
                boardedOnce = true;
            }
        }
        if (!riding || companion.getVehicle() != vehicle) {
            if (boardedOnce) return fail("the " + label(vehicle) + " disappeared before I arrived");
            return TaskStatus.RUNNING;
        }
        if (vehicle instanceof AbstractBoat boat) {
            return tickBoat(c, companion, boat);
        }
        if (vehicle instanceof AbstractMinecart cart) {
            return tickCart(c, companion, cart);
        }
        return fail("I can't drive the " + label(vehicle));
    }

    private TaskStatus tickBoat(TaskContext c, CompanionEntity companion, AbstractBoat boat) {
        if (cruise) return tickCruise(c, companion, boat);
        if (!routeResolved) {
            WaterRoute.Result result = resolveBoatRoute(c, boat.blockPosition());
            routeResolved = true;
            if (result instanceof WaterRoute.Refused refused) {
                return fail(noWaterRoute(refused.reason()));
            }
            WaterRoute.Found found = (WaterRoute.Found) result;
            route = found.path();
            dockCell = found.dock();
            waypoint = Math.min(1, Math.max(0, route.size() - 1));
        }
        if (docking) {
            return finishDock(c, companion, boat);
        }
        boolean ready = pilotBoat(c, companion, boat);
        if (!ready) {
            if (!moved() && boat.getDeltaMovement().horizontalDistanceSqr() < 0.0004) {
                stalled++;
                if (stalled > STALLED_TICKS) return fail("the " + label(vehicle) + " stopped before the destination");
            } else {
                stalled = 0;
            }
            return TaskStatus.RUNNING;
        }
        docking = true;
        dockTicks = 0;
        return finishDock(c, companion, boat);
    }

    private TaskStatus tickCruise(TaskContext c, CompanionEntity companion, AbstractBoat boat) {
        if (docking) return finishDock(c, companion, boat);
        var owner = companion.owner().orElse(null);
        if (owner == null) return fail("I don't see the owner to cruise with");
        if (owner.level() != c.level()) return fail("the owner is in another dimension");
        if (!ownerBoarded) {
            if (owner.getVehicle() == boat) {
                ownerBoarded = true;
                cruiseHeading = boat.getYRot();
            } else {
                if (owner.getVehicle() != null) return fail("the owner is in another vehicle");
                releaseControls(boat);
                if (++cruiseWaitOwnerTicks > CRUISE_WAIT_OWNER_TICKS) {
                    return fail("the owner did not board the boat");
                }
                return TaskStatus.RUNNING;
            }
        }
        if (owner.getVehicle() != boat && !dockRequested) {
            return fail("the owner left the boat during the cruise");
        }
        if (cruisePaused) {
            releaseControls(boat);
            return TaskStatus.RUNNING;
        }
        if (dockRequested) {
            WaterRoute.Cell dock = nearestDock(c, boat.blockPosition());
            if (dock == null) return fail("there is no land nearby to dock");
            if (steerCruise(c, boat, new Vec3(dock.x() + 0.5, boat.getY(), dock.z() + 0.5), true)) {
                docking = true;
                dockTicks = 0;
                return finishDock(c, companion, boat);
            }
            return TaskStatus.RUNNING;
        }
        WaterRoute.Surface surface = surface(c.level(), boat.blockPosition().getY());
        if (!anyWaterAhead(surface, boat)) return fail("there is no open water ahead to cruise");
        steerCruise(c, boat, null, false);
        return TaskStatus.RUNNING;
    }

    private boolean steerCruise(TaskContext c, AbstractBoat boat, @Nullable Vec3 target, boolean allowDock) {
        double desiredYaw = target == null ? cruiseHeading : yawTo(boat.position(), target);
        double distance = target == null ? Double.POSITIVE_INFINITY : horizontalTo(boat.position(), target);
        double speed = boat.getDeltaMovement().horizontalDistance();
        if (allowDock && distance <= DOCK_DISTANCE && speed <= DOCK_SPEED) {
            releaseControls(boat);
            return true;
        }
        if (target == null) {
            desiredYaw = coastAdjustedYaw(c, boat, cruiseHeading);
            WaterRoute.Surface surface = surface(c.level(), boat.blockPosition().getY());
            if (!waterAhead(surface, boat, desiredYaw, 2.2)) {
                boolean turned = false;
                for (double offset : new double[] {-30, 30, -60, 60, 90, -90}) {
                    double candidate = cruiseHeading + offset;
                    if (waterAhead(surface, boat, candidate, 2.2)) {
                        desiredYaw = candidate;
                        cruiseHeading = candidate;
                        turned = true;
                        break;
                    }
                }
                if (!turned) {
                    releaseControls(boat);
                    return false;
                }
            }
        } else if (!waterAhead(surface(c.level(), boat.blockPosition().getY()), boat, desiredYaw, 1.4)) {
            desiredYaw = coastAdjustedYaw(c, boat, desiredYaw);
        }
        float diff = Mth.wrapDegrees((float) desiredYaw - boat.getYRot());
        float turn = Mth.clamp(diff, -MAX_TURN_DEGREES, MAX_TURN_DEGREES);
        float yaw = boat.getYRot() + turn;
        boat.setYRot(yaw);
        boat.setYHeadRot(yaw);
        double targetSpeed =
                allowDock ? Math.min(MAX_BOAT_SPEED, Math.max(0.0, (distance - 0.32) / 10.0)) : MAX_BOAT_SPEED;
        boolean forward =
                Math.abs(diff) < 70.0F && speed < targetSpeed && (!allowDock || distance > DOCK_DISTANCE * 0.7);
        boolean left = diff < -0.5F;
        boolean right = diff > 0.5F;
        boat.setInput(left, right, forward, false);
        boat.setPaddleState(forward || left || right, forward || left || right);
        double accel = 0.0;
        if (forward) {
            accel = FORWARD_ACCELERATION * Math.max(0.35, Math.cos(Math.toRadians(diff)));
        } else if (Math.abs(diff) > 5.0F) {
            accel = TURN_ACCELERATION;
        }
        if (accel > 0.0) {
            double radians = Math.toRadians(yaw);
            boat.setDeltaMovement(
                    boat.getDeltaMovement().add(-Math.sin(radians) * accel, 0.0, Math.cos(radians) * accel));
        }
        return false;
    }

    private double coastAdjustedYaw(TaskContext c, AbstractBoat boat, double heading) {
        double wanted = coastOverride > 0 ? coastOverride : coastOffset;
        if (wanted <= 0.0) return heading;
        WaterRoute.Surface surface = surface(c.level(), boat.blockPosition().getY());
        double right = landDistance(surface, boat.position(), heading, true);
        double left = landDistance(surface, boat.position(), heading, false);
        if (Double.isInfinite(right) && Double.isInfinite(left)) return heading;
        boolean useRight = right <= left;
        double distance = useRight ? right : left;
        if (Double.isInfinite(distance)) return heading;
        if (distance < wanted - 0.25) {
            return useRight ? heading - MAX_TURN_DEGREES : heading + MAX_TURN_DEGREES;
        }
        if (distance > wanted + 0.75) {
            return useRight ? heading + MAX_TURN_DEGREES : heading - MAX_TURN_DEGREES;
        }
        return heading;
    }

    private static double landDistance(WaterRoute.Surface surface, Vec3 from, double yaw, boolean right) {
        double radians = Math.toRadians(yaw);
        double dx = right ? -Math.cos(radians) : Math.cos(radians);
        double dz = right ? -Math.sin(radians) : Math.sin(radians);
        double limit = coastOffsetLimit();
        for (double d = 0.5; d <= limit; d += 0.5) {
            int x = (int) Math.floor(from.x + dx * d);
            int z = (int) Math.floor(from.z + dz * d);
            if (surface.land(x, z)) return d;
        }
        return Double.POSITIVE_INFINITY;
    }

    private static double coastOffsetLimit() {
        return COAST_SCAN + 8.0;
    }

    private boolean anyWaterAhead(WaterRoute.Surface surface, AbstractBoat boat) {
        for (double yaw = -180; yaw < 180; yaw += 45) {
            if (waterAhead(surface, boat, yaw, 1.6)) return true;
        }
        return false;
    }

    private boolean waterAhead(WaterRoute.Surface surface, AbstractBoat boat, double yaw, double distance) {
        double radians = Math.toRadians(yaw);
        for (double d = 0.8; d <= distance; d += 0.7) {
            int x = (int) Math.floor(boat.getX() - Math.sin(radians) * d);
            int z = (int) Math.floor(boat.getZ() + Math.cos(radians) * d);
            if (!surface.water(x, z)) return false;
        }
        return true;
    }

    private @Nullable WaterRoute.Cell nearestDock(TaskContext c, BlockPos origin) {
        WaterRoute.Surface surface = surface(c.level(), origin.getY());
        WaterRoute.Cell best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int dx = -12; dx <= 12; dx++) {
            for (int dz = -12; dz <= 12; dz++) {
                int x = origin.getX() + dx;
                int z = origin.getZ() + dz;
                if (!surface.water(x, z) || !besideLand(surface, x, z)) continue;
                double distance = dx * dx + dz * dz;
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = new WaterRoute.Cell(x, z);
                }
            }
        }
        return best;
    }

    private static boolean besideLand(WaterRoute.Surface surface, int x, int z) {
        return surface.land(x + 1, z) || surface.land(x - 1, z) || surface.land(x, z + 1) || surface.land(x, z - 1);
    }

    private static double yawTo(Vec3 from, Vec3 to) {
        return Math.toDegrees(Math.atan2(-(to.x - from.x), to.z - from.z));
    }

    public boolean turnCruise(boolean left, double degrees) {
        if (!cruise || cruisePaused) return false;
        double delta = Math.max(1.0, Math.min(90.0, degrees));
        cruiseHeading = wrapYaw(cruiseHeading + (left ? -delta : delta));
        return true;
    }

    public boolean followCruiseCoast(double offset) {
        if (!cruise || cruisePaused || offset < 1 || offset > 8) return false;
        coastOverride = offset;
        return true;
    }

    private double coastOverride = -1.0;

    public boolean pauseCruise() {
        if (!cruise || cruisePaused) return false;
        cruisePaused = true;
        return true;
    }

    public boolean resumeCruise() {
        if (!cruise || !cruisePaused) return false;
        cruisePaused = false;
        return true;
    }

    public boolean dockCruise() {
        if (!cruise || cruisePaused) return false;
        dockRequested = true;
        return true;
    }

    private static double wrapYaw(double yaw) {
        double wrapped = yaw % 360.0;
        if (wrapped >= 180.0) wrapped -= 360.0;
        if (wrapped < -180.0) wrapped += 360.0;
        return wrapped;
    }

    private TaskStatus finishDock(TaskContext c, CompanionEntity companion, AbstractBoat boat) {
        releaseControls(boat);
        if (++dockTicks > 30) {
            return fail("the " + label(vehicle) + " would not settle at the dock");
        }
        if (boat.getDeltaMovement().horizontalDistanceSqr() > 0.0025) {
            return TaskStatus.RUNNING;
        }
        if (!dockAndLeave(c, companion, boat)) {
            return fail(summary);
        }
        if (ownBoat && !retrieved) {
            retrieving = true;
            retrieveTicks = 0;
            retrieveCollector = null;
            retrieveOrigin = boat.position();
            ownedBoatDropIds.clear();
            return TaskStatus.RUNNING;
        }
        return arrive();
    }

    private TaskStatus tickRetrieve(TaskContext c, CompanionEntity companion) {
        if (++retrieveTicks > RETRIEVE_TICKS) {
            return fail("I couldn't retrieve my boat after landing");
        }
        if (vehicle instanceof AbstractBoat boat && boat.isAlive() && !boat.isRemoved()) {
            if (companion.getEyePosition().distanceTo(boat.getBoundingBox().getCenter()) > 4.4) {
                return fail("my boat drifted out of reach before I could pick it up");
            }
            retrieveOrigin = boat.position();
            Set<UUID> before = nearbyBoatDropIds(c.level(), retrieveOrigin);
            companion.hands().attack(boat);
            if (!boat.isAlive() || boat.isRemoved()) {
                for (ItemEntity item : c.level()
                        .getEntitiesOfClass(
                                ItemEntity.class,
                                new AABB(retrieveOrigin, retrieveOrigin).inflate(3.0),
                                e -> e.isAlive()
                                        && !e.isRemoved()
                                        && BOAT_ITEM.test(e.getItem())
                                        && !before.contains(e.getUUID()))) {
                    ownedBoatDropIds.add(item.getUUID());
                }
            }
            return TaskStatus.RUNNING;
        }
        if (retrieveCollector == null) {
            // Only drops created by breaking my own launched boat are ours; an unrelated matching drop is left alone.
            if (ownedBoatDropIds.isEmpty()) {
                return TaskStatus.RUNNING;
            }
            Vec3 origin = retrieveOrigin != null ? retrieveOrigin : companion.position();
            retrieveCollector = new DropCollector(origin, 6, BOAT_ITEM, Set.copyOf(ownedBoatDropIds));
        }
        if (retrieveCollector.tick(c) == DropCollector.State.COLLECTING) {
            return TaskStatus.RUNNING;
        }
        if (retrieveCollector.collected() <= 0) {
            return fail("I couldn't pick up my boat after landing");
        }
        retrieveCollector = null;
        retrieved = true;
        retrieving = false;
        summary = "arrived by boat at " + Math.round(destination.x) + " " + Math.round(destination.y) + " "
                + Math.round(destination.z) + " and retrieved the boat";
        terminal = TaskStatus.SUCCESS;
        return terminal;
    }

    private static Set<UUID> nearbyBoatDropIds(ServerLevel level, Vec3 around) {
        Set<UUID> ids = new HashSet<>();
        for (ItemEntity item : level.getEntitiesOfClass(
                ItemEntity.class,
                new AABB(around, around).inflate(3.0),
                e -> e.isAlive() && !e.isRemoved() && BOAT_ITEM.test(e.getItem()))) {
            ids.add(item.getUUID());
        }
        return ids;
    }

    private static Set<UUID> nearbyBoatItems(ServerLevel level, Vec3 around) {
        Set<UUID> ids = new HashSet<>();
        for (ItemEntity item : level.getEntitiesOfClass(
                ItemEntity.class,
                new AABB(around, around).inflate(12.0),
                e -> e.isAlive() && !e.isRemoved() && BOAT_ITEM.test(e.getItem()))) {
            ids.add(item.getUUID());
        }
        return ids;
    }

    private TaskStatus arrive() {
        summary = arrivedText();
        terminal = TaskStatus.SUCCESS;
        return terminal;
    }

    private String arrivedText() {
        if (cruise) {
            return ownBoat ? "docked after the boat cruise and retrieved the boat" : "docked after the boat cruise";
        }
        return "arrived by " + containerLabel() + " at " + Math.round(destination.x) + " " + Math.round(destination.y)
                + " " + Math.round(destination.z);
    }

    private String containerLabel() {
        return vehicle == null ? kindName() : label(vehicle);
    }

    private TaskStatus tickPassenger(TaskContext c, CompanionEntity companion) {
        if (++ticks > MAX_TICKS) {
            return fail("I could not ride with the owner in time");
        }
        var owner = companion.owner().orElse(null);
        if (owner == null) {
            return fail("I don't see the owner to ride with");
        }
        if (owner.level() != c.level()) {
            return fail("the owner is in another dimension");
        }
        Entity ownerVehicle = owner.getVehicle();
        if (!(ownerVehicle instanceof AbstractBoat boat)) {
            if (riding && boardedOnce) {
                return fail("the owner left the boat before the destination");
            }
            return fail("the owner is not in a boat to ride with");
        }
        if (boat.getFirstPassenger() != owner) {
            return fail("the owner is not rowing the boat");
        }
        List<Entity> passengers = boat.getPassengers();
        boolean alreadyAboard = companion.getVehicle() == boat;
        if (!alreadyAboard && passengers.size() >= 2) {
            return fail("the owner's boat has no free seat");
        }
        if (!alreadyAboard) {
            for (Entity passenger : passengers) {
                if (passenger != owner && passenger != companion) {
                    return fail("the owner's boat has no free seat");
                }
            }
        }
        vehicle = boat;
        vehicleId = boat.getUUID();
        if (companion.getVehicle() == boat) {
            riding = true;
            boardedOnce = true;
        } else if (!riding) {
            if (!alreadyAboard && passengers.size() >= 2) {
                return fail("the owner's boat has no free seat");
            }
            if (companion.distanceTo(boat) > 2.5) {
                return switch (boardMover.tick(c, boat.position())) {
                    case ARRIVED, STUCK -> fail("I can't reach the owner's boat");
                    default -> TaskStatus.RUNNING;
                };
            }
            if (!companion.startRiding(boat)) {
                return fail("the owner's boat has no free seat");
            }
            riding = true;
            boardedOnce = true;
            summary = "riding with the owner in their boat";
            return TaskStatus.RUNNING;
        }
        if (companion.getVehicle() != boat) {
            if (boardedOnce) {
                return fail("I was thrown from the owner's boat before the destination");
            }
            return TaskStatus.RUNNING;
        }
        if (owner.getVehicle() != boat) {
            return fail("the owner left the boat before the destination");
        }
        if (horizontalTo(boat.position(), destination) <= ARRIVE_DISTANCE
                && boat.getDeltaMovement().horizontalDistanceSqr() < 0.0004) {
            leavePassengerSafely(c, companion, boat);
            if (companion.getVehicle() == boat) {
                return fail("there is no safe place to get off the owner's boat");
            }
            summary = "arrived with the owner by boat";
            terminal = TaskStatus.SUCCESS;
            return terminal;
        }
        return TaskStatus.RUNNING;
    }

    private @Nullable AbstractBoat boatOrNull() {
        return vehicle instanceof AbstractBoat boat ? boat : null;
    }

    private void leavePassengerSafely(TaskContext c, CompanionEntity companion, @Nullable AbstractBoat boat) {
        if (companion.getVehicle() == null) return;
        if (boat != null) faceExitTowardLand(c, companion, boat);
        if (boat == null || safeDismountSpot(c, companion, boat)) {
            riding = false;
            companion.stopRiding();
        }
    }

    private enum Resolve {
        READY,
        WAITING,
        FAILED
    }

    private Resolve resolveVehicle(TaskContext c, CompanionEntity companion) {
        if (vehicleId == null) {
            Entity ridingNow = companion.getVehicle();
            if (ridingNow != null && matches(ridingNow)) {
                setVehicle(ridingNow);
                riding = true;
                boardedOnce = true;
                if (ownBoat && ridingNow instanceof AbstractBoat) launchedFromStock = true;
                return Resolve.READY;
            }
            if (launchPending) {
                return checkLaunchedBoat(c);
            }
            if (!carriedOnly) {
                List<Entity> found = c.level()
                        .getEntitiesOfClass(
                                Entity.class,
                                companion.getBoundingBox().inflate(SEARCH_RADIUS),
                                entity -> entity.isAlive() && matches(entity));
                if (!found.isEmpty()) {
                    found.sort(Comparator.comparingDouble(entity -> entity.distanceToSqr(companion)));
                    for (Entity entity : found) {
                        if (entity.getPassengers().isEmpty()) {
                            setVehicle(entity);
                            return Resolve.READY;
                        }
                    }
                    summary = "the " + label(found.getFirst()) + " is occupied";
                    return Resolve.FAILED;
                }
            }
            if (kind != Kind.MINECART && carriedBoats(companion) > 0) {
                return tryLaunchFromStock(c, companion);
            }
            summary = kind == Kind.MINECART
                    ? "I don't see an empty minecart nearby"
                    : "I don't see an empty " + kindName() + " nearby and I'm not carrying a boat";
            return Resolve.FAILED;
        }
        Entity entity = vehicleId == null ? null : c.level().getEntity(vehicleId);
        if (entity == null || !entity.isAlive() || !matches(entity)) {
            summary = "the " + kindName() + " is gone";
            vehicle = null;
            vehicleId = null;
            if (retrieving) retrieving = false;
            return Resolve.FAILED;
        }
        vehicle = entity;
        return Resolve.READY;
    }

    private Resolve tryLaunchFromStock(TaskContext c, CompanionEntity companion) {
        if (carriedBoats(companion) == 0) {
            summary = "I'm not carrying a boat";
            return Resolve.FAILED;
        }
        if (launchWater == null) {
            LaunchSite site = findLaunchSite(c, companion);
            if (site == null) {
                summary = "there is no water nearby to launch the boat";
                return Resolve.FAILED;
            }
            launchWater = site.water();
            launchAim = site.aim();
            launchStand = site.stand();
            if (!cruise) {
                WaterRoute.Result result = WaterRoute.search(
                        surface(c.level(), site.water().getY() + 1),
                        new WaterRoute.Cell(site.water().getX(), site.water().getZ()),
                        new WaterRoute.Cell((int) Math.floor(destination.x), (int) Math.floor(destination.z)),
                        1_200);
                if (result instanceof WaterRoute.Refused refused) {
                    summary = noWaterRoute(refused.reason());
                    return Resolve.FAILED;
                }
                WaterRoute.Found found = (WaterRoute.Found) result;
                route = found.path();
                dockCell = found.dock();
                waypoint = Math.min(1, Math.max(0, route.size() - 1));
            }
            routeResolved = true;
        }
        Vec3 standCenter = new Vec3(launchStand.getX() + 0.5, launchStand.getY(), launchStand.getZ() + 0.5);
        if (companion.position().distanceTo(standCenter) > 0.35) {
            if (standMover == null || standTarget == null || standTarget.distanceToSqr(standCenter) > 0.04) {
                if (standMover != null) standMover.stop(c);
                standMover = new MoveHelper(1.0, 0.35, false);
                standTarget = standCenter;
            }
            return switch (standMover.tick(c, standCenter)) {
                case MOVING -> {
                    summary = "I'm still reaching the water to launch the boat";
                    yield Resolve.WAITING;
                }
                case ARRIVED, STUCK -> {
                    standMover.stop(c);
                    standMover = null;
                    standTarget = null;
                    summary = "I can't reach the water to launch the boat";
                    yield Resolve.FAILED;
                }
            };
        }
        if (standMover != null) {
            standMover.stop(c);
            standMover = null;
            standTarget = null;
        }
        BlockPos aim = launchAim == null ? launchWater : launchAim;
        if (!companion.hands().canInteract(aim)) {
            summary = "the water at " + coords(aim) + " is " + ProtectionText.describe(c, aim);
            return Resolve.FAILED;
        }
        if (companion.getEyePosition().distanceTo(Vec3.atCenterOf(aim)) > Reach.DISTANCE) {
            summary = "I can't reach the water to launch the boat";
            return Resolve.FAILED;
        }
        ItemStack boatItem = takeBoatItem(companion);
        if (boatItem.isEmpty()) {
            summary = "I'm not carrying a boat";
            return Resolve.FAILED;
        }
        Set<UUID> before = nearbyBoatEntityIds(c.level(), Vec3.atCenterOf(aim));
        InteractionResult used = companion.hands().useBoatItem(boatItem, Vec3.atCenterOf(aim));
        AbstractBoat launched = used.consumesAction() ? findNewBoatNear(c.level(), aim, 4.0, before) : null;
        if (launched == null) {
            InventoryOps.insertOrDrop(companion, boatItem);
            summary = "the boat did not launch on the water at " + coords(aim);
            launchWater = null;
            launchAim = null;
            launchStand = null;
            launchSpot = null;
            return Resolve.FAILED;
        }
        launchPending = false;
        launchWater = null;
        launchAim = null;
        launchStand = null;
        launchSpot = null;
        setVehicle(launched);
        ownBoat = true;
        launchedFromStock = true;
        return Resolve.READY;
    }

    private static Set<UUID> nearbyBoatEntityIds(ServerLevel level, Vec3 around) {
        Set<UUID> ids = new HashSet<>();
        for (AbstractBoat boat : level.getEntitiesOfClass(
                AbstractBoat.class,
                new AABB(around, around).inflate(4.0),
                boat -> boat.isAlive() && !boat.isRemoved())) {
            ids.add(boat.getUUID());
        }
        return ids;
    }

    private static @Nullable AbstractBoat findNewBoatNear(
            ServerLevel level, BlockPos center, double radius, Set<UUID> before) {
        List<AbstractBoat> boats = level.getEntitiesOfClass(
                AbstractBoat.class,
                new AABB(center).inflate(radius),
                boat -> boat.isAlive()
                        && !boat.isRemoved()
                        && boat.getPassengers().isEmpty()
                        && !before.contains(boat.getUUID()));
        return boats.stream()
                .min(Comparator.comparingDouble(boat -> boat.distanceToSqr(Vec3.atCenterOf(center))))
                .orElse(null);
    }

    private Resolve checkLaunchedBoat(TaskContext c) {
        if (launchSpot == null) {
            launchPending = false;
            summary = "the boat did not launch";
            return Resolve.FAILED;
        }
        AbstractBoat spawned = findEmptyBoatNear(c.level(), launchSpot, 3.5);
        if (spawned != null) {
            launchPending = false;
            launchWater = null;
            launchAim = null;
            launchStand = null;
            launchSpot = null;
            setVehicle(spawned);
            ownBoat = true;
            launchedFromStock = true;
            return Resolve.READY;
        }
        if (++launchTicks > WAIT_SPAWN_TICKS) {
            launchPending = false;
            summary = "the boat did not launch on the water at " + coords(launchSpot);
            launchSpot = null;
            return Resolve.FAILED;
        }
        summary = "the boat is launching";
        return Resolve.WAITING;
    }

    private record LaunchSite(BlockPos water, BlockPos stand, BlockPos aim) {}

    private @Nullable LaunchSite findLaunchSite(TaskContext c, CompanionEntity companion) {
        ServerLevel level = c.level();
        BlockPos origin = companion.blockPosition();
        LaunchSite best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int dx = -LAUNCH_RADIUS; dx <= LAUNCH_RADIUS; dx++) {
            for (int dz = -LAUNCH_RADIUS; dz <= LAUNCH_RADIUS; dz++) {
                if (dx * dx + dz * dz > LAUNCH_RADIUS * LAUNCH_RADIUS) continue;
                for (int dy = -1; dy <= 1; dy++) {
                    BlockPos water = new BlockPos(origin.getX() + dx, origin.getY() + dy, origin.getZ() + dz);
                    if (!level.hasChunkAt(water)) continue;
                    if (!level.getFluidState(water).is(FluidTags.WATER)) continue;
                    if (level.getFluidState(water.above()).is(FluidTags.WATER)) continue;
                    for (Direction side : Direction.Plane.HORIZONTAL) {
                        BlockPos bank = water.relative(side);
                        BlockState bankState = level.getBlockState(bank);
                        if (!bankState.isSolid() || !bankState.getFluidState().isEmpty()) continue;
                        BlockPos stand = bank.above();
                        BlockPos backBank = bank.relative(side);
                        BlockState backState = level.getBlockState(backBank);
                        BlockPos backStand = backBank.above();
                        BlockState backStandState = level.getBlockState(backStand);
                        if (backState.isSolid()
                                && backState.getFluidState().isEmpty()
                                && (backStandState.isAir() || backStandState.canBeReplaced())) {
                            // Step one block back so the newly launched hull cannot overlap the companion.
                            stand = backStand;
                        }
                        BlockState standState = level.getBlockState(stand);
                        if (!standState.isAir() && !standState.canBeReplaced()) continue;
                        BlockPos aim = water.relative(side.getOpposite());
                        if (!level.getFluidState(aim).is(FluidTags.WATER)) aim = water;
                        double distance = origin.distSqr(bank);
                        if (distance < bestDistance) {
                            bestDistance = distance;
                            best = new LaunchSite(water.immutable(), stand.immutable(), aim.immutable());
                        }
                    }
                }
            }
        }
        return best;
    }

    private static @Nullable AbstractBoat findEmptyBoatNear(ServerLevel level, BlockPos center, double radius) {
        List<AbstractBoat> boats = level.getEntitiesOfClass(
                AbstractBoat.class,
                new AABB(center).inflate(radius),
                boat -> boat.isAlive()
                        && !boat.isRemoved()
                        && boat.getPassengers().isEmpty());
        return boats.stream()
                .min(Comparator.comparingDouble(boat -> boat.distanceToSqr(Vec3.atCenterOf(center))))
                .orElse(null);
    }

    private static int carriedBoats(CompanionEntity companion) {
        return InventoryOps.count(companion.inventory(), BOAT_ITEM);
    }

    private static ItemStack takeBoatItem(CompanionEntity companion) {
        List<ItemStack> removed = InventoryOps.remove(companion.inventory(), BOAT_ITEM, 1);
        return removed.isEmpty() ? ItemStack.EMPTY : removed.getFirst();
    }

    /**
     * Docks and leaves the boat through vanilla dismount rules. The companion's own position is moved by
     * {@link CompanionEntity#stopRiding()} using the boat's {@code getDismountLocationForPassenger}; a spot in water
     * or lava is refused.
     */
    private boolean dockAndLeave(TaskContext c, CompanionEntity companion, AbstractBoat boat) {
        releaseControls(boat);
        faceExitTowardLand(c, companion, boat);
        companion.stopRiding();
        riding = false;
        if (companion.isInWater() || companion.isInLava() || companion.isOnFire()) {
            summary = "I arrived, but there is no safe place to get off the " + label(boat);
            return false;
        }
        return true;
    }

    private String noWaterRoute(WaterRoute.Reason reason) {
        return "there is no water route to the destination (" + reason.name().toLowerCase(Locale.ROOT) + ")";
    }

    private TaskStatus tickCart(TaskContext c, CompanionEntity companion, AbstractMinecart cart) {
        if (horizontalTo(cart.position(), destination) <= 3.0 && Math.abs(cart.getY() - destination.y) <= 1.5) {
            if (companion.getVehicle() == cart) companion.stopRiding();
            if (companion.isInWater() || companion.isInLava()) {
                return fail("I arrived, but there is no safe place to get off the " + label(cart));
            }
            summary = "arrived by " + label(cart) + " at " + Math.round(destination.x) + " " + Math.round(destination.y)
                    + " " + Math.round(destination.z);
            terminal = TaskStatus.SUCCESS;
            return terminal;
        }
        steerCart(cart);
        if (!moved() && cart.getDeltaMovement().horizontalDistanceSqr() < 0.0004) {
            stalled++;
            if (stalled > STALLED_TICKS) return fail("the " + label(cart) + " stopped before the destination");
        } else {
            stalled = 0;
        }
        return TaskStatus.RUNNING;
    }

    private double horizontalTo(Vec3 position, Vec3 target) {
        double dx = position.x - target.x;
        double dz = position.z - target.z;
        return Math.sqrt(dx * dx + dz * dz);
    }

    private void setVehicle(Entity entity) {
        vehicle = entity;
        vehicleId = entity.getUUID();
    }

    private boolean matches(Entity entity) {
        return switch (kind) {
            case ANY -> entity instanceof AbstractBoat || entity instanceof AbstractMinecart;
            case BOAT -> entity instanceof AbstractBoat;
            case MINECART -> entity instanceof AbstractMinecart;
        };
    }

    private WaterRoute.Result resolveBoatRoute(TaskContext c, BlockPos boatPos) {
        int surfaceY = boatPos.getY();
        WaterRoute.Surface surface = surface(c.level(), surfaceY);
        WaterRoute.Cell start = new WaterRoute.Cell(boatPos.getX(), boatPos.getZ());
        WaterRoute.Cell goal = new WaterRoute.Cell((int) Math.floor(destination.x), (int) Math.floor(destination.z));
        return WaterRoute.search(surface, start, goal, 1_200);
    }

    /**
     * The water surface at a boat's own height: a cell has water if either the boat level or the block beneath it is
     * water, and has land beside it if the block beneath the water surface is a solid non-water block.
     */
    private static WaterRoute.Surface surface(ServerLevel level, int surfaceY) {
        return new WaterRoute.Surface() {
            @Override
            public boolean water(int x, int z) {
                return level.getFluidState(new BlockPos(x, surfaceY, z)).is(FluidTags.WATER)
                        || level.getFluidState(new BlockPos(x, surfaceY - 1, z)).is(FluidTags.WATER);
            }

            @Override
            public boolean land(int x, int z) {
                BlockPos bank = new BlockPos(x, surfaceY - 1, z);
                BlockState state = level.getBlockState(bank);
                return state.isSolid() && !level.getFluidState(bank).is(FluidTags.WATER);
            }
        };
    }

    /**
     * Steers the boat like a player at the oars: turn in steps, add the vanilla forward impulse only while the
     * waypoint is ahead, and throttle down before the dock so the hull coasts to the bank. Returns true when the
     * boat is at the dock slowly enough to use vanilla dismount rules.
     */
    private boolean pilotBoat(TaskContext c, CompanionEntity companion, AbstractBoat boat) {
        if (boatRouteDock() == null) {
            return false;
        }
        Vec3 target = dockTarget();
        if (!route.isEmpty()) {
            while (waypoint + 1 < route.size()) {
                WaterRoute.Cell cell = route.get(waypoint);
                if (horizontalTo(boat.position(), new Vec3(cell.x() + 0.5, boat.getY(), cell.z() + 0.5)) < 1.15) {
                    waypoint++;
                    continue;
                }
                target = new Vec3(cell.x() + 0.5, boat.getY(), cell.z() + 0.5);
                break;
            }
            if (waypoint >= route.size() - 1) {
                WaterRoute.Cell dock = route.get(route.size() - 1);
                target = new Vec3(dock.x() + 0.5, boat.getY(), dock.z() + 0.5);
            }
        }
        double dx = target.x - boat.getX();
        double dz = target.z - boat.getZ();
        double distance = Math.hypot(dx, dz);
        double speed = boat.getDeltaMovement().horizontalDistance();
        if (distance <= DOCK_DISTANCE && speed <= DOCK_SPEED) {
            releaseControls(boat);
            return true;
        }
        float desiredYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float diff = Mth.wrapDegrees(desiredYaw - boat.getYRot());
        float turn = Mth.clamp(diff, -MAX_TURN_DEGREES, MAX_TURN_DEGREES);
        float yaw = boat.getYRot() + turn;
        boat.setYRot(yaw);
        boat.setYHeadRot(yaw);
        double targetSpeed = Math.min(MAX_BOAT_SPEED, Math.max(0.0, (distance - 0.32) / 10.0));
        boolean forward = Math.abs(diff) < 55.0F && speed < targetSpeed && distance > DOCK_DISTANCE * 0.7;
        boolean left = diff < -0.5F;
        boolean right = diff > 0.5F;
        boat.setInput(left, right, forward, false);
        boat.setPaddleState(forward || left || right, forward || left || right);
        double accel = 0.0;
        if (forward) {
            accel = FORWARD_ACCELERATION * Math.max(0.35, Math.cos(Math.toRadians(diff)));
        } else if (Math.abs(diff) > 5.0F) {
            accel = TURN_ACCELERATION;
        }
        if (accel > 0.0) {
            double radians = Math.toRadians(yaw);
            boat.setDeltaMovement(
                    boat.getDeltaMovement().add(-Math.sin(radians) * accel, 0.0, Math.cos(radians) * accel));
        }
        return false;
    }

    private @Nullable WaterRoute.Cell boatRouteDock() {
        return dockCell;
    }

    private Vec3 dockTarget() {
        if (dockCell != null) {
            return new Vec3(dockCell.x() + 0.5, destination.y, dockCell.z() + 0.5);
        }
        return destination;
    }

    private void releaseControls(AbstractBoat boat) {
        boat.setInput(false, false, false, false);
        boat.setPaddleState(false, false);
    }

    private void steerCart(AbstractMinecart cart) {
        // A player cannot steer a minecart once seated: give a push only while it has slowed to a stop and let
        // vanilla rail physics carry it, instead of overriding the cart's velocity every tick.
        if (cart.getDeltaMovement().horizontalDistanceSqr() > 0.0025) return;
        double dx = destination.x - cart.getX();
        double dz = destination.z - cart.getZ();
        double length = Math.hypot(dx, dz);
        if (length > 1.0e-4) {
            double speed = Math.min(CART_STEP, Math.max(0.05, length * 0.15));
            cart.setDeltaMovement(dx / length * speed, cart.getDeltaMovement().y, dz / length * speed);
        }
    }

    private boolean moved() {
        Vec3 now = vehicle == null ? null : vehicle.position();
        boolean moved = lastPosition == null || now == null || now.distanceToSqr(lastPosition) > 0.001;
        lastPosition = now;
        return moved;
    }

    /** Points the rider at the nearest solid bank beside the hull, so vanilla dismount escape faces land. */
    private void faceExitTowardLand(TaskContext c, CompanionEntity companion, AbstractBoat boat) {
        BlockPos boatPos = boat.blockPosition();
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos land = boatPos.relative(dir);
            BlockState state = c.level().getBlockState(land);
            if (!state.isSolid() || !state.getFluidState().isEmpty()) {
                land = land.below();
                state = c.level().getBlockState(land);
            }
            if (!state.isSolid() || !state.getFluidState().isEmpty()) continue;
            double tx = land.getX() + 0.5 - boat.getX();
            double tz = land.getZ() + 0.5 - boat.getZ();
            if (tx * tx + tz * tz < 1.0E-4) continue;
            float yaw = (float) Math.toDegrees(Math.atan2(-tx, tz));
            companion.setYRot(yaw);
            companion.setYHeadRot(yaw);
            return;
        }
        companion.setYRot(boat.getYRot());
        companion.setYHeadRot(boat.getYRot());
    }

    private boolean safeDismountSpot(TaskContext c, CompanionEntity companion, AbstractBoat boat) {
        Vec3 exit = boat.getDismountLocationForPassenger(companion);
        BlockPos at = new BlockPos((int) Math.floor(exit.x), (int) Math.floor(exit.y), (int) Math.floor(exit.z));
        FluidState fluid = c.level().getFluidState(at);
        if (fluid.is(FluidTags.WATER) || fluid.is(FluidTags.LAVA)) return false;
        FluidState below = c.level().getFluidState(at.below());
        if (below.is(FluidTags.WATER) || below.is(FluidTags.LAVA)) return false;
        return c.level().getBlockState(at.below()).isSolid();
    }

    private TaskStatus fail(String reason) {
        summary = reason;
        failed = true;
        if (vehicle instanceof AbstractBoat boat) releaseControls(boat);
        terminal = TaskStatus.FAILED;
        return terminal;
    }

    private String kindName() {
        return switch (kind) {
            case BOAT -> "boat";
            case MINECART -> "minecart";
            case ANY -> "boat or minecart";
        };
    }

    private static String label(Entity entity) {
        return entity.getType().toString().replace("entity.minecraft.", "").replace('_', ' ');
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    @Override
    public void stop(TaskContext c) {
        Entity entity = vehicle != null
                ? vehicle
                : (vehicleId == null ? null : c.level().getEntity(vehicleId));
        if (entity instanceof AbstractBoat boat) {
            releaseControls(boat);
            if (c.companion().getVehicle() == boat && safeDismountSpot(c, c.companion(), boat)) {
                riding = false;
                c.companion().stopRiding();
            }
        }
        boardMover.stop(c);
        if (standMover != null) {
            standMover.stop(c);
            standMover = null;
            standTarget = null;
        }
        if (retrieveCollector != null) {
            retrieveCollector.stop(c);
            retrieveCollector = null;
        }
        retrieving = false;
        docking = false;
    }

    /** Restores an automatic owned-boat leg from the same v1 checkpoint shape as the explicit ride task. */
    static Optional<RideVehicleTask> restore(String data, boolean carriedOnly) {
        if (data == null || data.isBlank()) return Optional.empty();
        try {
            String[] p = data.split("\\|", -1);
            if (p.length != 8 || !"v1".equals(p[0])) return Optional.empty();
            double x = Double.parseDouble(p[1]);
            double y = Double.parseDouble(p[2]);
            double z = Double.parseDouble(p[3]);
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return Optional.empty();
            Kind kind = Kind.parse(p[4]);
            Role role = Role.parse(p[5]);
            if (!(p[6].equals("true") || p[6].equals("false"))) return Optional.empty();
            boolean ownBoat = Boolean.parseBoolean(p[6]);
            UUID vehicleId = p[7].isBlank() ? null : UUID.fromString(p[7]);
            return Optional.of(new RideVehicleTask(new Vec3(x, y, z), kind, role, ownBoat, vehicleId, carriedOnly));
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }

    @Override
    public String saveData() {
        if (cruise) {
            return "v2|" + kind.name() + "|" + coastOffset + "|" + (ownBoat || launchedFromStock) + "|"
                    + (vehicleId == null ? "" : vehicleId.toString()) + "|" + cruisePaused + "|" + cruiseHeading + "|"
                    + ownerBoarded + "|" + (coastOverride > 0 ? coastOverride : 0.0);
        }
        if (!Double.isFinite(destination.x) || !Double.isFinite(destination.y) || !Double.isFinite(destination.z)) {
            return null;
        }
        return "v1|" + destination.x + "|" + destination.y + "|" + destination.z + "|" + kind.name() + "|"
                + role.name() + "|" + (ownBoat || launchedFromStock) + "|"
                + (vehicleId == null ? "" : vehicleId.toString());
    }

    static Optional<RideVehicleTask> restoreCruise(String data) {
        if (data == null || data.isBlank()) return Optional.empty();
        try {
            String[] p = data.split("\\|", -1);
            if (p.length < 9 || !"v2".equals(p[0])) return Optional.empty();
            Kind kind = Kind.parse(p[1]);
            double offset = Double.parseDouble(p[2]);
            boolean own = Boolean.parseBoolean(p[3]);
            UUID id = p[4].isBlank() ? null : UUID.fromString(p[4]);
            boolean paused = Boolean.parseBoolean(p[5]);
            double heading = Double.parseDouble(p[6]);
            boolean boarded = Boolean.parseBoolean(p[7]);
            double override = Double.parseDouble(p[8]);
            if (!Double.isFinite(offset) || !Double.isFinite(heading) || !Double.isFinite(override)) {
                return Optional.empty();
            }
            RideVehicleTask task = new RideVehicleTask(Vec3.ZERO, kind, Role.HELM, own, id, false, true, offset);
            task.cruisePaused = paused;
            task.cruiseHeading = heading;
            task.ownerBoarded = boarded;
            if (override > 0) task.coastOverride = override;
            return Optional.of(task);
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }

    @Override
    public String describe() {
        if (cruise) return cruisePaused ? "waiting at the helm of the boat" : "cruising in a boat";
        return role == Role.PASSENGER
                ? "riding with the owner in their boat"
                : "riding a " + kindName() + " to " + Math.round(destination.x) + " " + Math.round(destination.y) + " "
                        + Math.round(destination.z);
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
