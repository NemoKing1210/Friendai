package dev.friendai.features.inventory.minecraft.task;

import com.google.gson.JsonObject;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.features.inventory.HeldItemOrder;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.interact.ContainerAccess;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * Brings more of the item in the owner's main hand: captures the live held item and shown count, plans real
 * carried/container/ground stock through {@link HeldItemOrder}, asks for owner confirmation before crafting or
 * obtaining a shortfall, gathers through the ordinary take/pickup/obtain tasks and delivers by real drop to the owner.
 */
public final class BringHeldItemTask implements Task {
    public static final String TYPE = "bring_like_held";
    private static final double OWNER_RANGE = 32.0;
    private static final int STOCK_RADIUS = 16;
    private static final int MAX_STOCK_CONTAINERS = 16;

    public static final String ARG_ITEM = "_friendai_held_item";
    public static final String ARG_SHOWN = "_friendai_held_shown";
    public static final String ARG_AT = "_friendai_held_at";

    /** Composition seam so this inventory task never names another feature's acquisition task. */
    @FunctionalInterface
    public interface ObtainFactory {
        Task create(String itemId, int count);

        static ObtainFactory unavailable() {
            return (itemId, count) -> new Task() {
                @Override
                public String type() {
                    return "unavailable";
                }

                @Override
                public void start(TaskContext c) {}

                @Override
                public TaskStatus tick(TaskContext c) {
                    return TaskStatus.FAILED;
                }

                @Override
                public void stop(TaskContext c) {}

                @Override
                public String describe() {
                    return "obtain an item";
                }

                @Override
                public String resultSummary() {
                    return "no acquisition factory is configured";
                }
            };
        }
    }

    public record StockPlan(HeldItemOrder.Stock stock, List<BlockPos> containers) {
        public StockPlan {
            containers = List.copyOf(containers);
        }
    }

    private enum Phase {
        INIT,
        CONTAINERS,
        GROUND,
        OBTAIN,
        DELIVER,
        DONE
    }

    private final HeldItemOrder.Sample sample;
    private final int requested;
    private final boolean confirmed;
    private final ObtainFactory obtainFactory;
    private ItemMatcher matcher;
    private Item item;
    private HeldItemOrder.Plan plan;
    private List<BlockPos> containerTargets = List.of();
    private int containerIndex;
    private int takenFromContainers;
    private int pickedFromGround;
    private Phase phase = Phase.INIT;
    private Task child;
    private DropCollector collector;
    private boolean finished;
    private boolean success;
    private String summary = "";
    private TaskWorkResult workResult;
    private int ticks;

    public BringHeldItemTask(
            HeldItemOrder.Sample sample, int requested, boolean confirmed, ObtainFactory obtainFactory) {
        if (sample == null) throw new IllegalArgumentException("a held item sample is required");
        this.sample = sample;
        this.requested = Math.max(1, Math.min(HeldItemOrder.MAX_STACK, requested));
        this.confirmed = confirmed;
        this.obtainFactory = obtainFactory == null ? ObtainFactory.unavailable() : obtainFactory;
    }

    /** Reads the live owner main hand; never invents a count the owner did not show. */
    public static HeldItemOrder.Result sampleLive(CompanionEntity companion, long nowMillis) {
        ServerPlayer owner = companion == null ? null : companion.owner().orElse(null);
        boolean online = owner != null && owner.level() == companion.level();
        boolean inRange = online && companion.distanceToSqr(owner) <= OWNER_RANGE * OWNER_RANGE;
        ItemStack stack = owner == null ? ItemStack.EMPTY : owner.getMainHandItem();
        String id = stack.isEmpty()
                ? ""
                : BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        int count = stack.isEmpty() ? 0 : stack.getCount();
        return HeldItemOrder.sample(id, count, online, inRange, nowMillis);
    }

    /** Real stock in carried, accessible loaded container and nearby ground priority, with container candidates. */
    public static StockPlan planStock(CompanionEntity companion, ServerLevel level, ItemMatcher matcher) {
        if (companion == null || matcher == null) return new StockPlan(new HeldItemOrder.Stock(0, 0, 0), List.of());
        int carried = InventoryOps.count(companion.inventory(), matcher)
                + countMatching(companion.getMainHandItem(), matcher)
                + countMatching(companion.getOffhandItem(), matcher);
        int containers = 0;
        List<BlockPos> targets = new ArrayList<>();
        if (level != null) {
            Set<Long> seen = new HashSet<>();
            int inspected = 0;
            for (BlockPos raw : ContainerAccess.all(level, companion.blockPosition(), STOCK_RADIUS)) {
                if (inspected >= MAX_STOCK_CONTAINERS) break;
                BlockState state = level.getBlockState(raw);
                if (!state.is(Blocks.CHEST) && !state.is(Blocks.BARREL) && !state.is(BlockTags.SHULKER_BOXES)) {
                    continue;
                }
                BlockPos pos = ContainerAccess.canonicalChest(level, raw);
                if (!seen.add(pos.asLong())) continue;
                if (!companion.hands().mayReadStorage(pos)) continue;
                Optional<net.minecraft.world.Container> container = ContainerAccess.at(level, pos);
                if (container.isEmpty()) continue;
                inspected++;
                int found = InventoryOps.count(container.get(), matcher);
                if (found > 0) {
                    containers += found;
                    targets.add(pos);
                }
            }
        }
        int ground = 0;
        if (level != null) {
            AABB box = companion.getBoundingBox().inflate(STOCK_RADIUS);
            for (ItemEntity drop : level.getEntitiesOfClass(
                    ItemEntity.class,
                    box,
                    entity -> !entity.isRemoved()
                            && entity.isAlive()
                            && matcher.test(entity.getItem())
                            && companion.canCollect(entity))) {
                ground += drop.getItem().getCount();
            }
        }
        return new StockPlan(new HeldItemOrder.Stock(carried, containers, ground), targets);
    }

    private static int countMatching(ItemStack stack, ItemMatcher matcher) {
        return !stack.isEmpty() && matcher.test(stack) ? stack.getCount() : 0;
    }

    public static String refusalText(HeldItemOrder.Refusal refusal) {
        return switch (refusal) {
            case EMPTY_HAND -> "the owner's main hand is empty";
            case OWNER_OFFLINE -> "the owner is offline";
            case OUT_OF_RANGE -> "the owner is out of range";
            case INVALID_COUNT -> "the requested count is invalid";
            case STALE_HAND -> "the owner's held item changed";
        };
    }

    public static HeldItemOrder.Sample seededSample(JsonObject args) {
        if (args == null || !args.has(ARG_ITEM) || !args.has(ARG_SHOWN) || !args.has(ARG_AT)) return null;
        try {
            String item = args.get(ARG_ITEM).getAsString();
            int shown = args.get(ARG_SHOWN).getAsInt();
            long at = args.get(ARG_AT).getAsLong();
            if (item.isBlank() || shown < 1 || shown > HeldItemOrder.MAX_STACK || at < 0L) return null;
            return new HeldItemOrder.Sample(item, shown, at);
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    @Override
    public boolean ownsDropCollection() {
        return true;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public void prepareQueuedArgs(JsonObject args) {
        if (args == null) return;
        args.addProperty(ARG_ITEM, sample.itemId());
        args.addProperty(ARG_SHOWN, sample.shownCount());
        args.addProperty(ARG_AT, sample.capturedAtMillis());
    }

    @Override
    public void start(TaskContext c) {
        ticks = 0;
        finished = false;
        success = false;
        phase = Phase.INIT;
        child = null;
        collector = null;
        summary = "";
        workResult = null;
        containerIndex = 0;
        takenFromContainers = 0;
        pickedFromGround = 0;
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (finished) return success ? TaskStatus.SUCCESS : TaskStatus.FAILED;
        ticks++;
        if (phase == Phase.INIT) {
            String refusal = liveRefusal(c);
            if (refusal != null) return fail(refusal);
            matcher = ItemMatcher.parse(sample.itemId()).orElse(null);
            if (matcher == null) return fail("unknown item: " + sample.itemId());
            Identifier id = Identifier.tryParse(sample.itemId());
            item = id == null || !BuiltInRegistries.ITEM.containsKey(id) ? null : BuiltInRegistries.ITEM.getValue(id);
            if (item == null) return fail("unknown item: " + sample.itemId());
            StockPlan stock = planStock(c.companion(), c.level(), matcher);
            HeldItemOrder.Result planned = HeldItemOrder.plan(sample, requested, stock.stock(), sample.itemId());
            Optional<HeldItemOrder.Refusal> refused = HeldItemOrder.refusal(planned);
            if (refused.isPresent()) return fail(refusalText(refused.get()));
            plan = ((HeldItemOrder.Result.Planned) planned).plan();
            if (plan.desiredCount() <= 0) return fail("the requested count is invalid");
            if (plan.needsConfirmation() && !confirmed) {
                return fail("needs owner confirmation to craft or obtain " + plan.shortfall() + " " + sample.itemId());
            }
            containerTargets = stock.containers();
            containerIndex = 0;
            phase = nextAfter(Phase.INIT);
        }
        String ownerFailure = ownerUnavailable(c);
        if (ownerFailure != null) return fail(ownerFailure);
        while (true) {
            switch (phase) {
                case CONTAINERS -> {
                    int need = plan.fromContainers() - takenFromContainers;
                    if (need <= 0) {
                        phase = nextAfter(phase);
                        continue;
                    }
                    if (child != null) {
                        TaskStatus status = child.tick(c);
                        if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
                        int after = carried(c);
                        takenFromContainers += Math.max(0, after - heldBeforeChild);
                        String childSummary = child.resultSummary();
                        terminateChild(c);
                        if (status == TaskStatus.FAILED && childSummary != null && !childSummary.isBlank()) {
                            summary = childSummary;
                        }
                        continue;
                    }
                    if (containerIndex >= containerTargets.size()) {
                        phase = nextAfter(phase);
                        continue;
                    }
                    BlockPos target = containerTargets.get(containerIndex++);
                    heldBeforeChild = carried(c);
                    child = new TakeItemsTask(matcher, need, target);
                    child.start(c);
                    continue;
                }
                case GROUND -> {
                    if (pickedFromGround >= plan.fromGround()) {
                        stopCollector(c);
                        phase = nextAfter(phase);
                        continue;
                    }
                    if (collector == null) {
                        collector = new DropCollector(c.companion().position(), STOCK_RADIUS, matcher);
                    }
                    DropCollector.State state = collector.tick(c);
                    pickedFromGround = collector.collected();
                    if (state == DropCollector.State.DONE || pickedFromGround >= plan.fromGround()) {
                        stopCollector(c);
                        phase = nextAfter(phase);
                    }
                    return TaskStatus.RUNNING;
                }
                case OBTAIN -> {
                    if (plan.shortfall() <= 0) {
                        phase = nextAfter(phase);
                        continue;
                    }
                    if (child == null) {
                        child = obtainFactory.create(sample.itemId(), plan.shortfall());
                        if (child == null)
                            return fail("could not prepare obtaining " + plan.shortfall() + " " + sample.itemId());
                        child.start(c);
                    }
                    TaskStatus status = child.tick(c);
                    if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
                    String text = child.resultSummary();
                    terminateChild(c);
                    if (status == TaskStatus.FAILED) {
                        return fail(text == null || text.isBlank() ? "could not obtain the shortfall" : text);
                    }
                    phase = nextAfter(phase);
                    continue;
                }
                case DELIVER -> {
                    return deliver(c);
                }
                default -> {
                    return TaskStatus.RUNNING;
                }
            }
        }
    }

    private int heldBeforeChild;

    private Phase nextAfter(Phase current) {
        return switch (current) {
            case INIT, CONTAINERS -> {
                if (current == Phase.INIT && plan.fromContainers() > 0) yield Phase.CONTAINERS;
                if (plan.fromGround() > 0 && pickedFromGround < plan.fromGround()) yield Phase.GROUND;
                if (plan.shortfall() > 0) yield Phase.OBTAIN;
                yield Phase.DELIVER;
            }
            case GROUND -> plan.shortfall() > 0 ? Phase.OBTAIN : Phase.DELIVER;
            case OBTAIN -> Phase.DELIVER;
            default -> Phase.DELIVER;
        };
    }

    private TaskStatus deliver(TaskContext c) {
        if (child == null) {
            int have = carried(c);
            if (have < plan.desiredCount()) {
                return fail("could only gather " + have + " of " + plan.desiredCount() + " " + sample.itemId());
            }
            child = new GiveItemsTask(matcher, plan.desiredCount(), 0, true);
            child.start(c);
        }
        TaskStatus status = child.tick(c);
        if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
        String childSummary = child.resultSummary();
        dismissChild(c);
        if (status == TaskStatus.FAILED) {
            return fail(
                    childSummary == null || childSummary.isBlank() ? "could not deliver to the owner" : childSummary);
        }
        int delivered = plan.desiredCount();
        summary = "brought " + delivered + " " + sample.itemId() + " like the owner's held stack: "
                + (childSummary == null ? "" : childSummary);
        workResult = new TaskWorkResult(
                List.of(new TaskWorkResult.Line(
                        sample.itemId(), delivered, delivered, TaskWorkResult.Evidence.HANDED_OVER)),
                "delivered",
                "",
                "continue with the next order step");
        finished = true;
        success = true;
        return TaskStatus.SUCCESS;
    }

    private String liveRefusal(TaskContext c) {
        CompanionEntity companion = c.companion();
        ServerPlayer owner = c.owner().orElse(null);
        boolean online = owner != null && owner.level() == c.level();
        if (!online) return refusalText(HeldItemOrder.Refusal.OWNER_OFFLINE);
        if (companion.distanceToSqr(owner) > OWNER_RANGE * OWNER_RANGE) {
            return refusalText(HeldItemOrder.Refusal.OUT_OF_RANGE);
        }
        ItemStack held = owner.getMainHandItem();
        if (held.isEmpty()) return refusalText(HeldItemOrder.Refusal.EMPTY_HAND);
        String liveId = BuiltInRegistries.ITEM.getKey(held.getItem()).toString();
        if (!liveId.equals(sample.itemId())) return refusalText(HeldItemOrder.Refusal.STALE_HAND);
        return null;
    }

    private String ownerUnavailable(TaskContext c) {
        ServerPlayer owner = c.owner().orElse(null);
        if (owner == null || owner.level() != c.level()) return refusalText(HeldItemOrder.Refusal.OWNER_OFFLINE);
        return null;
    }

    private int carried(TaskContext c) {
        return InventoryOps.count(c.companion().inventory(), matcher)
                + countMatching(c.companion().getMainHandItem(), matcher)
                + countMatching(c.companion().getOffhandItem(), matcher);
    }

    private TaskStatus fail(String reason) {
        summary = reason == null || reason.isBlank() ? "could not bring the held item" : reason;
        finished = true;
        success = false;
        return TaskStatus.FAILED;
    }

    private void terminateChild(TaskContext c) {
        if (child == null) return;
        Task active = child;
        child = null;
        try {
            active.stop(c);
        } catch (RuntimeException ignored) {
            // A child's stop must not hide its own report from this task.
        }
        try {
            active.onTerminal(c);
        } catch (RuntimeException ignored) {
            // The child is already finished; its terminal cleanup is best effort.
        }
    }

    private void dismissChild(TaskContext c) {
        terminateChild(c);
    }

    private void stopCollector(TaskContext c) {
        if (collector != null) {
            collector.stop(c);
            collector = null;
        }
    }

    @Override
    public void stop(TaskContext c) {
        if (child != null) {
            try {
                child.stop(c);
            } catch (RuntimeException ignored) {
                // Cancellation still has to release the body.
            }
            child = null;
        }
        stopCollector(c);
        if (c.companion() != null) c.companion().getNavigation().stop();
    }

    @Override
    public void onTerminal(TaskContext c) {
        if (child != null) {
            terminateChild(c);
        }
        stopCollector(c);
    }

    @Override
    public String describe() {
        return "bringing " + requested + " " + sample.itemId() + " like the item in the owner's hand";
    }

    @Override
    public String debugStatus() {
        return "phase=" + phase + ", containerTargets=" + containerTargets.size() + ", elapsed=" + ticks;
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public Optional<TaskWorkResult> workResult() {
        return workResult == null ? Optional.empty() : Optional.of(workResult);
    }
}
