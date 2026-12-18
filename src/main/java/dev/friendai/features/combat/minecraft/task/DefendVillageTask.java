package dev.friendai.features.combat.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.combat.RaidVerdict;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.movement.EntityApproach;
import java.util.Comparator;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.raid.Raid;
import net.minecraft.world.entity.raid.Raider;

/** Binds to the live raid at a village and defends it through the combat controller until the raid settles. */
public final class DefendVillageTask implements Task {
    private static final double RAIDER_RADIUS = 32.0;
    private final BlockPos center;
    private Raid raid;
    private LivingEntity fighting;
    private EntityApproach approach;
    private int waitTicks;
    private int ticks;
    private boolean engaged;
    private boolean failed;
    private boolean done;
    private String summary = "";

    public DefendVillageTask(BlockPos center) {
        this.center = center.immutable();
    }

    @Override
    public String type() {
        return "defend_village";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done || failed) return failed ? TaskStatus.FAILED : TaskStatus.SUCCESS;
        if (++ticks > 6_000) return fail("I could not finish defending the village in time");
        if (!(c.level() instanceof ServerLevel level)) return fail("I need a loaded world to defend a village");
        if (raid == null) {
            raid = level.getRaidAt(center);
            if (raid == null) {
                if (++waitTicks > 100) return fail("there is no active raid at the village");
                return TaskStatus.RUNNING;
            }
        }
        RaidVerdict.Outcome outcome =
                RaidVerdict.decide(true, raid.isVictory(), raid.isLoss(), raid.isStopped(), engaged);
        switch (outcome) {
            case VICTORY -> {
                summary = "defended the village against the raid";
                done = true;
                return TaskStatus.SUCCESS;
            }
            case LOST -> {
                return fail("the village raid was lost");
            }
            case STOPPED -> {
                return fail("the raid stopped before it was won");
            }
            case NOT_ATTRIBUTED -> {
                return fail("the raid was won without my help");
            }
            case WAITING -> {}
        }
        CompanionEntity companion = c.companion();
        List<Raider> raiders = level.getEntitiesOfClass(
                Raider.class,
                new net.minecraft.world.phys.AABB(center).inflate(RAIDER_RADIUS),
                raider -> raider.isAlive() && !raider.isRemoved());
        if (!raiders.isEmpty()) {
            LivingEntity next = raiders.stream()
                    .min(Comparator.comparingDouble(raider -> raider.distanceToSqr(companion)))
                    .orElseThrow();
            if (fighting != next) {
                fighting = next;
                if (approach != null) approach.stop(c);
                approach = new EntityApproach(2.5);
                approach.reset(c);
            }
            if (approach != null) {
                switch (approach.tick(c, fighting)) {
                    case MOVING -> {
                        return TaskStatus.RUNNING;
                    }
                    case REACHED, TARGET_GONE -> approach = null;
                    case UNREACHABLE -> {
                        approach = null;
                        fighting = null;
                        return TaskStatus.RUNNING;
                    }
                }
            }
            if (companion.combatController().target().orElse(null) != fighting) {
                companion.combatController().fight(fighting, true);
            }
            engaged = true;
            return TaskStatus.RUNNING;
        }
        fighting = null;
        return TaskStatus.RUNNING;
    }

    private TaskStatus fail(String reason) {
        summary = reason;
        failed = true;
        return TaskStatus.FAILED;
    }

    @Override
    public void stop(TaskContext c) {
        if (approach != null) approach.stop(c);
        if (fighting != null && c.companion().combatController().target().orElse(null) == fighting) {
            c.companion().combatController().stopFight();
        }
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public String describe() {
        return "defending the village against its raid";
    }
}
