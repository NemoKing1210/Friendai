package dev.friendai.features.combat.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.EntityApproach;
import java.util.Comparator;
import java.util.List;
import net.minecraft.world.entity.boss.wither.WitherBoss;

/** Fights the nearest live Wither and collects the real Nether Star it drops. */
public final class DefeatWitherTask implements Task {
    private static final double SEARCH_RADIUS = 12.0;
    private static final int MAX_TICKS = 2_400;
    private static final ItemMatcher STAR =
            ItemMatcher.parse("minecraft:nether_star").orElseThrow();
    private WitherBoss target;
    private DropCollector collector;
    private EntityApproach approach;
    private int ticks;
    private String summary = "";
    private boolean failed;
    private boolean done;

    @Override
    public String type() {
        return "defeat_wither";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done || failed) return failed ? TaskStatus.FAILED : TaskStatus.SUCCESS;
        if (++ticks > MAX_TICKS) return fail("I could not finish the Wither in time");
        CompanionEntity companion = c.companion();
        if (target == null) {
            List<WitherBoss> found = c.level()
                    .getEntitiesOfClass(
                            WitherBoss.class,
                            companion.getBoundingBox().inflate(SEARCH_RADIUS),
                            wither -> wither.isAlive() && !wither.isRemoved());
            target = found.stream()
                    .min(Comparator.comparingDouble(wither -> wither.distanceToSqr(companion)))
                    .orElse(null);
            if (target == null) return fail("I don't see a Wither nearby");
        }
        if (target.isAlive() && !target.isRemoved()) {
            if (approach == null
                    && companion.distanceTo(target) > 3.0
                    && companion.combatController().target().orElse(null) != target) {
                approach = new EntityApproach(3.0);
                approach.reset(c);
            }
            if (approach != null) {
                switch (approach.tick(c, target)) {
                    case UNREACHABLE -> {
                        return fail("I can't reach the Wither");
                    }
                    case MOVING -> {
                        return TaskStatus.RUNNING;
                    }
                    case REACHED -> approach = null;
                    case TARGET_GONE -> approach = null;
                }
            }
            if (companion.combatController().target().orElse(null) != target) {
                companion.combatController().fight(target, true);
            }
            return TaskStatus.RUNNING;
        }
        if (collector == null) {
            collector = new DropCollector(target.position(), 12, STAR);
        }
        if (collector.tick(c) == DropCollector.State.COLLECTING) return TaskStatus.RUNNING;
        if (InventoryOps.count(companion.inventory(), STAR) < 1) {
            return fail("the Wither is defeated, but I have no Nether Star from it");
        }
        summary = "defeated the Wither and collected the Nether Star";
        done = true;
        return TaskStatus.SUCCESS;
    }

    private TaskStatus fail(String reason) {
        summary = reason;
        failed = true;
        return TaskStatus.FAILED;
    }

    @Override
    public void stop(TaskContext c) {
        if (collector != null) collector.stop(c);
        if (approach != null) approach.stop(c);
        if (target != null && c.companion().combatController().target().orElse(null) == target) {
            c.companion().combatController().stopFight();
        }
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public String describe() {
        return "defeating the Wither and collecting its Nether Star";
    }
}
