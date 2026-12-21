package dev.friendai.features.coordination.minecraft.task;

import dev.friendai.agent.coordination.HandoffRun;
import dev.friendai.features.coordination.minecraft.HandoffText;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.phys.Vec3;

/**
 * The receiving half of a physical handoff: wait for the giving companion's throw, then collect exactly the drops it
 * recorded through the ordinary pickup path — walk to them, wait out the vanilla delay, take only what the bag
 * accepts, and report what actually entered it.
 *
 * <p>A drop a bystander takes, a drop that despawns and a drop that stays out of reach are not a receipt. The task
 * never invents items and never changes the terrain.
 */
public final class HandoffReceiveTask implements Task {
    /** How long after the throw the receiver keeps trying to collect the drops, in ticks. */
    private static final int COLLECT_BUDGET_TICKS = 240;
    /** How long the receiver waits for the giving companion to place the drops, in ticks. */
    private static final int WAIT_FOR_THROW_TICKS = 600;
    /** A hard ceiling even while the giver keeps reporting progress, so a lost body cannot hold the receiver. */
    private static final int MAX_WAIT_FOR_THROW_TICKS = 2_400;
    /** The furthest the receiver searches for the recorded drops, in blocks around the throw and its own feet. */
    private static final int MAX_SEARCH_RADIUS = 12;

    private final HandoffRun run;
    private DropCollector collector;
    private int ticks;
    private long lastProgress = -1;
    private int sinceProgress;
    private String summary = "";

    public HandoffReceiveTask(HandoffRun run) {
        if (run == null) throw new IllegalArgumentException("a receiving handoff needs its run");
        this.run = run;
    }

    @Override
    public String type() {
        return "handoff_receive";
    }

    @Override
    public void start(TaskContext c) {
        ticks = 0;
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        ticks++;
        if (!run.targetId().equals(c.companion().getUUID())
                || !run.toOwner().equals(c.companion().ownerUuid())) {
            summary = "the receiving companion changed";
            run.abandon(summary);
            return TaskStatus.FAILED;
        }
        if (run.abandoned()) {
            summary = run.reason().isEmpty() ? "the handoff stopped before the throw" : run.reason();
            return TaskStatus.FAILED;
        }
        if (run.pending()) {
            // The giver's walk is bounded by lack of progress, so this wait is too: every reported step closer
            // restarts the interval instead of expiring while the item is still on its way.
            long progress = run.progressTick();
            if (progress != lastProgress) {
                lastProgress = progress;
                sinceProgress = 0;
            } else {
                sinceProgress++;
            }
            if (sinceProgress > WAIT_FOR_THROW_TICKS || ticks > MAX_WAIT_FOR_THROW_TICKS) {
                summary = "the other companion never placed the items";
                run.abandon(summary);
                return TaskStatus.FAILED;
            }
            return TaskStatus.RUNNING;
        }
        if (collector == null) {
            ItemMatcher matcher = ItemMatcher.parse(run.item()).orElse(null);
            if (matcher == null) {
                summary = "unknown item or tag: " + run.item();
                return TaskStatus.FAILED;
            }
            Vec3 origin = new Vec3(
                    (run.originX() + c.companion().getX()) / 2.0,
                    Math.min(run.originY(), c.companion().getY()),
                    (run.originZ() + c.companion().getZ()) / 2.0);
            double span = Math.max(4.0, Math.sqrt(c.companion().distanceToSqr(origin)) + 2.0);
            collector = new DropCollector(
                    origin, (int) Math.min(MAX_SEARCH_RADIUS, Math.ceil(span)), matcher, Set.copyOf(run.drops()));
        }
        boolean done = collector.tick(c) == DropCollector.State.DONE;
        int received = collector.collected();
        if (!done && ticks < WAIT_FOR_THROW_TICKS + COLLECT_BUDGET_TICKS) return TaskStatus.RUNNING;
        summary = received >= run.thrownCount()
                ? "received " + received + " " + run.item()
                : "received " + received + " of " + run.thrownCount() + " " + run.item();
        c.decision(
                LogEvents.INVENTORY_DELTA,
                "handoff_receipt",
                Map.of(
                        "requested", Integer.toString(run.count()),
                        "thrown", Integer.toString(run.thrownCount()),
                        "received", Integer.toString(received)));
        notify(c, received);
        // A partial pickup is an honest failure: what stayed behind is not a receipt.
        if (received >= run.thrownCount()) {
            if (run.betweenTeammates()) {
                creditTeammates(c);
            }
            return TaskStatus.SUCCESS;
        }
        return TaskStatus.FAILED;
    }

    /** A confirmed teammate handoff is one verified shared deed; its drop identity makes a replay credit nothing. */
    private void creditTeammates(TaskContext c) {
        if (run.drops().isEmpty() || c.companion().ownerUuid() == null) {
            return;
        }
        if (!(c.level().getEntity(run.sourceId()) instanceof dev.friendai.entity.CompanionEntity giver)) {
            return;
        }
        var source = giver.companionId().orElse(null);
        var target = c.companion().companionId().orElse(null);
        if (source == null || target == null) {
            return;
        }
        String receipt = "handoff:" + run.drops().getFirst();
        int day = (int) (c.level().getGameTime() / 24_000L);
        c.creditTeammateDeed(source, target, receipt, "received a handoff", 2, day);
    }

    private void notify(TaskContext c, int received) {
        if (received >= run.thrownCount()) {
            HandoffText.notifyOwners(c, run, "friendai.coordination.handoff_received", received, run.item());
        } else {
            HandoffText.notifyOwners(
                    c, run, "friendai.coordination.handoff_partly_received", received, run.thrownCount(), run.item());
        }
    }

    @Override
    public void stop(TaskContext c) {
        run.abandon("the receiving companion stopped before the throw");
        if (collector != null) collector.stop(c);
    }

    @Override
    public void onTerminal(TaskContext c) {
        stop(c);
    }

    /** The receipt has its own diagnostic record; the brain does not repeat it as a separate task event. */
    @Override
    public boolean emitsEvents() {
        return false;
    }

    @Override
    public int waitingTicks() {
        return run.pending() ? ticks : -1;
    }

    @Override
    public int waitingLimitTicks() {
        return run.pending() ? WAIT_FOR_THROW_TICKS : 0;
    }

    @Override
    public String describe() {
        return "waiting for " + run.count() + " " + run.item() + " from the other companion";
    }

    @Override
    public String debugStatus() {
        return "run="
                + run.state()
                + ", received="
                + (collector == null ? 0 : collector.collected())
                + ", elapsed="
                + ticks;
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
