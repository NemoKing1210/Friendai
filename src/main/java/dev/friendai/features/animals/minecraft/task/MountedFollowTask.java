package dev.friendai.features.animals.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.animals.HorseBond;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.movement.EntityApproach;
import dev.friendai.world.movement.MoveHelper;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.phys.Vec3;

/**
 * Rides the companion's bonded horse after the owner. The horse approaches on foot first, is mounted through the
 * normal ride path and is steered with its own movement inputs and physics — no teleporting. Water, damage, a far
 * owner, a tall obstruction or a stop dismounts and walks the rest of the way; a one-block step is jumped only with
 * ground and rider headroom.
 */
public final class MountedFollowTask implements Task {
    private static final double APPROACH_REACH = 3.0;
    private static final double STOP_DISTANCE = 4.0;
    private static final double OWNER_TOO_FAR = 48.0;
    private static final int MAX_TICKS = 2_400;
    private static final int JUMP_COOLDOWN_TICKS = 12;
    private static final int BOND_REFRESH_TICKS = 20;
    private static final double LOOK_AHEAD = 1.25;

    private enum Mode {
        APPROACH,
        RIDING,
        WALKING
    }

    private Mode mode = Mode.APPROACH;
    private EntityApproach approach;
    private MoveHelper walker;
    private UUID owner;
    private boolean finished;
    private boolean failed;
    private String summary = "";
    private String walkReason = "";
    private int ticks;
    private int jumpCooldown;
    private int bondRefresh;
    private float lastHealth = Float.NaN;
    private double dirX;
    private double dirZ;
    private final BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();

    @Override
    public String type() {
        return "tame_animal";
    }

    @Override
    public void start(TaskContext c) {
        mode = Mode.APPROACH;
        approach = new EntityApproach(APPROACH_REACH);
        approach.reset(c);
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (failed) return TaskStatus.FAILED;
        if (finished) return TaskStatus.SUCCESS;
        if (++ticks > MAX_TICKS) {
            return abort(c, "I could not ride after the owner in time");
        }
        CompanionEntity companion = c.companion();
        owner = companion.ownerUuid();
        if (owner == null) return abort(c, "I don't have an owner to ride after");
        ServerPlayer ownerPlayer = c.owner().orElse(null);
        if (ownerPlayer == null) return abort(c, "the owner must be online to ride after them");
        if (ownerPlayer.level() != c.level()) return abort(c, "the owner is in another dimension");
        Optional<HorseBond.Bond> bond = c.horseBonds().bond(owner);
        if (bond.isEmpty()) return abort(c, "I don't have a horse");
        if (!bond.get().dimension().equals(c.level().dimension().identifier().toString())) {
            return abort(
                    c,
                    "my horse is not in this dimension; "
                            + HorseBond.location(bond.get()).orElse(""));
        }
        Entity entity = c.level().getEntity(bond.get().entityUuid());
        if (!(entity instanceof AbstractHorse horse) || !horse.isAlive() || horse.isRemoved()) {
            return abort(
                    c, "my horse is not here; " + HorseBond.location(bond.get()).orElse(""));
        }
        if (mode == Mode.APPROACH) {
            if (companion.getVehicle() == horse) {
                enterRiding(c, horse);
                return TaskStatus.RUNNING;
            }
            if (!horse.isTamed() || !horse.isSaddled()) {
                return abort(c, "my horse must be tamed and saddled first");
            }
            if (horse.isVehicle()) {
                return abort(c, "my horse is already being ridden");
            }
            return switch (approach.tick(c, horse)) {
                case MOVING -> TaskStatus.RUNNING;
                case TARGET_GONE -> abort(c, "my horse is gone");
                case UNREACHABLE -> abort(c, "I cannot reach my horse");
                case REACHED -> {
                    if (!EntityApproach.hasContact(c, horse)) {
                        yield abort(c, "I cannot reach my horse");
                    }
                    if (!companion.startRiding(horse)) {
                        yield abort(c, "I could not get on my horse");
                    }
                    enterRiding(c, horse);
                    yield TaskStatus.RUNNING;
                }
            };
        }
        if (mode == Mode.WALKING) {
            return switch (walker.tick(c, ownerPlayer.position())) {
                case MOVING -> TaskStatus.RUNNING;
                case ARRIVED -> {
                    if (Math.abs(c.companion().getY() - ownerPlayer.getY()) > 1.0) {
                        yield TaskStatus.RUNNING;
                    }
                    summary = "dismounted from my horse (" + walkReason + ") and walked to the owner";
                    finished = true;
                    yield TaskStatus.SUCCESS;
                }
                case STUCK -> abort(c, "dismounted from my horse (" + walkReason + ") but could not walk to the owner");
            };
        }
        if (companion.getVehicle() != horse) {
            return dismountAndWalk(c, horse, "I was thrown off");
        }
        if (jumpCooldown > 0) {
            jumpCooldown--;
        }
        if (++bondRefresh >= BOND_REFRESH_TICKS) {
            bondRefresh = 0;
            syncBond(c, horse);
        }
        double dx = ownerPlayer.getX() - horse.getX();
        double dz = ownerPlayer.getZ() - horse.getZ();
        double distance = Math.sqrt(dx * dx + dz * dz);
        boolean sameFloor = Math.abs(ownerPlayer.getY() - horse.getY()) <= 1.0;
        boolean inWater = horse.isInWater() || horse.isInLava();
        float health = horse.getHealth();
        boolean takingDamage =
                horse.hurtTime > 0 || horse.isOnFire() || (!Float.isNaN(lastHealth) && health < lastHealth - 0.001F);
        lastHealth = health;
        boolean ownerTooFar = distance > OWNER_TOO_FAR;
        if (distance <= STOP_DISTANCE && !sameFloor && !inWater && !takingDamage && !ownerTooFar) {
            // Same X/Z on another platform is not the owner's floor: leave the horse and walk or fail honestly.
            return dismountAndWalk(c, horse, "different floor");
        }
        if (distance <= STOP_DISTANCE && sameFloor && !inWater && !takingDamage && !ownerTooFar) {
            syncBond(c, horse);
            leaveHorse(companion, horse);
            summary = "rode my horse to the owner and dismounted";
            finished = true;
            return TaskStatus.SUCCESS;
        }
        int obstacle = obstacleHeight(c.level(), horse, dx, dz);
        boolean headroom = riderHeadroom(c.level(), horse, dx, dz);
        HorseBond.RideFacts facts = new HorseBond.RideFacts(
                horse.isTamed(),
                horse.isSaddled(),
                bond.get().entityUuid().equals(horse.getUUID()),
                inWater,
                takingDamage,
                ownerTooFar,
                obstacle,
                headroom,
                horse.onGround(),
                false);
        return switch (HorseBond.decide(facts)) {
            case RIDE -> {
                steer(horse, ownerPlayer, dx, dz);
                yield TaskStatus.RUNNING;
            }
            case JUMP -> {
                steer(horse, ownerPlayer, dx, dz);
                if (horse.onGround() && jumpCooldown == 0) {
                    horse.jumpFromGround();
                    jumpCooldown = JUMP_COOLDOWN_TICKS;
                }
                yield TaskStatus.RUNNING;
            }
            case DISMOUNT_AND_WALK ->
                dismountAndWalk(
                        c,
                        horse,
                        inWater
                                ? "water"
                                : takingDamage
                                        ? "hurt"
                                        : ownerTooFar
                                                ? "owner too far"
                                                : obstacle > 1 ? "tall obstacle" : "unsafe ground");
            case REFUSE -> {
                if (obstacle > 0 && !headroom) {
                    yield dismountAndWalk(c, horse, "no room to jump");
                }
                if (obstacle == 1 && !horse.onGround()) {
                    // Airborne over the one-block step: keep the normal forward motion instead of refusing mid-jump.
                    steer(horse, ownerPlayer, dx, dz);
                    yield TaskStatus.RUNNING;
                }
                yield abort(c, "I cannot ride my horse here");
            }
        };
    }

    private void enterRiding(TaskContext c, AbstractHorse horse) {
        mode = Mode.RIDING;
        lastHealth = horse.getHealth();
        jumpCooldown = 0;
        bondRefresh = 0;
        horse.getNavigation().stop();
        horse.getMoveControl().setWait();
        if (approach != null) {
            approach.stop(c);
            approach = null;
        }
    }

    private TaskStatus dismountAndWalk(TaskContext c, AbstractHorse horse, String reason) {
        walkReason = reason;
        syncBond(c, horse);
        leaveHorse(c.companion(), horse);
        mode = Mode.WALKING;
        walker = new MoveHelper(1.0, 2.0);
        return TaskStatus.RUNNING;
    }

    private TaskStatus abort(TaskContext c, String text) {
        CompanionEntity companion = c.companion();
        if (companion.getVehicle() instanceof AbstractHorse horse && mode == Mode.RIDING) {
            syncBond(c, horse);
            leaveHorse(companion, horse);
        }
        if (walker != null) walker.stop(c);
        if (approach != null) {
            approach.stop(c);
            approach = null;
        }
        summary = text;
        failed = true;
        return TaskStatus.FAILED;
    }

    private static void leaveHorse(CompanionEntity companion, AbstractHorse horse) {
        stopHorse(horse);
        if (companion.getVehicle() != horse) return;
        Vec3 exit = horse.getDismountLocationForPassenger(companion);
        companion.stopRiding();
        if (exit != null) {
            companion.setPos(exit.x, exit.y, exit.z);
        }
    }

    private void syncBond(TaskContext c, AbstractHorse horse) {
        if (owner == null || horse == null) return;
        c.horseBonds()
                .see(
                        owner,
                        horse.getUUID(),
                        c.level().dimension().identifier().toString(),
                        horse.getBlockX(),
                        horse.getBlockY(),
                        horse.getBlockZ(),
                        horse.isSaddled(),
                        System.currentTimeMillis());
    }

    private void steer(AbstractHorse horse, ServerPlayer owner, double dx, double dz) {
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length < 1.0e-4) {
            stopHorse(horse);
            return;
        }
        dirX = dx / length;
        dirZ = dz / length;
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        horse.setYRot(yaw);
        horse.setYHeadRot(yaw);
        horse.setYBodyRot(yaw);
        // The vanilla move control turns and feeds the horse's own travel physics; the companion is not a Player,
        // so it cannot use the player-driven ridden input path.
        horse.getMoveControl().setWantedPosition(owner.getX(), owner.getY(), owner.getZ(), 1.0);
    }

    private static void stopHorse(AbstractHorse horse) {
        horse.getMoveControl().setWait();
        horse.setSpeed(0.0F);
        horse.setZza(0.0F);
        horse.setXxa(0.0F);
        horse.getNavigation().stop();
    }

    /** Obstacle height at the horse's feet along the straight line to the owner: 0 free, 1 step, 2 or more tall. */
    private int obstacleHeight(ServerLevel level, AbstractHorse horse, double dx, double dz) {
        if (!heading(dx, dz)) return 0;
        int fx = (int) Math.floor(horse.getX() + dirX * LOOK_AHEAD);
        int fz = (int) Math.floor(horse.getZ() + dirZ * LOOK_AHEAD);
        int fy = horse.getBlockY();
        if (free(level, fx, fy, fz)) return 0;
        return free(level, fx, fy + 1, fz) ? 1 : 2;
    }

    /** Room for the mounted body now and at the landing cell of a one-block jump. */
    private boolean riderHeadroom(ServerLevel level, AbstractHorse horse, double dx, double dz) {
        int fy = horse.getBlockY();
        if (!free(level, horse.getBlockX(), fy + 2, horse.getBlockZ())
                || !free(level, horse.getBlockX(), fy + 3, horse.getBlockZ())) {
            return false;
        }
        if (!heading(dx, dz)) return true;
        int fx = (int) Math.floor(horse.getX() + dirX * LOOK_AHEAD);
        int fz = (int) Math.floor(horse.getZ() + dirZ * LOOK_AHEAD);
        return free(level, fx, fy + 1, fz) && free(level, fx, fy + 2, fz) && free(level, fx, fy + 3, fz);
    }

    private boolean heading(double dx, double dz) {
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length < 1.0e-4) {
            dirX = 0.0;
            dirZ = 1.0;
            return true;
        }
        dirX = dx / length;
        dirZ = dz / length;
        return true;
    }

    private boolean free(ServerLevel level, int x, int y, int z) {
        probe.set(x, y, z);
        if (!level.hasChunkAt(probe)) return false;
        return level.getBlockState(probe).getCollisionShape(level, probe).isEmpty();
    }

    @Override
    public void stop(TaskContext c) {
        if (approach != null) {
            approach.stop(c);
        }
        if (walker != null) {
            walker.stop(c);
        }
        CompanionEntity companion = c.companion();
        if (companion.getVehicle() instanceof AbstractHorse horse && mode == Mode.RIDING) {
            syncBond(c, horse);
            leaveHorse(companion, horse);
        }
    }

    @Override
    public String describe() {
        return "riding my horse after the owner";
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
