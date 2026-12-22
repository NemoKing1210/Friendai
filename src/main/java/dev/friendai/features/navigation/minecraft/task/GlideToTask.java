package dev.friendai.features.navigation.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.List;
import java.util.Locale;
import java.util.function.BiPredicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/** Equips a durable elytra, launches with one carried rocket and lands at a safe Survival destination. */
public final class GlideToTask implements Task {
    private static final ItemMatcher ROCKETS =
            ItemMatcher.parse("minecraft:firework_rocket").orElseThrow();
    private static final int MAX_TICKS = 1_200;
    private static final double HORIZONTAL_TOLERANCE = 4.0;
    private static final double VERTICAL_TOLERANCE = 1.0;
    private static final int MAX_BOOSTS = 8;
    private static final int BOOST_COOLDOWN_TICKS = 30;
    private static final double WAYPOINT_RADIUS = 5.0;

    private final List<Vec3> waypoints;
    private final int maxBoosts;
    private final BiPredicate<ServerLevel, FireworkRocketEntity> insert;
    private int ticks;
    private int waypointIndex;
    private int boostsUsed;
    private int boostCooldown;
    private boolean launched;
    private boolean rocketSpent;
    private boolean soaring;
    private boolean failed;
    private String summary = "";

    public GlideToTask(Vec3 destination) {
        this(destination, ServerLevel::addFreshEntity);
    }

    /** Test seam: the predicate performs the rocket insertion and reports whether the level accepted it. */
    public GlideToTask(Vec3 destination, BiPredicate<ServerLevel, FireworkRocketEntity> insert) {
        this(List.of(destination), 1, insert);
    }

    /** A bounded multi-leg flight that may spend up to {@code maxBoosts} carried rockets. */
    public GlideToTask(List<Vec3> waypoints, int maxBoosts) {
        this(waypoints, maxBoosts, ServerLevel::addFreshEntity);
    }

    public GlideToTask(List<Vec3> waypoints, int maxBoosts, BiPredicate<ServerLevel, FireworkRocketEntity> insert) {
        if (waypoints == null || waypoints.isEmpty() || waypoints.size() > 16) {
            throw new IllegalArgumentException("waypoints must contain 1 to 16 points");
        }
        if (maxBoosts < 1 || maxBoosts > MAX_BOOSTS) {
            throw new IllegalArgumentException("maxBoosts must be 1 to " + MAX_BOOSTS);
        }
        for (Vec3 point : waypoints) {
            if (point == null || !Double.isFinite(point.x) || !Double.isFinite(point.y) || !Double.isFinite(point.z)) {
                throw new IllegalArgumentException("destination must be finite");
            }
        }
        this.waypoints = List.copyOf(waypoints);
        this.maxBoosts = maxBoosts;
        this.insert = insert;
    }

    private Vec3 destination() {
        return waypoints.get(waypointIndex);
    }

    @Override
    public String type() {
        return "glide_to";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (failed) return TaskStatus.FAILED;
        if (++ticks > MAX_TICKS) return fail("I could not land at the destination in time");
        CompanionEntity companion = c.companion();
        if (!(c.level() instanceof ServerLevel level)) return fail("I need a loaded world to glide");
        if (!level.hasChunkAt(net.minecraft.core.BlockPos.containing(destination()))) {
            return fail("the destination is not loaded");
        }
        if (boostCooldown > 0) boostCooldown--;
        while (waypointIndex < waypoints.size() - 1) {
            Vec3 point = destination();
            if (Math.hypot(companion.getX() - point.x, companion.getZ() - point.z) > WAYPOINT_RADIUS) break;
            waypointIndex++;
        }
        if (!soaring) {
            if (!hasDurableElytra(companion) && !equipElytra(companion)) {
                return fail("I don't have a durable elytra to wear");
            }
            if (!launched) {
                if (InventoryOps.count(companion.inventory(), ROCKETS) < 1) {
                    return fail("I need a firework rocket to launch");
                }
                if (companion.onGround()) {
                    companion.jumpFromGround();
                    return TaskStatus.RUNNING;
                }
                if (companion.getDeltaMovement().y > -0.05) return TaskStatus.RUNNING;
                if (!companion.isFallFlying()) companion.startGliding();
                launched = true;
                return TaskStatus.RUNNING;
            }
            if (!companion.isFallFlying()) return fail("the elytra did not deploy");
            if (!rocketSpent) {
                List<ItemStack> taken = InventoryOps.remove(companion.inventory(), ROCKETS, 1);
                if (taken.isEmpty() || taken.get(0).isEmpty()) {
                    return fail("I have no firework rocket left to boost");
                }
                FireworkRocketEntity rocket = new FireworkRocketEntity(level, taken.get(0), companion);
                if (!insert.test(level, rocket)) {
                    // The world refused the boost: return the exact stack and never count it or launch again.
                    InventoryOps.insertOrDrop(companion, taken.get(0));
                    return fail("I could not launch the firework rocket");
                }
                rocketSpent = true;
                boostsUsed++;
                soaring = true;
                boostCooldown = BOOST_COOLDOWN_TICKS;
            }
        } else if (!companion.isFallFlying()) {
            return fail("the elytra did not deploy");
        }
        if (soaring
                && companion.isFallFlying()
                && boostsUsed < maxBoosts
                && boostCooldown <= 0
                && needsBoost(companion)) {
            List<ItemStack> taken = InventoryOps.remove(companion.inventory(), ROCKETS, 1);
            if (taken.isEmpty() || taken.get(0).isEmpty()) {
                return fail("I have no firework rocket left to boost");
            }
            FireworkRocketEntity rocket = new FireworkRocketEntity(level, taken.get(0), companion);
            if (!insert.test(level, rocket)) {
                InventoryOps.insertOrDrop(companion, taken.get(0));
                return fail("I could not launch the firework rocket");
            }
            boostsUsed++;
            boostCooldown = BOOST_COOLDOWN_TICKS;
        }
        if (companion.onGround()) {
            companion.stopFallFlying();
            double dx = companion.getX() - destination().x;
            double dz = companion.getZ() - destination().z;
            double horizontal = Math.hypot(dx, dz);
            double vertical = Math.abs(companion.getY() - destination().y);
            if (horizontal <= HORIZONTAL_TOLERANCE && vertical <= VERTICAL_TOLERANCE) {
                summary = "glided and landed at " + Math.round(companion.getX()) + " " + Math.round(companion.getY())
                        + " " + Math.round(companion.getZ());
                return TaskStatus.SUCCESS;
            }
            return fail("I landed " + Math.round(horizontal) + " blocks away and " + Math.round(vertical)
                    + " blocks vertically from the destination");
        }
        aim(companion);
        return TaskStatus.RUNNING;
    }

    private boolean needsBoost(CompanionEntity companion) {
        Vec3 target = destination();
        double horizontal = Math.hypot(target.x - companion.getX(), target.z - companion.getZ());
        double vertical = target.y - companion.getY();
        double speed = companion.getDeltaMovement().horizontalDistance();
        return horizontal > 10.0 && (speed < 0.55 || vertical > 8.0);
    }

    private void aim(CompanionEntity companion) {
        Vec3 destination = destination();
        double dx = destination.x - companion.getX();
        double dz = destination.z - companion.getZ();
        double dy = destination.y - companion.getY();
        double horizontal = Math.hypot(dx, dz);
        float yaw = horizontal < 0.01 ? companion.getYRot() : (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) Math.toDegrees(Math.atan2(-dy, Math.max(0.25, horizontal)));
        pitch = Math.max(-35.0f, Math.min(45.0f, pitch));
        companion.setYRot(yaw);
        companion.setYHeadRot(yaw);
        companion.setYBodyRot(yaw);
        companion.setXRot(pitch);
    }

    private static boolean hasDurableElytra(CompanionEntity companion) {
        ItemStack worn = companion.getItemBySlot(EquipmentSlot.CHEST);
        return worn.is(Items.ELYTRA) && worn.getMaxDamage() - worn.getDamageValue() > 1;
    }

    private static boolean equipElytra(CompanionEntity companion) {
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (!stack.is(Items.ELYTRA) || stack.getMaxDamage() - stack.getDamageValue() <= 1) continue;
            ItemStack elytra = companion.inventory().removeItemNoUpdate(i);
            ItemStack worn = companion.getItemBySlot(EquipmentSlot.CHEST);
            companion.setItemSlot(EquipmentSlot.CHEST, elytra);
            if (!worn.isEmpty()) InventoryOps.insertOrDrop(companion, worn);
            return true;
        }
        return false;
    }

    private TaskStatus fail(String reason) {
        summary = reason;
        failed = true;
        return TaskStatus.FAILED;
    }

    @Override
    public String saveData() {
        if (waypoints.size() == 1) {
            Vec3 destination = waypoints.getFirst();
            return "v1|" + destination.x + "|" + destination.y + "|" + destination.z + "|" + rocketSpent;
        }
        StringBuilder data =
                new StringBuilder("v2|").append(rocketSpent ? "true" : "false").append('|');
        for (int i = 0; i < waypoints.size(); i++) {
            Vec3 point = waypoints.get(i);
            if (i > 0) data.append(';');
            data.append(point.x).append(',').append(point.y).append(',').append(point.z);
        }
        return data.toString();
    }

    /** Whether a paid boost was committed; a restored flight cannot safely resume it without spending again. */
    public boolean rocketSpent() {
        return rocketSpent;
    }

    @Override
    public void stop(TaskContext c) {
        if (c.companion().isFallFlying()) c.companion().stopFallFlying();
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public String describe() {
        Vec3 target = destination();
        return "gliding to " + String.format(Locale.ROOT, "%.1f %.1f %.1f", target.x, target.y, target.z);
    }
}
