package dev.friendai.features.inventory.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.features.inventory.OwnerItemRequest;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.OwnerItemWait;
import java.util.List;
import java.util.Optional;

/**
 * Opens one bounded request for an item the companion lacks, asks the owning player through the normal speech/chat
 * path, and waits for a real owner drop or inventory-window transfer. The task succeeds only when the requested count
 * actually entered the companion's inventory; guests, wrong items, late/pre-existing drops, timeout, owner logout and
 * stop leave the request cleared.
 */
public final class RequestOwnerItemTask implements Task {
    public static final String TYPE = "request_owner_item";
    public static final int DEFAULT_TIMEOUT_TICKS = 1_200;

    private final String itemId;
    private final int count;
    private final int timeoutTicks;
    private final int restoredRequested;
    private final int restoredReceived;
    private final long restoredExpiresAtTick;

    private OwnerItemWait wait;
    private int ticks;
    private String summary = "";
    private String reason = "timed_out";
    private boolean terminal;

    public RequestOwnerItemTask(String itemId, int count) {
        this(itemId, count, DEFAULT_TIMEOUT_TICKS);
    }

    public RequestOwnerItemTask(String itemId, int count, int timeoutTicks) {
        this.itemId = itemId == null ? "" : itemId.strip();
        this.count = Math.max(1, Math.min(OwnerItemRequest.MAX_COUNT, count));
        this.timeoutTicks = Math.max(1, timeoutTicks);
        this.restoredRequested = 0;
        this.restoredReceived = 0;
        this.restoredExpiresAtTick = 0L;
    }

    private RequestOwnerItemTask(String itemId, int timeoutTicks, int requested, int received, long expiresAtTick) {
        this.itemId = itemId;
        this.count = requested;
        this.timeoutTicks = timeoutTicks;
        this.restoredRequested = requested;
        this.restoredReceived = received;
        this.restoredExpiresAtTick = expiresAtTick;
    }

    static RequestOwnerItemTask resumed(
            String itemId, int timeoutTicks, int requested, int received, long expiresAtTick) {
        return new RequestOwnerItemTask(itemId, timeoutTicks, requested, received, expiresAtTick);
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
    public void start(TaskContext c) {
        ticks = 0;
        terminal = false;
        summary = "";
        reason = "timed_out";
        wait = null;
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (terminal) return summary.contains("received") ? TaskStatus.SUCCESS : TaskStatus.FAILED;
        ticks++;
        if (wait == null) {
            wait = createWait(c);
            if (wait == null) {
                return finish(false, "timed_out", "the owner is not available for " + itemId);
            }
            String notice = "I need " + count + " " + itemId
                    + " from you. Drop it near me and I will pick it up, or hand it over in my inventory window.";
            wait.open(c, notice);
        }
        OwnerItemWait.State state = wait.tick(c);
        if (state == OwnerItemWait.State.WAITING) return TaskStatus.RUNNING;
        if (state == OwnerItemWait.State.SATISFIED) {
            reason = "received";
            return finish(true, reason, wait.summary());
        }
        reason = failureReason(wait.summary());
        return finish(false, reason, wait.summary());
    }

    private OwnerItemWait createWait(TaskContext c) {
        if (restoredRequested > 0) {
            CompanionEntity companion = c.companion();
            if (companion.ownerUuid() == null) return null;
            OwnerItemRequest.Request request = new OwnerItemRequest.Request(
                    "resumed",
                    companion.getUUID().toString(),
                    companion.ownerUuid().toString(),
                    itemId,
                    restoredRequested,
                    restoredReceived,
                    restoredExpiresAtTick,
                    OwnerItemRequest.Status.OPEN);
            return new OwnerItemWait(itemId, count, timeoutTicks, request);
        }
        return new OwnerItemWait(itemId, count, timeoutTicks);
    }

    private static String failureReason(String summary) {
        if (summary == null) return "timed_out";
        if (summary.contains("offline")) return "owner_unavailable";
        if (summary.contains("cancelled")) return "cancelled";
        if (summary.contains("in time")) return "timed_out";
        if (summary.contains("another item request")) return "request_busy";
        if (summary.contains("valid item")) return "invalid_item";
        if (summary.contains("no longer open")) return "late_or_closed";
        return "handover_failed";
    }

    private TaskStatus finish(boolean success, String reasonCode, String text) {
        terminal = true;
        reason = reasonCode;
        summary = text == null || text.isBlank() ? (success ? "received the item from the owner" : reasonCode) : text;
        return success ? TaskStatus.SUCCESS : TaskStatus.FAILED;
    }

    @Override
    public void stop(TaskContext c) {
        if (wait != null) {
            wait.cancel(c);
        }
    }

    @Override
    public void onTerminal(TaskContext c) {
        if (wait != null && !wait.terminal()) {
            wait.cancel(c);
            wait = null;
        }
    }

    @Override
    public String saveData() {
        if (wait == null || wait.terminal()) return null;
        OwnerItemRequest.Request request = wait.request();
        if (request == null || !request.open()) return null;
        return RequestOwnerItemCheckpoints.encode(
                itemId, request.requested(), request.received(), request.expiresAtTick());
    }

    @Override
    public int waitingTicks() {
        return wait == null || wait.terminal() ? -1 : ticks;
    }

    @Override
    public int waitingLimitTicks() {
        return wait == null || wait.terminal() ? 0 : timeoutTicks;
    }

    @Override
    public String describe() {
        return "waiting for the owner to hand over " + count + " " + itemId;
    }

    @Override
    public String debugStatus() {
        return "request "
                + itemId
                + " "
                + (wait == null ? "opening" : wait.received() + "/" + wait.requested())
                + " elapsed="
                + ticks;
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public Optional<TaskWorkResult> workResult() {
        if (wait == null) return Optional.empty();
        int verified = wait.received();
        String id = itemId.isBlank() ? "minecraft:air" : itemId;
        List<TaskWorkResult.Line> lines = List.of(new TaskWorkResult.Line(
                id, Math.max(1, wait.requested()), verified, TaskWorkResult.Evidence.PICKED_UP));
        String blocker = reason.equals("received") ? "" : summary;
        String next = reason.equals("received")
                ? "continue with the next order step"
                : "ask the owner for the missing item or obtain it another way";
        return Optional.of(new TaskWorkResult(lines, reason, blocker, next));
    }
}
