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
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity;
import net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerState;
import net.minecraft.world.phys.Vec3;

/** Fights the mobs of a configured trial spawner and collects the trial key it ejects. */
public final class CompleteTrialChamberTask implements Task {
    private static final double MOB_RADIUS = 8.0;
    private static final int MAX_TICKS = 2_400;
    private static final ItemMatcher TRIAL_KEY =
            ItemMatcher.parse("minecraft:trial_key").orElseThrow();
    private final BlockPos spawner;
    private EntityApproach approach;
    private LivingEntity fighting;
    private DropCollector keyCollector;
    private int ticks;
    private int trialKeysAtStart;
    private String summary = "";
    private boolean failed;
    private boolean done;

    public CompleteTrialChamberTask(BlockPos spawner) {
        this.spawner = spawner.immutable();
    }

    @Override
    public boolean ownsDropCollection() {
        return true;
    }

    @Override
    public String type() {
        return "complete_trial_chamber";
    }

    @Override
    public void start(TaskContext c) {
        // A key carried before this task is not proof that this spawner was completed.
        trialKeysAtStart = InventoryOps.count(c.companion().inventory(), TRIAL_KEY);
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done || failed) return failed ? TaskStatus.FAILED : TaskStatus.SUCCESS;
        CompanionEntity companion = c.companion();
        var state = c.level().getBlockState(spawner);
        if (++ticks > MAX_TICKS) {
            String phase = c.level().getBlockEntity(spawner) instanceof TrialSpawnerBlockEntity e
                    ? e.getState().name()
                    : "none";
            return fail("I could not complete the trial chamber in time [phase=" + phase + ", mobs="
                    + companion
                            .level()
                            .getEntitiesOfClass(
                                    LivingEntity.class,
                                    new net.minecraft.world.phys.AABB(spawner).inflate(MOB_RADIUS),
                                    entity -> entity.isAlive() && entity instanceof Enemy)
                            .size()
                    + "]");
        }
        if (!state.is(net.minecraft.world.level.block.Blocks.TRIAL_SPAWNER)
                || !(c.level().getBlockEntity(spawner) instanceof TrialSpawnerBlockEntity spawnerEntity)) {
            return fail("there is no trial spawner at " + coords());
        }
        List<LivingEntity> mobs = c.level()
                .getEntitiesOfClass(
                        LivingEntity.class,
                        new net.minecraft.world.phys.AABB(spawner).inflate(MOB_RADIUS),
                        entity -> entity.isAlive()
                                && !entity.isRemoved()
                                && entity instanceof Enemy
                                && entity != companion);
        if (!mobs.isEmpty()) {
            if (keyCollector != null) {
                keyCollector.stop(c);
                keyCollector = null;
            }
            LivingEntity next = mobs.stream()
                    .min(Comparator.comparingDouble(entity -> entity.distanceToSqr(companion)))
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
                    case REACHED -> approach = null;
                    case TARGET_GONE -> approach = null;
                    case UNREACHABLE -> {
                        return fail("I can't reach the trial mob");
                    }
                }
            }
            if (companion.combatController().target().orElse(null) != fighting) {
                companion.combatController().fight(fighting, true);
            }
            return TaskStatus.RUNNING;
        }
        fighting = null;
        TrialSpawnerState phase = spawnerEntity.getState();
        if (phase == TrialSpawnerState.EJECTING_REWARD
                || phase == TrialSpawnerState.WAITING_FOR_REWARD_EJECTION
                || phase == TrialSpawnerState.COOLDOWN) {
            if (keyCollector == null) keyCollector = new DropCollector(Vec3.atCenterOf(spawner), 8, TRIAL_KEY);
            DropCollector.State collectorState = keyCollector.tick(c);
            if (InventoryOps.count(companion.inventory(), TRIAL_KEY) > trialKeysAtStart) {
                summary = "completed the trial spawner at " + coords() + " and collected a trial key";
                done = true;
                return TaskStatus.SUCCESS;
            }
            if (phase == TrialSpawnerState.COOLDOWN && collectorState == DropCollector.State.DONE) {
                return fail("the trial spawner finished without a trial key I could collect");
            }
            return TaskStatus.RUNNING;
        }
        return TaskStatus.RUNNING;
    }

    private String coords() {
        return spawner.getX() + " " + spawner.getY() + " " + spawner.getZ();
    }

    private TaskStatus fail(String reason) {
        summary = reason;
        failed = true;
        return TaskStatus.FAILED;
    }

    @Override
    public void stop(TaskContext c) {
        if (approach != null) approach.stop(c);
        if (keyCollector != null) keyCollector.stop(c);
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
        return "completing the trial spawner at " + coords();
    }
}
