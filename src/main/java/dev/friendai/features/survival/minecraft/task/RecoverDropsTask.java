package dev.friendai.features.survival.minecraft.task;

import dev.friendai.entity.CompanionCarryData;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.survival.DeathRecord;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.places.PortalRoutePolicy;
import dev.friendai.task.PortalTrips;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.world.movement.Approach;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Walks back to where the companion died and collects what it dropped there.
 *
 * <p>The trip has two phases on purpose: a journey to the death site on the normal navigator, then one bounded local
 * collection round, because a round that had to walk ninety blocks would spend its whole budget on the road. The drops
 * are recorded with the item entities they spawned, so the collector takes those and nothing else, and a spot that
 * turned into lava or fire is refused instead of walked into. The record is cleared only when the site is resolved —
 * collected, or provably gone — or when the trip is explicitly abandoned; a partial round keeps it so a later attempt
 * can finish the job.
 */
public final class RecoverDropsTask implements Task {
    /** How far around the death spot a drop may lie; the death itself can throw a stack a few blocks. */
    private static final int COLLECT_RADIUS = 16;
    /**
     * How close to the site the body counts as already arrived. The site cell itself is the one cell no stance can
     * approach (the body occupies it), so a respawn on the death spot must start the round where it stands.
     */
    private static final double SITE_REACHED = 2.0;
    /** How far the collector is asked to look; the death itself can throw a stack a few blocks. */
    private static final int MAX_REACH = 96;
    /**
     * Older than this and the items are gone: vanilla removes an item entity after {@code ItemEntity.LIFETIME}
     * (6000 ticks), so a trip is promised only inside the margin.
     */
    private static final long DEADLINE_TICKS = 5_400;
    /** A round that moves nothing for this long is reported instead of retried until the deadline. */
    private static final long STALLED_TICKS = 200;
    /** A collector that never saw one of our drops stops after this long instead of scanning forever. */
    private static final long EMPTY_SEARCH_TICKS = 100;
    /** Below this health or food the trip is abandoned rather than risked. */
    private static final int MIN_HEALTH = 6;

    private static final int MIN_FOOD = 6;

    private @Nullable BlockPos target;
    private @Nullable String destinationDimension;
    private @Nullable UUID owner;
    /** The acting companion's identity: its death record is per identity, not per owner. */
    private @Nullable CompanionId companionId;

    private Set<UUID> recorded = Set.of();
    private int expectedStacks;
    private @Nullable DropCollector collector;
    private @Nullable Approach journey;
    private @Nullable Task travel;
    private boolean arrived;
    private boolean failed;
    private long startedAt;
    private long lastProgressAt;
    private int lastCollected;
    private String summary = "no drops to recover";

    @Override
    public boolean ownsDropCollection() {
        return true;
    }

    @Override
    public String type() {
        return "recover_drops";
    }

    @Override
    public void start(TaskContext c) {
        CompanionEntity companion = c.companion();
        owner = companion.ownerUuid();
        companionId = companion.companionId().orElse(null);
        if (owner == null) {
            fail("I have no owner to recover things for");
            return;
        }
        CompanionCarryData store = CompanionCarryData.get(c.level().getServer());
        if (store.refusedRecovery(dropsKey(owner))) {
            abandon(c, "you told me not to go back for my things");
            return;
        }
        Optional<DeathRecord> open = store.openDrops(dropsKey(owner));
        if (open.isEmpty()) {
            fail("I left nothing behind");
            return;
        }
        DeathRecord death = open.get();
        if (death.drops().unrecoverable()) {
            abandon(c, "my things burnt or fell where I cannot reach them");
            return;
        }
        if (tooLate(c, death)) {
            abandon(c, "my things are long gone by now");
            return;
        }
        if (companion.getHealth() < MIN_HEALTH || c.foodLevel() < MIN_FOOD) {
            fail("I am too hurt or too hungry for that trip");
            return;
        }
        target = new BlockPos(death.x(), death.y(), death.z());
        recorded = Set.copyOf(death.drops().entities());
        expectedStacks = Math.max(death.drops().stacks().size(), recorded.size());
        if (hazard(c, target)) {
            target = null;
            abandon(c, "the place I died is on fire or full of lava");
            return;
        }
        String here = c.level().dimension().identifier().getPath();
        if (!death.dimension().equals(here)) {
            if (PortalRoutePolicy.routeKind(here, death.dimension()).isEmpty()) {
                abandon(c, "I can't reach my things in " + death.dimension() + " from " + here + " through a portal");
                return;
            }
            travel = PortalTrips.toDimension(death.dimension(), true);
            travel.start(c);
            return;
        }
        if (hazardAtDestination(c)) {
            fail("the place I died is on fire or full of lava");
            return;
        }
        double away = companion.position().distanceTo(Vec3.atCenterOf(target));
        if (away > MAX_REACH) {
            abandon(c, "where I died is too far to walk from here");
            return;
        }
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (failed) {
            return TaskStatus.FAILED;
        }
        if (travel != null) {
            TaskStatus status = travel.tick(c);
            if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
            String reason = travel.resultSummary();
            travel = null;
            if (status == TaskStatus.FAILED) {
                // A blocked portal or a temporary route failure preserves the record for a later legitimate retry.
                fail(reason == null || reason.isBlank() ? "I can't reach the dimension my things are in" : reason);
                return TaskStatus.FAILED;
            }
            if (hazardAtDestination(c)) {
                fail("the place I died is on fire or full of lava");
                return TaskStatus.FAILED;
            }
        }
        if (target == null || owner == null) {
            summary = "no drops to recover";
            return TaskStatus.SUCCESS;
        }
        if (hazardAtDestination(c)) {
            fail("the place I died is on fire or full of lava");
            return TaskStatus.FAILED;
        }
        if (!arrived && journey == null && alreadyThere(c)) {
            // A body that came back within the round's own radius needs no walk, and the site cell itself has no
            // stance to approach: a respawn on the death spot would otherwise report that it cannot get back.
            arrived = true;
        }
        if (!arrived) {
            if (journey == null) journey = new Approach(target);
            switch (journey.tick(c)) {
                case UNREACHABLE -> {
                    // Keep the record: a blocked route or closed entrance is retryable while the drops live.
                    fail("I can't find a way back to where I died");
                    return TaskStatus.FAILED;
                }
                case MOVING -> {
                    return TaskStatus.RUNNING;
                }
                case IN_REACH -> arrived = true;
            }
        }
        if (collector == null) {
            // The journey did the walking; the round only collects what lies around the site.
            collector = new DropCollector(Vec3.atCenterOf(target), COLLECT_RADIUS, null, recorded);
            startedAt = c.level().getGameTime();
            lastProgressAt = startedAt;
            lastCollected = 0;
        }
        DropCollector.State state = collector.tick(c);
        if (collector.collected() != lastCollected) {
            lastCollected = collector.collected();
            lastProgressAt = c.level().getGameTime();
        }
        if (state == DropCollector.State.COLLECTING) {
            // Nothing of ours lies there any more (the owner took it, it burnt, it despawned): stop looking.
            if (!collector.sawIntended() && c.level().getGameTime() - startedAt > EMPTY_SEARCH_TICKS) {
                summary = "I got back to the spot and my things were gone";
                finish(c);
                return TaskStatus.SUCCESS;
            }
            // A stalled round (no room in the bag, a drop behind a wall) reports what is left instead of looping, and
            // keeps the record: the site is not resolved, so a later attempt may still finish it.
            if (c.level().getGameTime() - lastProgressAt > STALLED_TICKS) {
                summary = "fetched " + collector.collectedStacks().size() + " of " + expectedStacks
                        + " stacks; the rest stay on the ground";
                failed = true;
                return TaskStatus.FAILED;
            }
            return TaskStatus.RUNNING;
        }
        int recovered = collector.collectedStacks().size();
        summary = "recovered " + recovered + " of " + expectedStacks + " stacks";
        int stillThere = collector.leftovers().size();
        int delayed = collector.delayedLeft();
        if (stillThere > 0) {
            summary += ", " + stillThere + " left on the ground";
        }
        if (delayed > 0) {
            summary += ", " + delayed + " still settling";
        }
        int liveAttributed = liveAttributedDrops(c);
        if (stillThere > 0 || delayed > 0 || liveAttributed > 0) {
            // The round ended while some of the owner's things are still out there (including a live attributed drop
            // the collector's navigation excluded): keep the death record so a later attempt can finish.
            if (liveAttributed > 0 && stillThere == 0 && delayed == 0) {
                summary += ", " + liveAttributed + " attributed drop" + (liveAttributed == 1 ? "" : "s")
                        + " still out of reach";
            }
            failed = true;
            return TaskStatus.FAILED;
        }
        finish(c);
        return TaskStatus.SUCCESS;
    }

    /** Live item entities still on the ground among the exact drops attributed to this death record. */
    private int liveAttributedDrops(TaskContext c) {
        int live = 0;
        for (UUID id : recorded) {
            var entity = c.level().getEntity(id);
            if (entity instanceof net.minecraft.world.entity.item.ItemEntity item
                    && item.isAlive()
                    && !item.isRemoved()
                    && !item.getItem().isEmpty()) {
                live++;
            }
        }
        return live;
    }

    private boolean hazardAtDestination(TaskContext c) {
        if (target == null || destinationDimension == null) return false;
        String here = c.level().dimension().identifier().toString();
        if (!destinationDimension.equals(here)) return false;
        if (!c.level().hasChunkAt(target)) return false;
        return hazard(c, target);
    }

    @Override
    public void stop(TaskContext c) {
        if (travel != null) {
            travel.stop(c);
            travel = null;
        }
        if (journey != null) {
            journey.stop(c);
        }
        if (collector != null) {
            collector.stop(c);
        }
    }

    @Override
    public String saveData() {
        return target == null || owner == null || failed ? null : "recover";
    }

    @Override
    public String describe() {
        return target == null
                ? "looking for what I dropped"
                : "fetching what I dropped at " + target.getX() + " " + target.getY() + " " + target.getZ();
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    /** Whether the body stands on the site: the round takes what is at its feet, so there is nothing to walk to. */
    private boolean alreadyThere(TaskContext c) {
        return target != null && c.companion().position().distanceTo(Vec3.atCenterOf(target)) <= SITE_REACHED;
    }

    private void fail(String reason) {
        failed = true;
        summary = reason;
    }

    /** A terminal refusal: the record is dropped so the same hopeless trip is not planned again. */
    private void abandon(TaskContext c, String reason) {
        fail(reason);
        finish(c);
    }

    /** Ends the attempt for good: the record is cleared so a finished trip is not retried. */
    private void finish(TaskContext c) {
        if (owner != null) {
            CompanionCarryData.get(c.level().getServer()).clearDrops(dropsKey(owner));
        }
    }

    /**
     * The identity the death record is keyed by: this companion's own id so a sibling never reads or clears another
     * companion's drops; the owner key only as a legacy fallback before identities existed.
     */
    private CompanionId dropsKey(UUID fallbackOwner) {
        return companionId != null ? companionId : CompanionId.legacy(fallbackOwner);
    }

    private static boolean tooLate(TaskContext c, DeathRecord death) {
        return c.level().getGameTime() - death.tick() > DEADLINE_TICKS;
    }

    private static boolean hazard(TaskContext c, BlockPos pos) {
        return c.level().getFluidState(pos).is(FluidTags.LAVA)
                || c.level().getBlockState(pos).is(Blocks.FIRE)
                || c.level().getBlockState(pos).is(Blocks.LAVA);
    }

    /** Whether the record still has drops this task can look for. */
    public static boolean anythingToFetch(TaskContext c, UUID owner) {
        return CompanionCarryData.get(c.level().getServer())
                .openDrops(identityOf(c, owner))
                .filter(death -> !death.drops().unrecoverable())
                .filter(death -> !death.dimension().isEmpty())
                .isPresent();
    }

    /** The acting companion's own identity, or the owner's legacy key when the body has none. */
    private static CompanionId identityOf(TaskContext c, UUID owner) {
        return c.companion() == null
                ? CompanionId.legacy(owner)
                : c.companion().companionId().orElse(CompanionId.legacy(owner));
    }

    /** The recorded entity ids, for a caller that wants to know what the trip is about without starting it. */
    public static List<UUID> recordedEntities(TaskContext c, UUID owner) {
        return CompanionCarryData.get(c.level().getServer())
                .openDrops(identityOf(c, owner))
                .map(death -> death.drops().entities())
                .orElse(List.of());
    }
}
