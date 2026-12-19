package dev.friendai.features.navigation.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.navigation.WaterRoute;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.movement.MoveHelper;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** Boards a real empty boat or minecart, travels to a destination, and dismounts safely. */
public final class RideVehicleTask implements Task {
    public enum Kind {
        ANY,
        BOAT,
        MINECART;

        public static Kind parse(String raw) {
            if (raw == null || raw.isBlank()) return ANY;
            return switch (raw.toLowerCase(Locale.ROOT)) {
                case "boat", "chest_boat" -> BOAT;
                case "minecart", "chest_minecart" -> MINECART;
                default -> throw new IllegalArgumentException("vehicle must be boat or minecart");
            };
        }
    }

    private static final double SEARCH_RADIUS = 8.0;
    private static final double ARRIVE_DISTANCE = 1.5;
    private static final double BOAT_STEP = 0.4;
    private static final double CART_STEP = 0.25;
    private static final int STALLED_TICKS = 160;
    private static final int MAX_TICKS = 1_200;

    private final Vec3 destination;
    private final Kind kind;
    private final MoveHelper boardMover = new MoveHelper(1.0, 2.5);
    private @Nullable UUID vehicleId;
    private @Nullable Entity vehicle;
    private boolean riding;
    private boolean boardedOnce;
    private boolean failed;
    private TaskStatus terminal;
    private int stalled;
    private int ticks;
    private Vec3 lastPosition;
    private String summary = "";
    private boolean boatRouteResolved;
    private List<WaterRoute.Cell> boatRoute = List.of();
    private WaterRoute.Cell boatDock;
    private int boatWaypoint;

    public RideVehicleTask(Vec3 destination, Kind kind) {
        this.destination = destination;
        this.kind = kind == null ? Kind.ANY : kind;
    }

    @Override
    public String type() {
        return "ride_to";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (terminal != null) return terminal;
        CompanionEntity companion = c.companion();
        if (++ticks > MAX_TICKS) {
            return fail("I could not reach the destination by " + kindName() + " in time");
        }
        if (!resolveVehicle(c, companion)) {
            return fail(summary);
        }
        if (!riding) {
            if (companion.getVehicle() == vehicle) {
                riding = true;
                boardedOnce = true;
            } else {
                if (vehicle.getPassengers().stream().anyMatch(p -> p != companion)) {
                    return fail("the " + label(vehicle) + " is occupied");
                }
                if (companion.distanceTo(vehicle) > 2.5) {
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
        if (horizontalDistance() <= arriveDistance()
                && (kind != Kind.MINECART || Math.abs(vehicle.getY() - destination.y) <= 1.5)) {
            dock(companion);
            if (!failed) {
                summary = "arrived by " + label(vehicle) + " at " + Math.round(destination.x) + " "
                        + Math.round(destination.y) + " " + Math.round(destination.z);
                terminal = TaskStatus.SUCCESS;
                return terminal;
            }
            terminal = TaskStatus.FAILED;
            return terminal;
        }
        if (vehicle instanceof AbstractBoat boat) {
            if (!boatRouteResolved) {
                WaterRoute.Result result = resolveBoatRoute(c, boat);
                boatRouteResolved = true;
                if (result instanceof WaterRoute.Refused refused) {
                    return fail("there is no water route to the destination ("
                            + refused.reason().name().toLowerCase(Locale.ROOT) + ")");
                }
                WaterRoute.Found found = (WaterRoute.Found) result;
                boatRoute = found.path();
                boatDock = found.dock();
                boatWaypoint = Math.min(1, Math.max(0, boatRoute.size() - 1));
            }
            steerBoat(boat);
        } else if (vehicle instanceof AbstractMinecart cart) {
            steerCart(cart);
        } else {
            return fail("I can't drive the " + label(vehicle));
        }
        if (!moved() && vehicle.getDeltaMovement().horizontalDistanceSqr() < 0.0004) {
            stalled++;
            if (stalled > STALLED_TICKS) return fail("the " + label(vehicle) + " stopped before the destination");
        } else {
            stalled = 0;
        }
        return TaskStatus.RUNNING;
    }

    private double arriveDistance() {
        return kind == Kind.MINECART ? 3.0 : ARRIVE_DISTANCE;
    }

    private double horizontalDistance() {
        double targetX = destination.x;
        double targetZ = destination.z;
        if (boatDock != null) {
            targetX = boatDock.x() + 0.5;
            targetZ = boatDock.z() + 0.5;
        }
        double dx = vehicle.getX() - targetX;
        double dz = vehicle.getZ() - targetZ;
        return Math.sqrt(dx * dx + dz * dz);
    }

    private boolean resolveVehicle(TaskContext c, CompanionEntity companion) {
        if (vehicleId == null) {
            Entity ridingNow = companion.getVehicle();
            if (ridingNow != null && matches(ridingNow)) {
                setVehicle(ridingNow);
                riding = true;
                boardedOnce = true;
                return true;
            }
            List<Entity> found = c.level()
                    .getEntitiesOfClass(
                            Entity.class,
                            companion.getBoundingBox().inflate(SEARCH_RADIUS),
                            entity -> entity.isAlive() && matches(entity));
            if (found.isEmpty()) {
                summary = "I don't see an empty " + kindName() + " nearby";
                return false;
            }
            found.sort(Comparator.comparingDouble(entity -> entity.distanceToSqr(companion)));
            for (Entity entity : found) {
                if (entity.getPassengers().isEmpty()) {
                    setVehicle(entity);
                    return true;
                }
            }
            summary = "the " + label(found.getFirst()) + " is occupied";
            return false;
        }
        Entity entity = c.level().getEntity(vehicleId);
        if (entity == null || !entity.isAlive() || !matches(entity)) {
            summary = "the " + kindName() + " is gone";
            vehicle = null;
            return false;
        }
        vehicle = entity;
        return true;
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

    private WaterRoute.Result resolveBoatRoute(TaskContext c, AbstractBoat boat) {
        BlockPos boatPos = boat.blockPosition();
        int baseY = boatPos.getY();
        WaterRoute.Surface surface = new WaterRoute.Surface() {
            @Override
            public boolean water(int x, int z) {
                return c.level().getFluidState(new BlockPos(x, baseY, z)).is(FluidTags.WATER)
                        || c.level()
                                .getFluidState(new BlockPos(x, baseY - 1, z))
                                .is(FluidTags.WATER);
            }

            @Override
            public boolean land(int x, int z) {
                BlockPos bank = new BlockPos(x, baseY - 1, z);
                var state = c.level().getBlockState(bank);
                return !state.isAir() && !c.level().getFluidState(bank).is(FluidTags.WATER);
            }
        };
        WaterRoute.Cell start = new WaterRoute.Cell(boatPos.getX(), boatPos.getZ());
        WaterRoute.Cell goal = new WaterRoute.Cell((int) Math.floor(destination.x), (int) Math.floor(destination.z));
        return WaterRoute.search(surface, start, goal, 1_200);
    }

    private void steerBoat(AbstractBoat boat) {
        double targetX = destination.x;
        double targetZ = destination.z;
        if (!boatRoute.isEmpty()) {
            while (boatWaypoint + 1 < boatRoute.size()) {
                WaterRoute.Cell cell = boatRoute.get(boatWaypoint);
                double wx = cell.x() + 0.5;
                double wz = cell.z() + 0.5;
                if (Math.hypot(wx - boat.getX(), wz - boat.getZ()) < 1.2) {
                    boatWaypoint++;
                    continue;
                }
                targetX = wx;
                targetZ = wz;
                break;
            }
            if (boatWaypoint >= boatRoute.size() - 1 && boatWaypoint > 0) {
                WaterRoute.Cell cell = boatRoute.get(boatRoute.size() - 1);
                targetX = cell.x() + 0.5;
                targetZ = cell.z() + 0.5;
            }
        }
        double dx = targetX - boat.getX();
        double dz = targetZ - boat.getZ();
        if (Math.hypot(dx, dz) > 1.0e-4) {
            float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            boat.setYRot(yaw);
            boat.setYHeadRot(yaw);
        }
        // Real player input: vanilla boat physics advances the hull, turns its heading and responds to water.
        boat.setInput(false, false, true, false);
        boat.setPaddleState(true, true);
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

    private void dock(CompanionEntity companion) {
        if (vehicle instanceof AbstractBoat boat) {
            boat.setPaddleState(false, false);
            boat.setInput(false, false, false, false);
        }
        Vec3 exit = vehicle.getDismountLocationForPassenger(companion);
        companion.stopRiding();
        if (exit != null) companion.setPos(exit.x, exit.y, exit.z);
        if (companion.isInWater() || companion.isInLava()) {
            fail("I arrived, but there is no safe place to get off the " + label(vehicle));
        }
    }

    private TaskStatus fail(String reason) {
        summary = reason;
        failed = true;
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

    @Override
    public void stop(TaskContext c) {
        Entity entity = vehicle != null
                ? vehicle
                : (vehicleId == null ? null : c.level().getEntity(vehicleId));
        if (entity instanceof AbstractBoat boat) {
            boat.setPaddleState(false, false);
            boat.setInput(false, false, false, false);
        }
        boardMover.stop(c);
        if (c.companion().getVehicle() == entity && entity != null)
            c.companion().stopRiding();
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public String describe() {
        return "riding a " + kindName() + " to " + Math.round(destination.x) + " " + Math.round(destination.y) + " "
                + Math.round(destination.z);
    }
}
