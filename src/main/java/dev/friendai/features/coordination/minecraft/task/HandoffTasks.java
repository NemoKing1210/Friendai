package dev.friendai.features.coordination.minecraft.task;

import dev.friendai.agent.coordination.HandoffRequest;
import dev.friendai.agent.coordination.HandoffRun;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.coordination.minecraft.tool.HandoffValidation;
import dev.friendai.server.creative.CreativeModeService;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.UUID;

/** Admits two physical tasks for an authorized handoff, without changing either bag. */
public final class HandoffTasks {
    private HandoffTasks() {}

    /** One owner already authorized the requested stock and recipient through the crew tool. */
    public static ToolResult share(CompanionEntity source, CompanionEntity target, String item, int count) {
        UUID owner = source.ownerUuid();
        if (target == null
                || source == target
                || owner == null
                || !owner.equals(target.ownerUuid())
                || !source.isAlive()
                || source.isRemoved()
                || !target.isAlive()
                || target.isRemoved()) {
            return ToolResult.error("the giver and recipient must be two live companions of the same owner");
        }
        if (source.level() != target.level()) {
            return ToolResult.error("the companions are in different dimensions");
        }
        var server = source.level().getServer();
        if (server == null || server.getPlayerList().getPlayer(owner) == null) {
            return ToolResult.error("the owner must be online to authorize sharing");
        }
        if (!canShareNow(source) || !canShareNow(target)) {
            return ToolResult.error("both companions must be free to share without interrupting their current work");
        }
        if (!CreativeModeService.mayStartWorldChangingTask(source, owner)
                || !CreativeModeService.mayStartWorldChangingTask(target, owner)) {
            return ToolResult.error("only the online operator owner can share items with a creative companion");
        }
        if (count < 1 || count > HandoffRequest.MAX_COUNT) {
            return ToolResult.error("count must be 1.." + HandoffRequest.MAX_COUNT);
        }
        ItemMatcher matcher = item == null || item.length() > HandoffRequest.MAX_TEXT
                ? null
                : ItemMatcher.parse(item)
                        .filter(found -> !found.label().startsWith("#"))
                        .orElse(null);
        if (matcher == null) return ToolResult.error("name one exact item, not an item tag");
        int held = InventoryOps.count(source.inventory(), matcher);
        if (held < count) {
            return ToolResult.error("the giving companion is carrying only " + held + " " + matcher.label());
        }
        if (!HandoffValidation.hasRoom(target.inventory(), source.inventory(), matcher, count)) {
            return ToolResult.error("the receiving companion has no room for that quantity");
        }

        start(
                source,
                target,
                HandoffRun.forTeammates(owner, matcher.label(), count, source.getUUID(), target.getUUID()));
        return ToolResult.ok("walking over to share " + count + " " + matcher.label() + " with "
                + target.getName().getString() + "; pickup has not happened yet");
    }

    /** Shared dispatch after either two-owner acceptance or same-owner instruction has been validated. */
    public static void start(CompanionEntity source, CompanionEntity target, HandoffRun run) {
        source.executionCoordinator()
                .start(
                        new HandoffThrowTask(run, target),
                        "handoff_throw",
                        new Caller(run.fromOwner(), "", AccessLevel.OWNER),
                        true,
                        ExecutionCoordinator.ORIGIN_COMMAND);
        target.executionCoordinator()
                .start(
                        new HandoffReceiveTask(run),
                        "handoff_receive",
                        null,
                        false,
                        ExecutionCoordinator.ORIGIN_COMMAND);
    }

    private static boolean canShareNow(CompanionEntity body) {
        ExecutionCoordinator runner = body.executionCoordinator();
        return !runner.paused()
                && !runner.suspended()
                && !runner.stoppedByOrder()
                && runner.holdReason().isEmpty()
                && !runner.readyWorkAhead()
                && runner.queue().plans().stream()
                        .noneMatch(plan ->
                                runner.queue().planStatus(plan.id()) == dev.friendai.execution.queue.PlanStatus.ACTIVE);
    }
}
