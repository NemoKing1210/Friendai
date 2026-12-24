package dev.friendai.features.coordination.minecraft.task;

import dev.friendai.agent.coordination.HandoffPace;
import dev.friendai.agent.coordination.HandoffRun;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.coordination.minecraft.HandoffText;
import dev.friendai.features.coordination.minecraft.tool.HandoffValidation;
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
import java.util.UUID;
import java.util.function.BiPredicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * The giving half of a physical handoff: walk within throw reach of the receiving companion's live position, face it,
 * re-check every offered line's stock, room and reach at the action boundary, then place the offered bundle in the
 * world as ordinary {@code ItemEntity} drops toward the receiver.
 *
 * <p>The bag is debited only for the stacks the world actually accepted; if a spawn is refused or any line is short,
 * the earlier drops of this attempt are discarded and every withdrawn stack goes back, so nothing is lost twice. Once
 * the drops exist the run is committed and this task is done — a later stop, retry or reload leaves them where they
 * lie.
 */
public final class HandoffThrowTask implements Task {
    /** How close to the receiver the giving body must stand before it can place the drops. */
    public static final double THROW_REACH = 2.5;
    /** Vanilla's ordinary pickup delay for a thrown stack, in ticks. */
    private static final int PICKUP_DELAY_TICKS = 10;
    /** The toss speed toward the receiver; its direction carries the drops onto their side. */
    private static final double TOSS_SPEED = 0.5;

    private final HandoffRun run;
    private final BiPredicate<ServerLevel, ItemEntity> spawner;
    private final HandoffPace pace = new HandoffPace();
    private List<ItemMatcher> matchers = List.of();
    private MoveHelper mover;
    private int ticks;
    private String summary = "";

    public HandoffThrowTask(HandoffRun run, CompanionEntity target) {
        this(run, target, ServerLevel::addFreshEntity);
    }

    /** A runner that places the drop through an explicit seam; the product path always adds it to the world. */
    public HandoffThrowTask(HandoffRun run, CompanionEntity target, BiPredicate<ServerLevel, ItemEntity> spawner) {
        if (run == null || target == null || spawner == null || !run.targetId().equals(target.getUUID())) {
            throw new IllegalArgumentException("a physical handoff needs a run, a receiver and a spawn rule");
        }
        this.run = run;
        this.spawner = spawner;
    }

    @Override
    public String type() {
        return "handoff_throw";
    }

    @Override
    public void start(TaskContext c) {
        List<ItemMatcher> parsed = new ArrayList<>();
        boolean unknown = false;
        for (var entry : run.entries()) {
            ItemMatcher matcher = ItemMatcher.parse(entry.item()).orElse(null);
            if (matcher == null) unknown = true;
            parsed.add(matcher);
        }
        matchers = unknown ? List.of() : List.copyOf(parsed);
        mover = new MoveHelper(1.0, THROW_REACH, false);
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        CompanionEntity source = c.companion();
        if (!run.thrown() && run.pending()) ticks++;
        if (run.thrown()) {
            // The committed drops belong to the world now; this body has nothing left to do with them.
            summary = run.thrownCount() + " " + run.item() + " placed on the ground";
            return TaskStatus.SUCCESS;
        }
        if (!run.pending()) {
            summary = run.reason().isEmpty() ? "the handoff stopped before the throw" : run.reason();
            return TaskStatus.FAILED;
        }
        CompanionEntity target = HandoffText.body(c, run.targetId());
        if (target != null) {
            // A long approach that keeps closing the distance is progress, not a timeout; only a body that stops
            // making headway is released after the same interval.
            if (pace.observed(source.distanceTo(target), ticks))
                run.noteProgress(c.level().getGameTime());
            if (pace.stalled(ticks)) {
                return abandon("the giving companion stopped closing the distance to the receiver");
            }
        }
        if (!run.sourceId().equals(source.getUUID()) || !run.fromOwner().equals(source.ownerUuid())) {
            return abandon("the giving companion changed");
        }
        if (target == null || !run.toOwner().equals(target.ownerUuid())) {
            return abandon("the receiving companion is not there any more");
        }
        if (!run.betweenTeammates() && source.distanceTo(target) > HandoffValidation.MAX_SEPARATION) {
            return abandon("the receiving companion moved out of range");
        }
        if (matchers.isEmpty()) return abandon("unknown item or tag: " + run.item());
        if (source.distanceTo(target) > THROW_REACH) {
            MoveHelper.State state = mover.tick(c, target.position());
            if (state == MoveHelper.State.STUCK) return abandon("the giving companion cannot reach the receiver");
            return TaskStatus.RUNNING;
        }
        if (!source.hasLineOfSight(target)) return abandon("a barrier blocks the throw to the other companion");
        source.facing().lookAt(target, 10);
        String refusal = stockAndRoom(source, target);
        if (refusal != null) return abandon(refusal);
        return throwDrops(c, source, target);
    }

    /** The admission check before a throw; returns a refusal after all lines are checked together. */
    private String stockAndRoom(CompanionEntity source, CompanionEntity target) {
        for (int i = 0; i < run.entries().size(); i++) {
            var entry = run.entries().get(i);
            int have = InventoryOps.count(source.inventory(), matchers.get(i));
            if (have < entry.count()) {
                return "the giving companion has only " + have + " " + entry.item() + " now";
            }
        }
        if (!HandoffValidation.hasRoom(target, source, run.entries())) {
            return "the receiving companion has no room for the exact handoff";
        }
        return null;
    }

    private TaskStatus throwDrops(TaskContext c, CompanionEntity source, CompanionEntity target) {
        // The receiver may have moved between the walk and the throw; one more look keeps the toss honest.
        if (source.distanceTo(target) > THROW_REACH) return TaskStatus.RUNNING;
        Vec3 velocity = target.position()
                .add(0, 0.5, 0)
                .subtract(source.getEyePosition())
                .normalize()
                .scale(TOSS_SPEED)
                .add(0, 0.2, 0);
        List<ItemStack> placed = new ArrayList<>();
        List<ItemEntity> drops = new ArrayList<>();
        List<HandoffRun.ThrownEntry> lines = new ArrayList<>();
        for (int i = 0; i < run.entries().size(); i++) {
            var entry = run.entries().get(i);
            List<ItemStack> taken = InventoryOps.remove(source.inventory(), matchers.get(i), entry.count());
            int takenCount = taken.stream().mapToInt(ItemStack::getCount).sum();
            placed.addAll(taken);
            if (takenCount < entry.count()) {
                // The bag changed between the stock check and the withdrawal: put everything back instead of shorting.
                restore(source, placed, drops);
                return abandon("the giving bag changed while the handoff started");
            }
            List<UUID> lineDrops = new ArrayList<>();
            for (ItemStack stack : taken) {
                ItemEntity entity =
                        new ItemEntity(c.level(), source.getX(), source.getEyeY() - 0.3, source.getZ(), stack.copy());
                entity.setThrower(source);
                entity.setPickUpDelay(PICKUP_DELAY_TICKS);
                entity.setDeltaMovement(velocity);
                if (!spawner.test(c.level(), entity)) {
                    restore(source, placed, drops);
                    return abandon("the world refused the drop");
                }
                drops.add(entity);
                lineDrops.add(entity.getUUID());
            }
            lines.add(new HandoffRun.ThrownEntry(i, lineDrops, takenCount));
        }
        int count = placed.stream().mapToInt(ItemStack::getCount).sum();
        if (count <= 0 || !run.commitBundleThrow(lines, source.getX(), source.getY(), source.getZ())) {
            restore(source, placed, drops);
            return abandon("the giving bag changed while the handoff started");
        }
        List<UUID> ids = drops.stream().map(ItemEntity::getUUID).toList();
        summary = "threw " + count + " " + run.item() + " toward the other companion";
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("item", run.item());
        facts.put("thrown", Integer.toString(count));
        facts.put("drops", Integer.toString(ids.size()));
        if (run.entries().size() > 1) {
            facts.put("lines", Integer.toString(run.entries().size()));
        }
        c.decision(LogEvents.INVENTORY_DELTA, "handoff_thrown", facts);
        HandoffText.notifyOwners(c, run, "friendai.coordination.handoff_thrown", count, run.item());
        return TaskStatus.SUCCESS;
    }

    private TaskStatus abandon(String reason) {
        run.abandon(reason);
        summary = reason;
        return TaskStatus.FAILED;
    }

    /** Removes this attempt's drops from the world and returns every withdrawn stack to the same bag. */
    private void restore(CompanionEntity source, List<ItemStack> placed, List<@Nullable ItemEntity> drops) {
        for (ItemEntity drop : drops) {
            if (drop != null && !drop.isRemoved()) drop.discard();
        }
        for (ItemStack stack : placed) {
            ItemStack leftover = source.inventory().addItem(stack);
            if (!leftover.isEmpty()) {
                // The bag has no room only if it changed under us; the rest stays in the world rather than vanish.
                source.level()
                        .addFreshEntity(new ItemEntity(
                                source.level(), source.getX(), source.getEyeY() - 0.3, source.getZ(), leftover));
            }
        }
    }

    @Override
    public void stop(TaskContext c) {
        if (mover != null) {
            mover.stop(c);
            mover = null;
        }
        // A stop before the throw leaves the bag untouched; after it, the committed drops stay in the world.
        if (run.pending()) run.abandon("the handoff was stopped before the throw");
    }

    @Override
    public void onTerminal(TaskContext c) {
        stop(c);
    }

    /** The handoff has its own receipts; the brain does not repeat the physical throw as a separate task event. */
    @Override
    public boolean emitsEvents() {
        return false;
    }

    @Override
    public String describe() {
        return "carrying " + run.count() + " " + run.item() + " over to the other companion";
    }

    @Override
    public String debugStatus() {
        return (mover == null ? "standing" : mover.debugStatus()) + ", elapsed=" + ticks + ", target=" + run.targetId();
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
