package dev.friendai.server.agent;

import com.google.gson.JsonObject;
import dev.friendai.FriendaiMod;
import dev.friendai.agent.autonomy.AutonomyFacts;
import dev.friendai.agent.autonomy.AutonomySettings;
import dev.friendai.agent.autonomy.Executor;
import dev.friendai.agent.autonomy.FreeTime;
import dev.friendai.agent.autonomy.FreeTimeLogEvents;
import dev.friendai.agent.autonomy.FreeTimeService;
import dev.friendai.agent.autonomy.Need;
import dev.friendai.agent.autonomy.NeedKind;
import dev.friendai.agent.autonomy.NeedsAssessor;
import dev.friendai.agent.autonomy.ReflexPlans;
import dev.friendai.agent.autonomy.ReflexStep;
import dev.friendai.agent.autonomy.ShiftPolicy;
import dev.friendai.agent.autonomy.ShiftStopWhen;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.construction.minecraft.build.BlueprintResolver;
import dev.friendai.features.construction.minecraft.build.BlueprintStore;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.Heightmap;

/** Queues the deterministic free-time templates: one named need, or the first agenda entry that has one. */
final class ReflexQueue {
    /** Reviews deterministic template steps with the same admission gate a planned proposal passes. */
    interface StepGate {
        FreeTimePlanGate.Outcome review(CompanionEntity companion, NeedKind need, List<ReflexStep> steps);
    }

    /** What the queue needs from the driver: the duplicate guard, the plan queue and the shift bookkeeping. */
    interface Host {
        Optional<String> refusalToStart(CompanionEntity companion, boolean ownerGoalActive, List<ReflexStep> steps);

        FreeTimeQueueResult queue(
                UUID owner,
                CompanionEntity companion,
                String goal,
                List<ReflexStep> steps,
                int minutes,
                Map<String, TaskToolDefinition> tools,
                Runnable recordStart);

        void factsInvalidated(UUID owner);
    }

    private final Host host;
    private final FreeTimeService service;
    private final CompanionSessions brains;
    private final Map<String, TaskToolDefinition> taskTools;
    private final StepGate stepGate;

    ReflexQueue(
            Host host,
            FreeTimeService service,
            CompanionSessions brains,
            Map<String, TaskToolDefinition> taskTools,
            StepGate stepGate) {
        this.host = host;
        this.service = service;
        this.brains = brains;
        this.taskTools = taskTools;
        this.stepGate = stepGate;
    }

    boolean template(
            UUID owner,
            CompanionEntity companion,
            Need need,
            Optional<List<ReflexStep>> steps,
            AutonomySettings s,
            long nowMillis,
            boolean ownerGoalActive) {
        if (need.kind() == NeedKind.SHELTER
                && steps.isPresent()
                && steps.get().getFirst().tool().equals("build_structure")) {
            steps = localShelter(companion, steps.get().getFirst());
        }
        if (steps.isEmpty()) {
            service.cooldown(
                    owner,
                    companion.companionId().orElse(null),
                    need.kind(),
                    nowMillis + s.failCooldownMin() * 60_000L);
            return false;
        }
        if (stepGate != null) {
            FreeTimePlanGate.Outcome gate = stepGate.review(companion, need.kind(), steps.get());
            if (!gate.allowed()) {
                FriendaiMod.LOGGER.debug("Free-time template refused for {}: {}", owner, gate.reason());
                service.cooldown(
                        owner,
                        companion.companionId().orElse(null),
                        need.kind(),
                        nowMillis + s.failCooldownMin() * 60_000L);
                return false;
            }
            steps = Optional.of(FreeTimePlanGate.stepsOf(gate.steps()));
        }
        if (host.refusalToStart(companion, ownerGoalActive, steps.get()).isPresent()) {
            return false; // the queue already has this work, or the owner's work comes first
        }
        boolean shelter = need.kind() == NeedKind.SHELTER || need.kind() == NeedKind.SURVIVE;
        int minutes = shelter ? FreeTimeDriver.SHELTER_MINUTES : s.shiftMinutes();
        long deadline = nowMillis + minutes * 60_000L;
        service.beginShift(
                owner,
                companion.companionId().orElseThrow(),
                need.text(),
                List.of(),
                "",
                need.kind(),
                true,
                nowMillis,
                deadline);
        // The start record is written before the enqueue: the plan's first task may begin on the same tick.
        brains.logFreeTime(FreeTimeLogEvents.start(
                owner,
                companion.getUUID(),
                brains.logSession(owner),
                0L,
                need.kind().name(),
                need.text()));
        FreeTimeQueueResult queued =
                host.queue(owner, companion, "free time: " + need.text(), steps.get(), minutes, taskTools, () -> {});
        if (!queued.isQueued()) {
            String detail = queued.refusal();
            String summary = detail.isBlank()
                    ? "the queue refused the free-time plan"
                    : "the queue refused the free-time plan: " + detail;
            // Only this companion's shift ends: a queue refusal for one body's reflex template must not stop a
            // sibling's free time or switch the owner's free time off entirely.
            service.stopShift(
                    owner, companion.companionId().orElse(null), summary, nowMillis, ShiftStopWhen.WORK_CONFLICTS);
            service.cooldown(
                    owner,
                    companion.companionId().orElse(null),
                    need.kind(),
                    nowMillis + s.failCooldownMin() * 60_000L);
            brains.logFreeTime(FreeTimeLogEvents.end(
                    owner,
                    companion.getUUID(),
                    brains.logSession(owner),
                    0L,
                    false,
                    ShiftStopWhen.WORK_CONFLICTS.name(),
                    summary,
                    detail.isBlank() ? "" : "QUEUE_REFUSED",
                    detail));
            return false;
        }
        host.factsInvalidated(owner);
        return true;
    }

    /** The template is five blocks wide with a south-facing doorway. New shelters go north of the companion. */
    private static Optional<List<ReflexStep>> localShelter(CompanionEntity companion, ReflexStep build) {
        ServerLevel level = (ServerLevel) companion.level();
        JsonObject buildArgs = build.args();
        // The reflex builds beside the companion, so the auto palette must see that spot: without the anchor a
        // generated shelter resolves to oak wherever it is built.
        var blueprint = BlueprintResolver.resolve(
                        buildArgs, level, companion.ownerUuid(), companion, companion.blockPosition())
                .blueprint();
        if (blueprint.isEmpty()) return Optional.empty();
        BlockPos origin = BlueprintStore.forLevel(level)
                .findResumable(
                        blueprint.get(),
                        companion.ownerUuid(),
                        level.dimension().identifier().toString(),
                        null)
                .map(BlueprintStore.InProgress::origin)
                .orElseGet(
                        () -> newShelterOrigin(companion, level, blueprint.get().height()));
        if (origin == null) return Optional.empty();
        buildArgs.addProperty("x", origin.getX());
        buildArgs.addProperty("y", origin.getY());
        buildArgs.addProperty("z", origin.getZ());
        JsonObject inside = new JsonObject();
        inside.addProperty("x", origin.getX() + 2.5);
        inside.addProperty("y", origin.getY() + 1);
        inside.addProperty("z", origin.getZ() + 2.5);
        return Optional.of(List.of(
                new ReflexStep(build.tool(), buildArgs),
                new ReflexStep("go_to", inside),
                new ReflexStep("stay", null)));
    }

    private static BlockPos newShelterOrigin(CompanionEntity companion, ServerLevel level, int height) {
        BlockPos center = companion.blockPosition().north(5);
        if (!level.hasChunkAt(center.offset(-2, 0, -2))
                || !level.hasChunkAt(center.offset(-2, 0, 2))
                || !level.hasChunkAt(center.offset(2, 0, -2))
                || !level.hasChunkAt(center.offset(2, 0, 2))) {
            return null;
        }
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, center.getX(), center.getZ());
        return y + height - 1 > level.getMaxY() ? null : new BlockPos(center.getX() - 2, y, center.getZ() - 2);
    }

    /**
     * Starts the first agenda entry that has a deterministic template, with reflexes first.
     */
    boolean firstTemplate(
            UUID owner,
            CompanionEntity companion,
            AutonomyFacts f,
            AutonomySettings s,
            long nowMillis,
            boolean ownerGoalActive) {
        FreeTime state =
                service.state(owner).forCompanion(companion.companionId().orElse(null));
        List<Need> needs = NeedsAssessor.assess(f, state, s);
        for (Need need : needs) {
            if (need.executor() != Executor.REFLEX) {
                continue;
            }
            Optional<List<ReflexStep>> steps = ReflexPlans.plan(need, f, s);
            if (steps.isPresent() && template(owner, companion, need, steps, s, nowMillis, ownerGoalActive)) {
                return true;
            }
        }
        for (NeedKind kind : ShiftPolicy.FALLBACK_ORDER) {
            for (Need need : needs) {
                if (need.kind() != kind) {
                    continue;
                }
                Optional<List<ReflexStep>> steps = ReflexPlans.fallback(need, f);
                if (steps.isPresent() && template(owner, companion, need, steps, s, nowMillis, ownerGoalActive)) {
                    return true;
                }
            }
        }
        return false;
    }
}
