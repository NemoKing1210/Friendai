package dev.friendai.features.navigation.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.List;
import java.util.Locale;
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
    private final Vec3 destination;
    private int ticks;
    private boolean launched;
    private boolean rocketSpent;
    private boolean soaring;
    private boolean failed;
    private String summary = "";

    public GlideToTask(Vec3 destination) {
        if (destination == null
                || !Double.isFinite(destination.x)
                || !Double.isFinite(destination.y)
                || !Double.isFinite(destination.z)) {
            throw new IllegalArgumentException("destination must be finite");
        }
        this.destination = destination;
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
        if (!level.hasChunkAt(net.minecraft.core.BlockPos.containing(destination))) {
            return fail("the destination is not loaded");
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
                level.addFreshEntity(new FireworkRocketEntity(level, taken.get(0), companion));
                rocketSpent = true;
                soaring = true;
            }
        }
        if (companion.onGround()) {
            companion.stopFallFlying();
            double dx = companion.getX() - destination.x;
            double dz = companion.getZ() - destination.z;
            if (Math.hypot(dx, dz) <= 4.0) {
                summary = "glided and landed at " + Math.round(companion.getX()) + " " + Math.round(companion.getY())
                        + " " + Math.round(companion.getZ());
                return TaskStatus.SUCCESS;
            }
            return fail("I landed " + Math.round(Math.hypot(dx, dz)) + " blocks away from the destination");
        }
        aim(companion);
        return TaskStatus.RUNNING;
    }

    private void aim(CompanionEntity companion) {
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
    public void stop(TaskContext c) {
        if (c.companion().isFallFlying()) c.companion().stopFallFlying();
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public String describe() {
        return "gliding to "
                + String.format(Locale.ROOT, "%.1f %.1f %.1f", destination.x, destination.y, destination.z);
    }
}
