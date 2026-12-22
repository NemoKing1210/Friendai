package dev.friendai.features.trading.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.movement.Approach;
import java.util.List;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.monster.zombie.ZombieVillager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Cures one zombie villager the vanilla way: throws a splash potion of weakness at it, waits for the weakness to take
 * hold, then feeds it a golden apple through the real entity interaction. The task finishes once the villager has
 * started converting; vanilla finishes the conversion over its own timer.
 */
public final class CureVillagerTask implements Task {
    private static final int RADIUS = 12;
    private static final int THROW_WAIT_TICKS = 60;
    private static final int ATTEMPT_INTERVAL = 20;

    private Vec3 origin;
    private ZombieVillager villager;
    private Approach approach;
    private boolean thrown;
    private int throwTicks;
    private int cooldown;
    private boolean done;
    private TaskStatus status = TaskStatus.RUNNING;
    private String summary = "";

    @Override
    public String type() {
        return "cure_villager";
    }

    @Override
    public void start(TaskContext c) {
        origin = c.companion().position();
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) return status;
        if (villager == null || !villager.isAlive() || villager.isRemoved()) {
            villager = findZombieVillager(c);
            approach = null;
            if (villager == null) {
                return finish(TaskStatus.FAILED, "no zombie villager within " + RADIUS + " blocks");
            }
        }
        if (villager.isConverting()) {
            return finish(TaskStatus.SUCCESS, "started curing the zombie villager; it will recover soon");
        }
        if (approach == null) approach = new Approach(villager.blockPosition());
        switch (approach.tick(c)) {
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case UNREACHABLE -> {
                return finish(TaskStatus.FAILED, "can't reach the zombie villager");
            }
            case IN_REACH -> approach = null;
        }
        if (cooldown > 0) {
            cooldown--;
            return TaskStatus.RUNNING;
        }
        if (!villager.hasEffect(MobEffects.WEAKNESS)) {
            if (thrown) {
                if (++throwTicks <= THROW_WAIT_TICKS) return TaskStatus.RUNNING;
                thrown = false;
                throwTicks = 0;
            }
            int slot = weaknessSplashSlot(c.companion());
            if (slot < 0) {
                return finish(TaskStatus.FAILED, "I don't have a splash potion of weakness");
            }
            ItemStack stack = c.companion().inventory().getItem(slot);
            ItemStack one = stack.copyWithCount(1);
            stack.shrink(1);
            if (stack.isEmpty()) c.companion().inventory().setItem(slot, ItemStack.EMPTY);
            c.companion().inventory().setChanged();
            c.companion().hands().useItem(one, villager.getEyePosition());
            thrown = true;
            throwTicks = 0;
            cooldown = ATTEMPT_INTERVAL;
            return TaskStatus.RUNNING;
        }
        int apple = appleSlot(c.companion());
        if (apple < 0) {
            return finish(TaskStatus.FAILED, "I don't have minecraft:golden_apple");
        }
        ItemStack stack = c.companion().inventory().getItem(apple);
        ItemStack one = stack.copyWithCount(1);
        stack.shrink(1);
        if (stack.isEmpty()) c.companion().inventory().setItem(apple, ItemStack.EMPTY);
        c.companion().inventory().setChanged();
        InteractionResult result = c.companion().hands().interact(villager, one);
        cooldown = ATTEMPT_INTERVAL;
        if (villager.isConverting()) {
            return finish(TaskStatus.SUCCESS, "started curing the zombie villager; it will recover soon");
        }
        return finish(
                TaskStatus.FAILED,
                result.consumesAction()
                        ? "the zombie villager did not start converting"
                        : "the zombie villager refused the golden apple");
    }

    private @Nullable ZombieVillager findZombieVillager(TaskContext c) {
        ServerLevel level = c.level();
        double radius = RADIUS;
        List<ZombieVillager> found = level.getEntitiesOfClass(
                ZombieVillager.class,
                new net.minecraft.world.phys.AABB(origin, origin).inflate(radius),
                candidate -> candidate.isAlive() && !candidate.isRemoved() && !candidate.isConverting());
        ZombieVillager best = null;
        double bestDistance = Double.MAX_VALUE;
        for (ZombieVillager candidate : found) {
            double distance = candidate.position().distanceToSqr(origin);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = candidate;
            }
        }
        return best;
    }

    private static int weaknessSplashSlot(CompanionEntity companion) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (stack.isEmpty() || !stack.is(Items.SPLASH_POTION)) continue;
            PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
            if (contents != null && contents.is(Potions.WEAKNESS)) return slot;
        }
        return -1;
    }

    private static int appleSlot(CompanionEntity companion) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && stack.is(Items.GOLDEN_APPLE)) return slot;
        }
        return -1;
    }

    private TaskStatus finish(TaskStatus status, String summary) {
        this.status = status;
        this.summary = summary;
        this.done = true;
        return status;
    }

    @Override
    public void stop(TaskContext c) {
        if (approach != null) approach.stop(c);
    }

    @Override
    public String describe() {
        return "curing a zombie villager";
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
