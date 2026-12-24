package dev.friendai.features.animals.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.movement.EntityApproach;
import java.util.Comparator;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.animal.equine.Llama;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.monster.Strider;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Steers a rideable mob to a destination with its own movement controls and physics: horses, camels, donkeys, mules
 * and llamas through their move control, saddled pigs and striders through forward rider input. Water, lava, hurt,
 * a tall obstacle, a stall or a missing mount dismounts and reports the reason instead of teleporting.
 */
public final class RideMountTask implements Task {
    private static final double SEARCH_RADIUS = 10.0;
    private static final double APPROACH_REACH = 3.0;
    private static final double ARRIVE_DISTANCE = 2.5;
    private static final int MAX_TICKS = 2_400;
    private static final int JUMP_COOLDOWN_TICKS = 12;
    private static final int STALLED_TICKS = 140;
    private static final double LOOK_AHEAD = 1.25;

    private final Vec3 destination;
    private final @Nullable EntityType<?> type;
    private Mob mount;
    private EntityApproach approach;
    private boolean riding;
    private boolean finished;
    private boolean failed;
    private int ticks;
    private int stalled;
    private int jumpCooldown;
    private float lastHealth = Float.NaN;
    private Vec3 lastPosition;
    private String summary = "";

    public RideMountTask(Vec3 destination, @Nullable EntityType<?> type) {
        if (destination == null
                || !Double.isFinite(destination.x)
                || !Double.isFinite(destination.y)
                || !Double.isFinite(destination.z)) {
            throw new IllegalArgumentException("destination must be finite");
        }
        this.destination = destination;
        this.type = type;
    }

    @Override
    public String type() {
        return "ride_mount";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (failed) return TaskStatus.FAILED;
        if (finished) return TaskStatus.SUCCESS;
        if (++ticks > MAX_TICKS) return abort(c, "I could not reach the destination on the mount in time");
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (!level.hasChunkAt(BlockPos.containing(destination))) {
            return abort(c, "the destination is not loaded");
        }
        if (mount == null) {
            mount = findMount(c, level);
            if (mount == null)
                return abort(c, "there is no rideable " + (type == null ? "mount" : typeId(type)) + " nearby");
        }
        if (!mount.isAlive() || mount.isRemoved() || mount.level() != level) {
            return abort(c, "the " + label(mount) + " is gone");
        }
        if (!riding) {
            if (companion.getVehicle() == mount) {
                riding = true;
                lastHealth = mount.getHealth();
                lastPosition = mount.position();
            } else {
                if (approach == null) {
                    approach = new EntityApproach(APPROACH_REACH);
                    approach.reset(c);
                }
                switch (approach.tick(c, mount)) {
                    case MOVING -> {
                        return TaskStatus.RUNNING;
                    }
                    case TARGET_GONE -> {
                        return abort(c, "the " + label(mount) + " is gone");
                    }
                    case UNREACHABLE -> {
                        return abort(c, "I can't reach the " + label(mount));
                    }
                    case REACHED -> {
                        approach = null;
                        if (!dev.friendai.world.movement.EntityApproach.hasContact(c, mount)) {
                            return abort(c, "I can't reach the " + label(mount));
                        }
                        if (!companion.startRiding(mount)) return abort(c, "I can't get on the " + label(mount));
                        riding = true;
                        lastHealth = mount.getHealth();
                        lastPosition = mount.position();
                        mount.getNavigation().stop();
                    }
                }
                return TaskStatus.RUNNING;
            }
        }
        if (companion.getVehicle() != mount) return abort(c, "I was thrown off the " + label(mount));
        if (jumpCooldown > 0) jumpCooldown--;
        double dx = destination.x - mount.getX();
        double dz = destination.z - mount.getZ();
        double horizontal = Math.hypot(dx, dz);
        if (horizontal <= ARRIVE_DISTANCE && Math.abs(mount.getY() - destination.y) <= 3.0) {
            leaveMount(companion);
            summary = "rode the " + label(mount) + " to " + Math.round(mount.getX()) + " " + Math.round(mount.getY())
                    + " " + Math.round(mount.getZ());
            finished = true;
            return TaskStatus.SUCCESS;
        }
        boolean hurt = mount.hurtTime > 0
                || mount.isOnFire()
                || (!Float.isNaN(lastHealth) && mount.getHealth() < lastHealth - 0.001F);
        lastHealth = mount.getHealth();
        if (mount.isInLava()) return dismount(c, "lava");
        if (mount.isInWater() && !(mount instanceof Strider)) return dismount(c, "water");
        if (hurt) return dismount(c, "hurt");
        double nx = horizontal < 1.0e-4 ? 0.0 : dx / horizontal;
        double nz = horizontal < 1.0e-4 ? 0.0 : dz / horizontal;
        int obstacle = obstacleHeight(level, mount, nx, nz);
        if (obstacle >= 2) return dismount(c, "tall obstacle");
        boolean progressed = progress();
        if (!progressed && mount.getDeltaMovement().horizontalDistanceSqr() < 0.0004) {
            if (++stalled >= STALLED_TICKS) return dismount(c, "stalled");
        } else {
            stalled = 0;
        }
        float yaw = horizontal < 1.0e-4 ? mount.getYRot() : (float) Math.toDegrees(Math.atan2(-dx, dz));
        mount.setYRot(yaw);
        mount.setYHeadRot(yaw);
        mount.setYBodyRot(yaw);
        mount.getNavigation().stop();
        if (mount instanceof AbstractHorse horse) {
            horse.getMoveControl().setWantedPosition(destination.x, destination.y, destination.z, 1.0);
            if (obstacle == 1 && horse.onGround() && jumpCooldown == 0) {
                horse.jumpFromGround();
                jumpCooldown = JUMP_COOLDOWN_TICKS;
            }
        } else {
            // Saddled pig and strider: the mob's move control feeds the forward input into its own ridden travel
            // physics, which applies speed, drag and collision exactly as the game does for a steered mount.
            mount.getMoveControl().setWantedPosition(destination.x, destination.y, destination.z, 1.0);
            if (obstacle == 1 && mount.onGround() && jumpCooldown == 0) {
                mount.jumpFromGround();
                jumpCooldown = JUMP_COOLDOWN_TICKS;
            }
        }
        return TaskStatus.RUNNING;
    }

    /** Verified progress on this tick, whether from a changed position or real velocity. */
    private boolean progress() {
        Vec3 now = mount.position();
        boolean progressed = lastPosition == null || now.distanceToSqr(lastPosition) > 0.0004;
        lastPosition = now;
        return progressed;
    }

    private int obstacleHeight(ServerLevel level, Entity mount, double nx, double nz) {
        int fx = (int) Math.floor(mount.getX() + nx * LOOK_AHEAD);
        int fz = (int) Math.floor(mount.getZ() + nz * LOOK_AHEAD);
        int fy = mount.getBlockY();
        if (free(level, fx, fy, fz)) return 0;
        if (!free(level, fx, fy + 1, fz)) return 2;
        return mount.onGround() || mount.getDeltaMovement().y > 0.0 ? 1 : 1;
    }

    private static boolean free(ServerLevel level, int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        return level.hasChunkAt(pos)
                && level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
    }

    private @Nullable Mob findMount(TaskContext c, ServerLevel level) {
        CompanionEntity companion = c.companion();
        AABB box = companion.getBoundingBox().inflate(SEARCH_RADIUS);
        List<Mob> found = level.getEntitiesOfClass(
                Mob.class,
                box,
                candidate -> candidate != companion
                        && candidate.isAlive()
                        && !candidate.isRemoved()
                        && (type == null || candidate.getType() == type)
                        && canRide(c, candidate));
        return found.stream()
                .min(Comparator.comparingDouble(candidate -> candidate.distanceToSqr(companion)))
                .orElse(null);
    }

    private static boolean canRide(TaskContext c, Mob entity) {
        if (entity.isVehicle() || !entity.getPassengers().isEmpty()) return false;
        if (entity instanceof AbstractHorse horse) {
            return horse.isTamed() && !horse.isBaby() && (horse instanceof Llama || horse.isSaddled());
        }
        if (entity instanceof Pig || entity instanceof Strider) {
            return !entity.isBaby()
                    && entity.getItemBySlot(EquipmentSlot.SADDLE).is(Items.SADDLE);
        }
        return false;
    }

    private TaskStatus dismount(TaskContext c, String reason) {
        leaveMount(c.companion());
        return abort(c, "dismounted from the " + label(mount) + " (" + reason + ")");
    }

    private static void leaveMount(CompanionEntity companion) {
        Entity vehicle = companion.getVehicle();
        if (vehicle instanceof Mob mob) {
            mob.getNavigation().stop();
            mob.setSpeed(0.0F);
            mob.setZza(0.0F);
            mob.setXxa(0.0F);
        }
        if (vehicle != null) companion.stopRiding();
    }

    private TaskStatus abort(TaskContext c, String reason) {
        if (riding || c.companion().getVehicle() != null) leaveMount(c.companion());
        if (approach != null) {
            approach.stop(c);
            approach = null;
        }
        summary = reason;
        failed = true;
        return TaskStatus.FAILED;
    }

    private static String label(Entity entity) {
        return BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath();
    }

    private static String typeId(EntityType<?> type) {
        return BuiltInRegistries.ENTITY_TYPE.getKey(type).toString();
    }

    @Override
    public void stop(TaskContext c) {
        if (approach != null) {
            approach.stop(c);
            approach = null;
        }
        if (riding || c.companion().getVehicle() != null) leaveMount(c.companion());
    }

    @Override
    public String describe() {
        return "riding to " + Math.round(destination.x) + " " + Math.round(destination.y) + " "
                + Math.round(destination.z);
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
