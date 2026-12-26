package dev.friendai.features.coordination.minecraft.task;

import dev.friendai.agent.coordination.HandoffRun;
import dev.friendai.features.coordination.minecraft.HandoffText;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.Vec3;

/**
 * The receiving half of a physical handoff: wait for the giving companion's throw, then collect exactly the drops it
 * recorded through the ordinary pickup path — walk to them, wait out the vanilla delay, take only what the bag
 * accepts, and report what actually entered it for every bundle line.
 *
 * <p>A drop a bystander takes, a drop that despawns and a drop that stays out of reach or does not fit are not a
 * receipt. The task never invents items and never changes the terrain; leftover drops are recorded with their exact
 * item, count and location for a bounded follow-up collection.
 */
public final class HandoffReceiveTask implements Task {
    /** How long after the throw the receiver keeps trying to collect the drops, in ticks. */
    static final int COLLECT_BUDGET_TICKS = 240;
    /** How long the receiver waits for the giving companion to place the drops, in ticks. */
    private static final int WAIT_FOR_THROW_TICKS = 600;
    /** A hard ceiling even while the giver keeps reporting progress, so a lost body cannot hold the receiver. */
    private static final int MAX_WAIT_FOR_THROW_TICKS = 2_400;
    /** The furthest the receiver searches for the recorded drops, in blocks around the throw and its own feet. */
    private static final int MAX_SEARCH_RADIUS = 12;

    private final HandoffRun run;
    private List<DropCollector> collectors = List.of();
    private boolean[] collectorDone = new boolean[0];
    private int ticks;
    private int collectTicks;
    private long lastProgress = -1;
    private int sinceProgress;
    private String summary = "";

    public HandoffReceiveTask(HandoffRun run) {
        if (run == null) throw new IllegalArgumentException("a receiving handoff needs its run");
        this.run = run;
    }

    @Override
    public boolean ownsDropCollection() {
        return true;
    }

    @Override
    public String type() {
        return "handoff_receive";
    }

    @Override
    public void start(TaskContext c) {
        ticks = 0;
        collectTicks = 0;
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
        if (run.settled()) {
            // A retry or a stopped task never collects the same drops twice; it reports the recorded receipt.
            summary = receiptSummary();
            return run.fullyReceived() ? TaskStatus.SUCCESS : TaskStatus.FAILED;
        }
        if (collectors.isEmpty() && !setupCollectors(c)) {
            finish(c);
            return TaskStatus.FAILED;
        }
        collectTicks++;
        boolean allDone = true;
        for (int i = 0; i < collectors.size(); i++) {
            if (collectorDone[i]) continue;
            if (collectors.get(i).tick(c) == DropCollector.State.DONE) {
                collectorDone[i] = true;
            } else {
                allDone = false;
            }
        }
        if (!allDone && collectTicks < COLLECT_BUDGET_TICKS) return TaskStatus.RUNNING;
        return finish(c);
    }

    /** Builds one bounded collector per bundle line, restricted to exactly the drops that line threw. */
    private boolean setupCollectors(TaskContext c) {
        List<DropCollector> built = new ArrayList<>();
        List<ItemMatcher> parsed = new ArrayList<>();
        for (var entry : run.entries()) {
            ItemMatcher matcher = ItemMatcher.parse(entry.item()).orElse(null);
            if (matcher == null) {
                summary = "unknown item or tag: " + entry.item();
                List<Integer> zeros = new ArrayList<>();
                for (int i = 0; i < run.entries().size(); i++) zeros.add(0);
                run.settle(zeros, leftovers(c), c.level().getGameTime());
                return false;
            }
            parsed.add(matcher);
        }
        Vec3 origin = new Vec3(
                (run.originX() + c.companion().getX()) / 2.0,
                Math.min(run.originY(), c.companion().getY()),
                (run.originZ() + c.companion().getZ()) / 2.0);
        double span = Math.max(4.0, Math.sqrt(c.companion().distanceToSqr(origin)) + 2.0);
        int radius = (int) Math.min(MAX_SEARCH_RADIUS, Math.ceil(span));
        for (int i = 0; i < run.entries().size(); i++) {
            List<java.util.UUID> drops = run.dropsFor(i);
            if (drops.isEmpty()) {
                built.add(null);
                continue;
            }
            built.add(new DropCollector(origin, radius, parsed.get(i), Set.copyOf(drops)));
        }
        collectors = built;
        collectorDone = new boolean[built.size()];
        for (int i = 0; i < built.size(); i++) {
            if (built.get(i) == null) collectorDone[i] = true;
        }
        return true;
    }

    private TaskStatus finish(TaskContext c) {
        List<Integer> received = new ArrayList<>(collectors.size());
        for (int i = 0; i < run.entries().size(); i++) {
            DropCollector collector = i < collectors.size() ? collectors.get(i) : null;
            received.add(collector == null ? 0 : collector.collected());
        }
        List<HandoffRun.Leftover> leftovers = leftovers(c);
        run.settle(received, leftovers, c.level().getGameTime());
        summary = receiptSummary();
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("requested", Integer.toString(run.count()));
        facts.put("thrown", Integer.toString(run.thrownCount()));
        facts.put("received", Integer.toString(run.receivedCount()));
        facts.put("leftovers", Integer.toString(leftovers.size()));
        if (!leftovers.isEmpty()) {
            int leftCount = 0;
            StringBuilder leftItems = new StringBuilder();
            StringBuilder where = new StringBuilder();
            for (int i = 0; i < leftovers.size() && i < 6; i++) {
                HandoffRun.Leftover left = leftovers.get(i);
                leftCount += left.count();
                if (i > 0) {
                    leftItems.append("; ");
                    where.append("; ");
                }
                leftItems.append(left.count()).append(' ').append(left.item());
                where.append(String.format(java.util.Locale.ROOT, "%.1f,%.1f,%.1f", left.x(), left.y(), left.z()));
            }
            facts.put("leftover_items", leftItems.toString());
            facts.put("leftover_count", Integer.toString(leftCount));
            facts.put("leftover_at", where.toString());
        }
        if (leftovers.size() > 6) facts.put("leftover_overflow", Integer.toString(leftovers.size() - 6));
        if (run.entries().size() > 1) {
            StringBuilder perLine = new StringBuilder();
            for (int i = 0; i < run.entries().size(); i++) {
                if (i > 0) perLine.append("; ");
                perLine.append(run.receipts().get(i).item())
                        .append(' ')
                        .append(run.receipts().get(i).received())
                        .append('/')
                        .append(run.receipts().get(i).thrown());
            }
            facts.put("receipts", perLine.toString());
            facts.put("lines", Integer.toString(run.entries().size()));
        }
        c.decision(LogEvents.INVENTORY_DELTA, "handoff_receipt", facts);
        notify(c);
        if (run.fullyReceived()) {
            if (run.betweenTeammates()) {
                creditTeammates(c);
            }
            return TaskStatus.SUCCESS;
        }
        // A partial pickup is an honest failure: what stayed behind is not a receipt.
        return TaskStatus.FAILED;
    }

    /** The exact recorded drops that still exist in the world, with their current item, count and position. */
    private List<HandoffRun.Leftover> leftovers(TaskContext c) {
        List<HandoffRun.Leftover> found = new ArrayList<>();
        for (var entry : run.entries()) {
            for (var dropId : dropsForEntry(entry)) {
                if (c.level().getEntity(dropId) instanceof ItemEntity drop
                        && !drop.isRemoved()
                        && !drop.getItem().isEmpty()) {
                    String item = BuiltInRegistries.ITEM
                            .getKey(drop.getItem().getItem())
                            .toString();
                    found.add(new HandoffRun.Leftover(
                            dropId,
                            item,
                            drop.getItem().getCount(),
                            drop.getX(),
                            drop.getY(),
                            drop.getZ(),
                            c.level().dimension().identifier().toString()));
                }
            }
        }
        return List.copyOf(found);
    }

    private List<java.util.UUID> dropsForEntry(dev.friendai.agent.coordination.HandoffEntry entry) {
        List<java.util.UUID> result = new ArrayList<>();
        var entries = run.entries();
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).item().equals(entry.item())) {
                result.addAll(run.dropsFor(i));
            }
        }
        return result;
    }

    private String receiptSummary() {
        if (run.entries().size() == 1) {
            int received = run.receivedCount();
            return received >= run.thrownCount()
                    ? "received " + received + " " + run.item()
                    : "received " + received + " of " + run.thrownCount() + " " + run.item();
        }
        StringBuilder lines = new StringBuilder();
        for (int i = 0; i < run.entries().size(); i++) {
            if (i > 0) lines.append(", ");
            var receipt = run.receipts().get(i);
            lines.append(receipt.received())
                    .append('/')
                    .append(receipt.thrown())
                    .append(' ')
                    .append(receipt.item());
        }
        return "received " + run.receivedCount() + " of " + run.thrownCount() + " items (" + lines + ")";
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

    private void notify(TaskContext c) {
        if (run.fullyReceived()) {
            HandoffText.notifyOwners(c, run, "friendai.coordination.handoff_received", run.receivedCount(), run.item());
        } else {
            HandoffText.notifyOwners(
                    c,
                    run,
                    "friendai.coordination.handoff_partly_received",
                    run.receivedCount(),
                    run.thrownCount(),
                    run.item());
        }
        if (!run.leftovers().isEmpty()) {
            StringBuilder items = new StringBuilder();
            StringBuilder where = new StringBuilder();
            for (int i = 0; i < run.leftovers().size() && i < 6; i++) {
                HandoffRun.Leftover left = run.leftovers().get(i);
                if (i > 0) {
                    items.append(", ");
                    where.append("; ");
                }
                items.append(left.count()).append(' ').append(left.item());
                where.append(String.format(java.util.Locale.ROOT, "%.1f, %.1f, %.1f", left.x(), left.y(), left.z()));
            }
            HandoffText.notifyOwners(
                    c, run, "friendai.coordination.handoff_leftovers", items.toString(), where.toString());
        }
    }

    @Override
    public void stop(TaskContext c) {
        run.abandon("the receiving companion stopped before the throw");
        if (!collectors.isEmpty()) {
            for (DropCollector collector : collectors) {
                if (collector != null) collector.stop(c);
            }
        }
        if (run.thrown() && !run.settled()) {
            // Stopped mid-pickup: keep only what actually entered the bag and record the exact remainder.
            List<Integer> received = new ArrayList<>();
            for (int i = 0; i < run.entries().size(); i++) {
                DropCollector collector = i < collectors.size() ? collectors.get(i) : null;
                received.add(collector == null ? 0 : collector.collected());
            }
            run.settle(received, leftovers(c), c.level().getGameTime());
        }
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
        // Publish inactivity, not total elapsed time: a progressing giver must not be stopped at the inactivity
        // deadline while the hard ceiling still bounds a lost body in tick().
        return run.pending() ? sinceProgress : -1;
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
                + run.receivedCount()
                + ", leftovers="
                + run.leftovers().size()
                + ", elapsed="
                + ticks;
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
