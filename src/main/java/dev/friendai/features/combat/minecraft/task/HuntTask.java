package dev.friendai.features.combat.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.combat.minecraft.CombatController;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.targeting.Threats;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Hunts and kills mobs of a kind near where it started, then collects the drops. */
public final class HuntTask implements Task {
    private final Predicate<EntityType<?>> matcher;
    private final String label;
    private final int count;
    private final int radius;
    /** The owner asked for this hunt by name, so villagers and golems are fair game (see {@link Threats}). */
    private final boolean ownerOrdered;

    private final Set<UUID> skipped = new HashSet<>();
    private final Set<UUID> unreachable = new HashSet<>();
    private final int alreadyKilled;
    private Vec3 origin;
    private LivingEntity target;
    private int kills;
    private String summary = "";

    public HuntTask(Predicate<EntityType<?>> matcher, String label, int count, int radius) {
        this(matcher, label, count, radius, false);
    }

    public HuntTask(Predicate<EntityType<?>> matcher, String label, int count, int radius, boolean ownerOrdered) {
        this(matcher, label, count, radius, ownerOrdered, 0);
    }

    /** A resumed hunt keeps its confirmed kills so the remaining quota is never re-counted or replayed. */
    public HuntTask(
            Predicate<EntityType<?>> matcher,
            String label,
            int count,
            int radius,
            boolean ownerOrdered,
            int alreadyKilled) {
        this.matcher = matcher;
        this.label = label;
        this.count = count;
        this.radius = radius;
        this.ownerOrdered = ownerOrdered;
        this.alreadyKilled = Math.max(0, Math.min(count, alreadyKilled));
    }

    @Override
    public String type() {
        return "attack";
    }

    @Override
    public void start(TaskContext c) {
        origin = c.companion().position();
        kills = alreadyKilled;
        skipped.clear();
        unreachable.clear();
        target = null;
    }

    /** Explicit owner intent only: free-time queue work runs under the owner principal but stays autonomous. */
    private boolean ownerIntent(TaskContext c) {
        return ownerOrdered && !c.autonomous();
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        CompanionEntity companion = c.companion();
        CombatController controller = companion.combatController();
        boolean ownerOrder = ownerIntent(c);
        if (target != null && !ownerOrder && inPen(c, target)) {
            if (controller.state() == CombatController.State.FIGHTING) controller.stopFight();
            skipped.add(target.getUUID());
            target = null;
            return TaskStatus.RUNNING;
        }
        if (controller.state() == CombatController.State.FIGHTING) {
            return TaskStatus.RUNNING;
        }
        // A heal pauses the fight without ending it: the target is still being fought, so the hunt waits instead of
        // marking the live target unreachable and abandoning it.
        if (controller.state() == CombatController.State.EATING) {
            return TaskStatus.RUNNING;
        }
        // The kill's drops are on the ground: stay until the controller has walked them into the inventory, so the
        // task never reports a kill whose loot it left behind.
        if (controller.looting()) {
            return TaskStatus.RUNNING;
        }
        if (target != null) {
            // Only a death confirmed by the combat controller receipt counts. A target discarded alive, unloaded or
            // removed by another actor is not a kill and must not satisfy the quota.
            if (controller.lastFightKilled()
                    && (target.isDeadOrDying() || target.getHealth() <= 0.0F || target.isRemoved())) {
                kills++;
            } else {
                unreachable.add(target.getUUID());
            }
            target = null;
        }
        if (kills >= count) {
            summary = successSummary();
            return TaskStatus.SUCCESS;
        }
        LivingEntity next = nearest(c);
        if (next == null) {
            summary = failureSummary();
            return TaskStatus.FAILED;
        }
        controller.fight(next);
        if (controller.state() == CombatController.State.FIGHTING) {
            target = next;
        }
        return TaskStatus.RUNNING;
    }

    private LivingEntity nearest(TaskContext c) {
        CompanionEntity companion = c.companion();
        boolean ownerOrder = ownerIntent(c);
        List<LivingEntity> nearby = c.level()
                .getEntitiesOfClass(
                        LivingEntity.class,
                        new AABB(origin, origin).inflate(radius),
                        entity -> entity.isAlive() && !entity.isRemoved() && matcher.test(entity.getType()));
        LivingEntity best = null;
        double bestDistance = Double.MAX_VALUE;
        for (LivingEntity entity : nearby) {
            if (c.level()
                            .clip(new ClipContext(
                                    companion.getEyePosition(),
                                    entity.getBoundingBox().getCenter(),
                                    ClipContext.Block.COLLIDER,
                                    ClipContext.Fluid.NONE,
                                    companion))
                            .getType()
                    != HitResult.Type.MISS) continue;
            if (Threats.isProtected(entity, companion, ownerOrder) || (!ownerOrder && inPen(c, entity))) {
                skipped.add(entity.getUUID());
                continue;
            }
            if (unreachable.contains(entity.getUUID())) {
                continue;
            }
            double distance = entity.distanceToSqr(companion);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = entity;
            }
        }
        return best;
    }

    /** Whether the body stands inside a pen the owner marked; an explicit owner order ignores this rule. */
    private static boolean inPen(TaskContext c, LivingEntity entity) {
        var places = c.placeService().book(c.companion()).all();
        String dimension = entity.level().dimension().identifier().toString();
        return dev.friendai.foundation.places.PlaceProtection.inPen(
                places,
                dimension,
                new dev.friendai.foundation.spatial.Pos(entity.getBlockX(), entity.getBlockY(), entity.getBlockZ()));
    }

    private String successSummary() {
        return "killed " + kills + " " + label + skippedClause();
    }

    private String failureSummary() {
        String text = kills == 0
                ? "no " + label + " within " + radius + " blocks"
                : "killed " + kills + " of " + count + " " + label + ", no more nearby";
        return text + skippedClause();
    }

    private String skippedClause() {
        return skipped.isEmpty() ? "" : "; skipped " + skipped.size() + " that belong to someone";
    }

    @Override
    public String saveData() {
        return dev.friendai.features.combat.minecraft.task.HuntCheckpoints.encode(
                label, count, kills, radius, ownerOrdered);
    }

    @Override
    public void stop(TaskContext c) {
        c.companion().combatController().stopLooting();
        c.companion().combatController().stopFight();
        c.companion().getNavigation().stop();
    }

    @Override
    public String describe() {
        return "hunting " + count + " " + label;
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
