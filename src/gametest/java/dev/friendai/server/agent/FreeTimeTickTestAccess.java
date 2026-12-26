package dev.friendai.server.agent;

import dev.friendai.agent.autonomy.AutonomySettings;
import dev.friendai.agent.autonomy.Executor;
import dev.friendai.agent.autonomy.Need;
import dev.friendai.agent.autonomy.NeedKind;
import dev.friendai.agent.autonomy.ReflexStep;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.ToolResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Drives the existing server decision tick with a deterministic clock in GameTests. */
public final class FreeTimeTickTestAccess {
    private FreeTimeTickTestAccess() {}

    public static void tick(FreeTimeDriver driver, CompanionEntity companion, long now) {
        driver.tick(companion.ownerUuid(), companion, false, false, now);
    }

    /** Runs the lookahead check with the same deterministic wall clock the free-time tick uses. */
    public static void lookahead(FreeTimeDriver driver, long now) {
        if (driver.lookahead() != null) driver.lookahead().tick(now);
    }

    public static ToolResult choose(FreeTimeDriver driver, CompanionEntity companion, long now) {
        return driver.chooseAt(companion, "test late choice", List.of(), "", 5, "EXPLORE", now);
    }

    /** Whether a planner request for this owner's shift is still waiting for its provider. */
    public static boolean planningInFlight(FreeTimeDriver driver, UUID owner) {
        return driver.planningInFlight(owner);
    }

    /** Runs the free-time plan gate on a deterministic template and returns the refusal code or an empty string. */
    public static String reviewTemplate(
            dev.friendai.infrastructure.config.ServerConfig config,
            CompanionEntity companion,
            NeedKind need,
            List<ReflexStep> steps) {
        FreeTimePlanGate.Outcome outcome = FreeTimePlanGate.reviewSteps(config, companion, need, steps);
        return outcome.allowed() ? "" : outcome.code();
    }

    /** The steps a reviewed template would queue: the original steps with any kit preparation prepended. */
    public static List<ReflexStep> reviewedSteps(
            dev.friendai.infrastructure.config.ServerConfig config,
            CompanionEntity companion,
            NeedKind need,
            List<ReflexStep> steps) {
        FreeTimePlanGate.Outcome outcome = FreeTimePlanGate.reviewSteps(config, companion, need, steps);
        return outcome.allowed() ? FreeTimePlanGate.stepsOf(outcome.steps()) : List.of();
    }

    /** The bounded maintenance facts the server builder reads for this companion's current base. */
    public static dev.friendai.agent.autonomy.MaintenanceFacts maintenanceFacts(CompanionEntity companion) {
        if (companion.level() == null || companion.ownerUuid() == null) {
            return dev.friendai.agent.autonomy.MaintenanceFacts.NONE;
        }
        var context = new dev.friendai.task.TaskContext(
                companion, (net.minecraft.server.level.ServerLevel) companion.level());
        return new AutonomyFactsBuilder()
                .build(companion, companion.ownerUuid(), System.currentTimeMillis(), context.placeService())
                .maintenance();
    }

    /** Two siblings observed by one shared builder in the same tick, so the maintenance site cache is exercised. */
    public static dev.friendai.agent.autonomy.MaintenanceFacts[] maintenanceFactsTogether(
            CompanionEntity first, CompanionEntity second) {
        if (first.level() == null || first.ownerUuid() == null || second.level() == null) {
            return new dev.friendai.agent.autonomy.MaintenanceFacts[] {
                dev.friendai.agent.autonomy.MaintenanceFacts.NONE, dev.friendai.agent.autonomy.MaintenanceFacts.NONE
            };
        }
        var builder = new AutonomyFactsBuilder();
        long now = System.currentTimeMillis();
        var firstContext =
                new dev.friendai.task.TaskContext(first, (net.minecraft.server.level.ServerLevel) first.level());
        var secondContext =
                new dev.friendai.task.TaskContext(second, (net.minecraft.server.level.ServerLevel) second.level());
        return new dev.friendai.agent.autonomy.MaintenanceFacts[] {
            builder.build(first, first.ownerUuid(), now, firstContext.placeService())
                    .maintenance(),
            builder.build(second, second.ownerUuid(), now, secondContext.placeService())
                    .maintenance()
        };
    }

    /** Queues one deterministic template directly, as a reflex or spent-budget fallback decision would. */
    public static boolean queueTemplate(
            FreeTimeDriver driver, CompanionEntity companion, List<ReflexStep> steps, long now) {
        return driver.queueTemplate(
                companion.ownerUuid(),
                companion,
                new Need(NeedKind.STORAGE, 50, Executor.DIRECTOR, "test template"),
                Optional.of(steps),
                AutonomySettings.DEFAULTS,
                now,
                false);
    }
}
