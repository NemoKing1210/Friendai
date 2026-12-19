package dev.friendai.features.inventory.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.movement.MoveHelper;
import java.util.UUID;
import net.minecraft.world.entity.item.ItemEntity;
import org.jetbrains.annotations.Nullable;

/**
 * Picks up an item the owner threw, the way a player would: walk to it, wait out the vanilla pickup delay and take
 * only what reaches the bag. The drop is the source of truth — if it is gone or belongs to someone else, nothing is
 * recorded. Runs quietly in place of the default activity.
 */
public final class CollectOwnerGiftTask implements Task {
    /** Distance at which the item is within normal pickup reach. */
    private static final double REACH = 1.5;
    /** How long the companion stands on the drop waiting for the pickup delay, in ticks. */
    private static final int DELAY_WAIT_TICKS = 60;
    /** How long the whole errand may take before the drop is left in the world. */
    private static final int MAX_TICKS = 200;

    private static final int ARRIVAL_WAIT_TICKS = 20;

    private final UUID dropId;
    private MoveHelper mover;
    private int ticks;
    /** Ticks spent standing at the drop, waiting for the vanilla pickup delay to end. */
    private int standingTicks;

    private int arrivalWait;
    private String summary = "";

    public CollectOwnerGiftTask(UUID dropId) {
        this.dropId = dropId;
    }

    @Override
    public String type() {
        return "collect_owner_gift";
    }

    @Override
    public boolean emitsEvents() {
        return false;
    }

    /** A quiet autonomous errand: failing to pick up a gift must not pulse displeasure. */
    @Override
    public boolean affectsMood() {
        return false;
    }

    @Override
    public void start(TaskContext c) {
        mover = new MoveHelper(1.0, REACH, false);
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        CompanionEntity companion = c.companion();
        ItemEntity drop = find(c);
        if (drop == null) {
            companion.forgetOwnerGiftFailure(dropId);
            summary = "the owner's gift is gone";
            return TaskStatus.SUCCESS;
        }
        if (drop.hasPickUpDelay()) {
            // Standing at the drop is enough; the vanilla delay decides when it may enter the bag.
            if (atReach(companion, drop)) {
                return waitForDelay(c, drop);
            }
            return walk(c, drop);
        }
        if (atReach(companion, drop)) {
            int moved = companion.takeOwnerGift(drop);
            if (moved > 0) {
                companion.forgetOwnerGiftFailure(dropId);
                summary =
                        "picked up the owner's " + drop.getItem().getHoverName().getString();
                return TaskStatus.SUCCESS;
            }
            return fail(
                    c,
                    drop,
                    "no room for the owner's " + drop.getItem().getHoverName().getString());
        }
        return walk(c, drop);
    }

    private TaskStatus waitForDelay(TaskContext c, ItemEntity drop) {
        if (mover != null) {
            mover.stop(c);
            mover = null;
        }
        if (++standingTicks > DELAY_WAIT_TICKS) {
            return fail(c, drop, "the owner's gift never became collectable");
        }
        return TaskStatus.RUNNING;
    }

    private TaskStatus walk(TaskContext c, ItemEntity drop) {
        standingTicks = 0;
        if (++ticks > MAX_TICKS) {
            return fail(c, drop, "couldn't reach the owner's gift");
        }
        if (mover == null) {
            mover = new MoveHelper(1.0, REACH, false);
        }
        MoveHelper.State state = mover.tick(c, drop.position());
        if (state == MoveHelper.State.ARRIVED) {
            if (++arrivalWait > ARRIVAL_WAIT_TICKS) {
                return fail(c, drop, "couldn't reach the owner's gift");
            }
        } else {
            arrivalWait = 0;
        }
        return TaskStatus.RUNNING;
    }

    /** Reports an unmet pickup so the idle scan waits before trying the same unchanged drop again. */
    private TaskStatus fail(TaskContext c, ItemEntity drop, String message) {
        summary = message;
        c.companion().noteOwnerGiftFailure(drop);
        return TaskStatus.FAILED;
    }

    private @Nullable ItemEntity find(TaskContext c) {
        var entity = c.level().getEntity(dropId);
        if (entity instanceof ItemEntity item && !item.isRemoved() && item.isAlive()) {
            return item;
        }
        return null;
    }

    private static boolean atReach(CompanionEntity companion, ItemEntity drop) {
        return companion.distanceToSqr(drop) <= REACH * REACH;
    }

    @Override
    public void stop(TaskContext c) {
        if (mover != null) {
            mover.stop(c);
            mover = null;
        }
    }

    @Override
    public int waitingTicks() {
        return standingTicks > 0 ? standingTicks : -1;
    }

    @Override
    public int waitingLimitTicks() {
        return DELAY_WAIT_TICKS;
    }

    @Override
    public String describe() {
        return "picking up the item the owner threw";
    }

    @Override
    public String debugStatus() {
        return (mover == null ? "standing" : mover.debugStatus()) + ", elapsed=" + ticks;
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
