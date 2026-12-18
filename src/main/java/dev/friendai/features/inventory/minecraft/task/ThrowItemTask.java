package dev.friendai.features.inventory.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.List;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.function.Supplier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** Tosses items toward a target or straight ahead; they land as ordinary item entities. Finishes on its first tick. */
public final class ThrowItemTask implements Task {
    private static final int PICKUP_DELAY_TICKS = 60;
    private static final double SPEED = 0.5;
    private static final double LIFT = 0.2;

    private final ItemMatcher matcher;
    private final int count;
    private final BiPredicate<ServerLevel, ItemEntity> insert;

    @Nullable
    private final Supplier<Vec3> target;

    @Nullable
    private final Entity entityTarget;

    private final String targetLabel;
    private String summary = "";
    private TaskWorkResult workResult;

    public ThrowItemTask(ItemMatcher matcher, int count, @Nullable Supplier<Vec3> target, String targetLabel) {
        this(matcher, count, target, targetLabel, null);
    }

    public ThrowItemTask(
            ItemMatcher matcher,
            int count,
            @Nullable Supplier<Vec3> target,
            String targetLabel,
            @Nullable Entity entityTarget) {
        this(matcher, count, target, targetLabel, entityTarget, ServerLevel::addFreshEntity);
    }

    /** Test seam: the predicate performs the world insertion and reports whether the entity was accepted. */
    public ThrowItemTask(
            ItemMatcher matcher,
            int count,
            @Nullable Supplier<Vec3> target,
            String targetLabel,
            @Nullable Entity entityTarget,
            BiPredicate<ServerLevel, ItemEntity> insert) {
        this.matcher = matcher;
        this.count = count;
        this.target = target;
        this.targetLabel = targetLabel;
        this.entityTarget = entityTarget;
        this.insert = insert;
    }

    @Override
    public String type() {
        return "throw_item";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        CompanionEntity companion = c.companion();
        Vec3 aim = target == null ? null : target.get();
        if (matcher.test(new ItemStack(Items.GOLD_INGOT))
                && (entityTarget instanceof Piglin
                        || (aim != null
                                && !c.level()
                                        .getEntitiesOfClass(
                                                Piglin.class, AABB.ofSize(aim, 2.0, 2.0, 2.0), Entity::isAlive)
                                        .isEmpty()))) {
            summary =
                    "generic tools cannot initiate piglin barter; a dedicated explicit bounded barter order is required";
            return TaskStatus.FAILED;
        }
        int have = InventoryOps.count(companion.inventory(), matcher);
        if (have == 0) {
            summary = "I don't have " + matcher.label();
            return TaskStatus.FAILED;
        }
        Vec3 eye = companion.getEyePosition();
        Vec3 direction =
                aim == null ? companion.getLookAngle() : aim.subtract(eye).normalize();
        Vec3 velocity = direction.scale(SPEED).add(0.0, LIFT, 0.0);
        int requested = Math.min(count, have);
        int thrown = 0;
        int returned = 0;
        for (ItemStack stack : InventoryOps.remove(companion.inventory(), matcher, requested)) {
            ItemEntity entity = new ItemEntity(c.level(), eye.x, eye.y - 0.3, eye.z, stack);
            entity.setThrower(companion);
            entity.setPickUpDelay(PICKUP_DELAY_TICKS);
            entity.setDeltaMovement(velocity);
            if (insert.test(c.level(), entity)) {
                thrown += stack.getCount();
            } else {
                InventoryOps.insertOrDrop(companion, stack);
                returned += stack.getCount();
            }
        }
        String suffix = aim == null ? "" : " toward " + targetLabel;
        if (returned == 0) {
            summary = "threw " + thrown + " " + matcher.label() + suffix;
        } else if (thrown == 0) {
            summary = "could not throw " + matcher.label() + "; returned " + returned + " to inventory";
        } else {
            summary = "threw " + thrown + " " + matcher.label() + suffix + "; could not throw " + returned
                    + "; returned to inventory";
        }
        String reason = returned == 0 ? "complete" : thrown == 0 ? "insertion_refused" : "partial";
        String blocker = returned == 0 ? "" : "world rejected " + returned + " " + matcher.label() + " throw(s)";
        String nextAction = returned == 0
                ? "continue with the next order step"
                : "retry throwing the remaining share when world insertion is available";
        workResult = new TaskWorkResult(
                List.of(new TaskWorkResult.Line(matcher.label(), requested, thrown, TaskWorkResult.Evidence.DROPPED)),
                reason,
                blocker,
                nextAction);
        return thrown > 0 ? TaskStatus.SUCCESS : TaskStatus.FAILED;
    }

    @Override
    public void stop(TaskContext c) {}

    @Override
    public String describe() {
        return "throwing " + count + " " + matcher.label();
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public Optional<TaskWorkResult> workResult() {
        return Optional.ofNullable(workResult);
    }
}
