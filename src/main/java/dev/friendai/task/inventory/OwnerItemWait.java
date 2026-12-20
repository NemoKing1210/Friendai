package dev.friendai.task.inventory;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.inventory.OwnerItemRequest;
import dev.friendai.menu.CompanionInventoryMenu;
import dev.friendai.task.OwnerItemRequestPort;
import dev.friendai.task.TaskContext;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;

/**
 * One bounded wait for an owner-supplied item. It opens a transient request through the server port, asks the owner
 * through the ordinary speech/chat event path, collects only owner-thrown matching drops through the normal pickup
 * path and counts only items that really entered the companion's inventory. The owning player's inventory window is
 * also accepted as a real transfer. Other players, wrong items, duplicate/late drops and pre-existing drops cannot
 * satisfy the request; timeout, logout and cancellation clear it.
 */
public final class OwnerItemWait {
    public enum State {
        WAITING,
        SATISFIED,
        FAILED
    }

    /** How far around the companion an owner-thrown drop is noticed, in blocks. */
    public static final int DROP_RADIUS = 16;

    private final String itemId;
    private final int requested;
    private final int timeoutTicks;
    private final ItemMatcher matcher;
    private OwnerItemRequest.Request request;
    private final Set<UUID> ignoredDrops = new HashSet<>();
    private DropCollector collector;
    private Set<UUID> collectorDrops = Set.of();
    private int collectorCollected;
    private int lastCarried;
    private boolean opened;
    private boolean terminal;
    private int scanTicks;
    private State state = State.WAITING;
    private String summary = "";

    public OwnerItemWait(String itemId, int count, int timeoutTicks) {
        this.itemId = itemId == null ? "" : itemId.strip();
        this.requested = Math.max(1, Math.min(OwnerItemRequest.MAX_COUNT, count));
        this.timeoutTicks = Math.max(1, timeoutTicks);
        this.matcher = ItemMatcher.parse(this.itemId).orElse(null);
    }

    /** Resumes a request restored from a checkpoint instead of opening a second one. */
    public OwnerItemWait(String itemId, int count, int timeoutTicks, OwnerItemRequest.Request restored) {
        this(itemId, count, timeoutTicks);
        this.request = restored;
    }

    public OwnerItemWait open(TaskContext c, String askNotice) {
        if (opened || terminal) return this;
        opened = true;
        CompanionEntity companion = c.companion();
        if (matcher == null || companion.ownerUuid() == null) {
            return fail("I don't have a valid item or owner for this request");
        }
        ServerPlayer owner = c.owner().orElse(null);
        if (owner == null || owner.level() != c.level()) {
            return fail("the owner is not online here");
        }
        OwnerItemRequestPort port = c.ownerItemRequests();
        OwnerItemRequest.Request existing = request;
        if (existing != null) {
            if (!existing.itemId().equals(itemId)
                    || !existing.ownerId().equals(owner.getUUID().toString())) {
                return fail("another item request is already open for " + existing.itemId());
            }
            request = port.resume(companion, existing);
        } else {
            existing = port.current(companion);
            if (existing != null && existing.open()) {
                if (!existing.itemId().equals(itemId)
                        || !existing.ownerId().equals(owner.getUUID().toString())) {
                    return fail("another item request is already open for " + existing.itemId());
                }
                request = existing;
            } else {
                request = port.open(companion, itemId, requested, timeoutTicks);
            }
        }
        if (request == null || !request.open()) {
            return fail("could not open an owner item request");
        }
        for (ItemEntity drop : matchingOwnerDrops(c, owner.getUUID())) {
            ignoredDrops.add(drop.getUUID());
        }
        lastCarried = carried(companion);
        if (askNotice != null && !askNotice.isBlank()) {
            c.postWorldNotice(companion.ownerUuid(), askNotice);
        }
        return this;
    }

    public State tick(TaskContext c) {
        if (terminal) return state;
        if (!opened) open(c, "");
        if (terminal) return state;
        CompanionEntity companion = c.companion();
        ServerPlayer owner = c.owner().orElse(null);
        if (owner == null || owner.level() != c.level()) {
            c.ownerItemRequests().tick(companion, now(c), true);
            return failState("the owner is offline");
        }
        OwnerItemRequestPort port = c.ownerItemRequests();
        OwnerItemRequest.Request ticked = port.tick(companion, now(c), false);
        if (ticked == null) {
            return failState("the item request is no longer open");
        }
        request = ticked;
        if (!request.open()) {
            if (request.status() == OwnerItemRequest.Status.TIMED_OUT) {
                return failState("the owner did not hand over " + request.remaining() + " " + itemId + " in time");
            }
            return failState(
                    request.status() == OwnerItemRequest.Status.CANCELLED
                            ? "the item request was cancelled"
                            : "the item request ended");
        }
        if (!matcher.accepts(itemId)) {
            return failState("I don't know the item " + itemId);
        }

        int dropDelta = collectOwnerDrops(c, owner.getUUID(), scanTicks++ % 4 == 0);
        int carriedNow = carried(companion);
        int menuDelta = 0;
        boolean menuOpen = owner.containerMenu instanceof CompanionInventoryMenu menu && menu.companion() == companion;
        if (menuOpen) {
            menuDelta = Math.max(0, carriedNow - lastCarried - dropDelta);
        }
        lastCarried = carriedNow;
        int accepted = 0;
        if (dropDelta > 0) accepted += accept(c, port, owner.getUUID(), dropDelta);
        if (menuDelta > 0 && state == State.WAITING) accepted += accept(c, port, owner.getUUID(), menuDelta);
        if (accepted > 0 && request != null && request.received() > 0) {
            summary =
                    "received " + request.received() + " of " + request.requested() + " " + itemId + " from the owner";
        }
        if (state == State.WAITING && request != null && request.status() == OwnerItemRequest.Status.SATISFIED) {
            return succeedState();
        }
        if (state == State.WAITING && request != null && !request.open()) {
            return failState("the item request ended before the full count arrived");
        }
        return state;
    }

    private int collectOwnerDrops(TaskContext c, UUID owner, boolean rescan) {
        CompanionEntity companion = c.companion();
        if (rescan || collector == null) {
            Set<UUID> eligible = new HashSet<>();
            for (ItemEntity drop : matchingOwnerDrops(c, owner)) {
                if (!ignoredDrops.contains(drop.getUUID())) eligible.add(drop.getUUID());
            }
            if (!eligible.equals(collectorDrops)) {
                if (collector != null) {
                    collector.stop(c);
                    collector = null;
                }
                collectorCollected = 0;
                collectorDrops = Set.copyOf(eligible);
                if (!eligible.isEmpty()) {
                    collector = new DropCollector(companion.position(), DROP_RADIUS, matcher, eligible);
                }
            }
        }
        if (collector == null) return 0;
        DropCollector.State state = collector.tick(c);
        int collected = collector.collected();
        int delta = Math.max(0, collected - collectorCollected);
        collectorCollected = collected;
        if (state == DropCollector.State.DONE) {
            ignoredDrops.addAll(collectorDrops);
            collector = null;
            collectorDrops = Set.of();
            collectorCollected = 0;
        }
        return delta;
    }

    private List<ItemEntity> matchingOwnerDrops(TaskContext c, UUID owner) {
        return c.level()
                .getEntitiesOfClass(
                        ItemEntity.class,
                        new AABB(c.companion().position(), c.companion().position()).inflate(DROP_RADIUS),
                        item -> !item.isRemoved()
                                && item.isAlive()
                                && matcher.test(item.getItem())
                                && item.getOwner() instanceof ServerPlayer player
                                && owner.equals(player.getUUID())
                                && c.companion().canCollect(item));
    }

    private int accept(TaskContext c, OwnerItemRequestPort port, UUID owner, int count) {
        if (count <= 0 || request == null || !request.open()) return 0;
        OwnerItemRequest.Result result = port.accept(
                c.companion(),
                new OwnerItemRequest.Supply(
                        c.companion().getUUID().toString(),
                        c.companion().ownerUuid().toString(),
                        owner.toString(),
                        itemId,
                        count,
                        now(c)));
        if (result.request() != null) request = result.request();
        if (result.outcome().status() == OwnerItemRequest.Status.SATISFIED) {
            state = State.SATISFIED;
            terminal = true;
            summary = "received " + request.requested() + " " + itemId + " from the owner";
            stopCollector(c);
        } else if (result.request() == null || !result.request().open()) {
            fail("the item request ended: " + result.outcome().reason());
        }
        return Math.max(0, result.outcome().accepted());
    }

    private int carried(CompanionEntity companion) {
        if (matcher == null) return 0;
        int total = InventoryOps.count(companion.inventory(), matcher);
        if (matcher.test(companion.getMainHandItem()))
            total += companion.getMainHandItem().getCount();
        if (matcher.test(companion.getOffhandItem()))
            total += companion.getOffhandItem().getCount();
        return total;
    }

    private OwnerItemWait fail(String reason) {
        state = State.FAILED;
        terminal = true;
        summary = reason;
        return this;
    }

    private State failState(String reason) {
        fail(reason);
        return state;
    }

    private OwnerItemWait succeed() {
        state = State.SATISFIED;
        terminal = true;
        if (summary.isBlank() && request != null) {
            summary = "received " + request.requested() + " " + itemId + " from the owner";
        }
        return this;
    }

    private State succeedState() {
        succeed();
        return state;
    }

    private void stopCollector(TaskContext c) {
        if (collector != null) {
            collector.stop(c);
            collector = null;
        }
        collectorDrops = Set.of();
    }

    /** Cancels an open request on stop/terminal and stops any walking toward a drop. */
    public void cancel(TaskContext c) {
        stopCollector(c);
        if (!opened || terminal) return;
        terminal = true;
        state = State.FAILED;
        summary = "the item request was cancelled";
        if (request != null && request.open()) {
            c.ownerItemRequests().tick(c.companion(), now(c), true);
        }
    }

    public State state() {
        return state;
    }

    public boolean terminal() {
        return terminal;
    }

    public String summary() {
        return summary;
    }

    public int requested() {
        return request == null ? requested : request.requested();
    }

    public int received() {
        return request == null ? 0 : request.received();
    }

    public int remaining() {
        return request == null ? requested : request.remaining();
    }

    public long expiresAtTick() {
        return request == null ? 0L : request.expiresAtTick();
    }

    public OwnerItemRequest.Request request() {
        return request;
    }

    private static long now(TaskContext c) {
        return c.level() == null ? 0L : c.level().getGameTime();
    }
}
