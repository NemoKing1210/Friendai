package dev.friendai.features.coordination.minecraft.task;

import dev.friendai.agent.coordination.HandoffBundle;
import dev.friendai.agent.coordination.HandoffEntry;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.MoveHelper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * The final relay leg to the owning player: walk within give reach and toss only the verified received bundle at the
 * owner's feet with the ordinary world drop and pickup delay. No bag is debited until every line's drops are accepted
 * by the world; the owner's pickup remains their own normal pickup.
 */
public final class HandoffGiveOwnerTask implements Task {
    private static final double GIVE_DISTANCE = 2.5;
    private static final int PICKUP_DELAY_TICKS = 10;
    private static final int MAX_WAIT_TICKS = 200;

    private final List<HandoffEntry> entries;
    private List<ItemMatcher> matchers = List.of();
    private MoveHelper mover;
    private int ticks;
    private String summary = "";
    /** Actual committed throws per item, recorded only after every drop was accepted by the world. */
    private final Map<String, Integer> thrownReceipt = new LinkedHashMap<>();

    private final List<java.util.UUID> droppedIds = new ArrayList<>();

    public HandoffGiveOwnerTask(List<HandoffEntry> entries) {
        this.entries = HandoffBundle.checked(entries);
    }

    @Override
    public String type() {
        return "handoff_give_owner";
    }

    @Override
    public void start(TaskContext c) {
        List<ItemMatcher> parsed = new ArrayList<>();
        boolean unknown = false;
        for (HandoffEntry entry : entries) {
            ItemMatcher matcher = ItemMatcher.parse(entry.item()).orElse(null);
            if (matcher == null) unknown = true;
            parsed.add(matcher);
        }
        matchers = unknown ? List.of() : List.copyOf(parsed);
        mover = new MoveHelper(1.0, GIVE_DISTANCE, false);
        ticks = 0;
        thrownReceipt.clear();
        droppedIds.clear();
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        ticks++;
        if (matchers.isEmpty()) return fail("unknown item or tag: " + HandoffBundle.summary(entries));
        CompanionEntity companion = c.companion();
        ServerPlayer owner = c.owner().orElse(null);
        if (owner == null || owner.level() != c.level()) {
            if (ticks >= MAX_WAIT_TICKS) return fail("the owner is not around");
            return TaskStatus.RUNNING;
        }
        if (companion.distanceTo(owner) > GIVE_DISTANCE) {
            MoveHelper.State state = mover.tick(c, owner.position());
            if (state == MoveHelper.State.STUCK) {
                if (ticks >= MAX_WAIT_TICKS) return fail("can't reach the owner");
            } else if (ticks >= MAX_WAIT_TICKS * 3) {
                return fail("can't reach the owner in time");
            }
            return TaskStatus.RUNNING;
        }
        companion.getNavigation().stop();
        for (int i = 0; i < entries.size(); i++) {
            int have = InventoryOps.count(companion.inventory(), matchers.get(i));
            if (have < entries.get(i).count()) {
                return fail("I don't have " + entries.get(i).count() + " "
                        + entries.get(i).item() + " to give the owner any more");
            }
        }
        return handOver(c, companion, owner);
    }

    private TaskStatus handOver(TaskContext c, CompanionEntity companion, ServerPlayer owner) {
        List<ItemStack> placed = new ArrayList<>();
        List<ItemEntity> drops = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            HandoffEntry entry = entries.get(i);
            List<ItemStack> taken = InventoryOps.remove(companion.inventory(), matchers.get(i), entry.count());
            int takenCount = taken.stream().mapToInt(ItemStack::getCount).sum();
            placed.addAll(taken);
            if (takenCount < entry.count()) {
                restore(companion, placed, drops);
                return fail("the bag changed while giving " + entry.item() + " to the owner");
            }
            for (ItemStack stack : taken) {
                ItemEntity entity = new ItemEntity(
                        c.level(), companion.getX(), companion.getEyeY() - 0.3, companion.getZ(), stack.copy());
                Vec3 toOwner = owner.position()
                        .add(0, 1.0, 0)
                        .subtract(entity.position())
                        .normalize()
                        .scale(0.3);
                entity.setDeltaMovement(toOwner);
                entity.setPickUpDelay(PICKUP_DELAY_TICKS);
                entity.setThrower(companion);
                if (!c.level().addFreshEntity(entity)) {
                    restore(companion, placed, drops);
                    return fail("the world refused the owner delivery");
                }
                drops.add(entity);
                droppedIds.add(entity.getUUID());
            }
            thrownReceipt.merge(entry.item(), takenCount, Integer::sum);
        }
        int given = placed.stream().mapToInt(ItemStack::getCount).sum();
        summary = "gave " + given + " " + HandoffBundle.summary(entries) + " to the owner";
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("items", HandoffBundle.summary(entries));
        facts.put("given", Integer.toString(given));
        facts.put("drops", Integer.toString(drops.size()));
        facts.put("ownerReceipt", "unknown");
        c.decision(LogEvents.INVENTORY_DELTA, "handoff_owner_delivery", facts);
        return TaskStatus.SUCCESS;
    }

    /** Exact per-item amounts actually placed in the world by the committed owner throw; empty before success. */
    public Map<String, Integer> thrownReceipt() {
        return Map.copyOf(thrownReceipt);
    }

    public List<java.util.UUID> droppedIds() {
        return List.copyOf(droppedIds);
    }

    private void restore(CompanionEntity companion, List<ItemStack> placed, List<ItemEntity> drops) {
        for (ItemEntity drop : drops) {
            if (drop != null && !drop.isRemoved()) drop.discard();
        }
        for (ItemStack stack : placed) {
            ItemStack leftover = companion.inventory().addItem(stack);
            if (!leftover.isEmpty()) InventoryOps.insertOrDrop(companion, leftover);
        }
    }

    private TaskStatus fail(String reason) {
        summary = reason;
        return TaskStatus.FAILED;
    }

    @Override
    public void stop(TaskContext c) {
        if (mover != null) {
            mover.stop(c);
            mover = null;
        }
    }

    @Override
    public void onTerminal(TaskContext c) {
        stop(c);
    }

    @Override
    public boolean emitsEvents() {
        return false;
    }

    @Override
    public String describe() {
        return "bringing " + HandoffBundle.total(entries) + " " + HandoffBundle.summary(entries) + " to the owner";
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
