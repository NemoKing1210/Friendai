package dev.friendai.features.navigation.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.movement.MoveHelper;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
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
    private int stalled;
    private int ticks;
    private Vec3 lastPosition;
    private double boatGain = 1.0;
    private double lastBoatSpeed;
    private String summary = "";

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
            if (boardedOnce)
                return fail("the " + label(vehicle) + " disappeared before I arrived [ticks=" + ticks + " riding="
                        + riding + " veh=" + companion.getVehicle() + " pos=" + vehicle.position() + " dest="
                        + destination + "]");
            return TaskStatus.RUNNING;
        }
        if (horizontalDistance() <= arriveDistance()) {
            dock(companion);
            if (!failed) {
                summary = "arrived by " + label(vehicle) + " at " + Math.round(destination.x) + " "
                        + Math.round(destination.y) + " " + Math.round(destination.z);
                return TaskStatus.SUCCESS;
            }
            return TaskStatus.FAILED;
        }
        if (vehicle instanceof AbstractBoat boat) {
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
        double dx = vehicle.getX() - destination.x;
        double dz = vehicle.getZ() - destination.z;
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

    private void steerBoat(AbstractBoat boat) {
        if (lastPosition != null && lastBoatSpeed > 1.0e-4) {
            double actual = boat.position().distanceTo(lastPosition);
            double factor = actual / lastBoatSpeed;
            if (factor > 0.01 && factor < 1.2) {
                boatGain = Math.max(0.5, Math.min(40.0, 0.7 * boatGain + 0.3 / factor));
            }
        }
        double dx = destination.x - boat.getX();
        double dz = destination.z - boat.getZ();
        double length = Math.hypot(dx, dz);
        if (length > 1.0e-4) {
            float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            boat.setYRot(yaw);
            boat.setYHeadRot(yaw);
            double desired = Math.min(BOAT_STEP, Math.max(0.05, length * 0.12));
            lastBoatSpeed = desired * boatGain;
            boat.setDeltaMovement(dx / length * lastBoatSpeed, boat.getDeltaMovement().y, dz / length * lastBoatSpeed);
        }
        boat.setPaddleState(true, true);
        boat.setInput(false, false, true, false);
    }

    private void steerCart(AbstractMinecart cart) {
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
            boat.setDeltaMovement(Vec3.ZERO);
        }
        companion.stopRiding();
        if (companion.isInWater() || companion.isInLava()) {
            fail("I arrived, but there is no safe place to get off the " + label(vehicle));
        }
    }

    private TaskStatus fail(String reason) {
        summary = reason;
        failed = true;
        return TaskStatus.FAILED;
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
            boat.setDeltaMovement(Vec3.ZERO);
        }
        boardMover.stop(c);
        if (c.companion().getVehicle() == entity && entity != null && failed)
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
