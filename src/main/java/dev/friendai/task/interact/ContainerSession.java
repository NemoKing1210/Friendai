package dev.friendai.task.interact;

import dev.friendai.debug.DebugAction;
import dev.friendai.debug.DebugTarget;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.task.autonomy.ProtectionText;
import dev.friendai.world.movement.Approach;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;

/** Shared walk, protection, open and close lifecycle for one storage-container action. */
public final class ContainerSession {
    /** Why a session stopped, so a caller can try another candidate or report the right refusal. */
    public enum FailureKind {
        NONE,
        NO_TARGET,
        MISSING,
        UNLOADED,
        UNREACHABLE,
        PROTECTED,
        LOCKED,
        OUTSIDE_PLACES
    }

    @FunctionalInterface
    public interface TargetFinder {
        Optional<BlockPos> find(TaskContext context);
    }

    @FunctionalInterface
    public interface Work {
        TaskStatus run(TaskContext context, BlockPos position, Container container);
    }

    private final BlockPos requestedTarget;
    private final java.util.UUID requestedEntity;
    private final boolean requestedEnderChest;
    private final TargetFinder targetFinder;
    private final boolean onlyInsidePlacesInFreeTime;
    private final Supplier<String> noTargetSummary;
    private final Function<BlockPos, String> missingTargetSummary;

    private BlockPos position;
    private Approach approach;
    private Container container;
    private CompanionHands.Storage storage;
    private boolean arrived;
    private String failureSummary = "";
    private FailureKind failureKind = FailureKind.NONE;

    public ContainerSession(
            BlockPos requestedTarget,
            TargetFinder targetFinder,
            boolean onlyInsidePlacesInFreeTime,
            Supplier<String> noTargetSummary,
            Function<BlockPos, String> missingTargetSummary) {
        this(
                requestedTarget,
                null,
                false,
                targetFinder,
                onlyInsidePlacesInFreeTime,
                noTargetSummary,
                missingTargetSummary);
    }

    /** A mobile storage endpoint: one entity UUID, or the owner's ender chest when {@code enderChest} is true. */
    public ContainerSession(
            java.util.UUID requestedEntity,
            boolean enderChest,
            TargetFinder targetFinder,
            boolean onlyInsidePlacesInFreeTime,
            Supplier<String> noTargetSummary,
            Function<BlockPos, String> missingTargetSummary) {
        this(
                null,
                requestedEntity,
                enderChest,
                targetFinder,
                onlyInsidePlacesInFreeTime,
                noTargetSummary,
                missingTargetSummary);
    }

    private ContainerSession(
            BlockPos requestedTarget,
            java.util.UUID requestedEntity,
            boolean requestedEnderChest,
            TargetFinder targetFinder,
            boolean onlyInsidePlacesInFreeTime,
            Supplier<String> noTargetSummary,
            Function<BlockPos, String> missingTargetSummary) {
        this.requestedTarget = requestedTarget;
        this.requestedEntity = requestedEntity;
        this.requestedEnderChest = requestedEnderChest;
        this.targetFinder = targetFinder;
        this.onlyInsidePlacesInFreeTime = onlyInsidePlacesInFreeTime;
        this.noTargetSummary = noTargetSummary;
        this.missingTargetSummary = missingTargetSummary;
    }

    private boolean mobile() {
        return requestedEntity != null || requestedEnderChest;
    }

    private Optional<Container> mobileContainer(TaskContext context) {
        if (requestedEntity != null) return ContainerAccess.entityAt(context.level(), requestedEntity);
        if (requestedEnderChest) return ContainerAccess.enderChest(context.level(), context.companion());
        return Optional.empty();
    }

    private BlockPos mobilePosition(TaskContext context) {
        if (requestedEntity != null) {
            var entity = context.level().getEntity(requestedEntity);
            return entity == null ? null : entity.blockPosition();
        }
        if (requestedEnderChest) {
            return context.companion()
                    .owner()
                    .map(owner -> owner.blockPosition())
                    .orElse(null);
        }
        return null;
    }

    public TaskStatus tick(TaskContext context, Work work) {
        if (!failureSummary.isEmpty()) return TaskStatus.FAILED;
        if (approach == null) {
            if (mobile()) {
                position = mobilePosition(context);
                if (position == null || mobileContainer(context).isEmpty()) {
                    failureKind = FailureKind.MISSING;
                    failureSummary = missingTargetSummary.apply(position == null ? BlockPos.ZERO : position);
                    return TaskStatus.FAILED;
                }
            } else if (requestedTarget != null) {
                position = requestedTarget;
                if (ContainerAccess.at(context.level(), position).isEmpty()) {
                    failureKind = absentKind(context, position);
                    failureSummary = missingTargetSummary.apply(position);
                    return TaskStatus.FAILED;
                }
            } else {
                Optional<BlockPos> found = targetFinder == null ? Optional.empty() : targetFinder.find(context);
                if (found.isEmpty()) {
                    failureKind = FailureKind.NO_TARGET;
                    failureSummary = noTargetSummary.get();
                    return TaskStatus.FAILED;
                }
                position = found.get();
            }
            if (onlyInsidePlacesInFreeTime
                    && context.autonomous()
                    && PlaceGuard.enabled(context)
                    && !PlaceGuard.insideAnyPlace(context, position)) {
                failureKind = FailureKind.OUTSIDE_PLACES;
                failureSummary = "container is outside known places";
                return TaskStatus.FAILED;
            }
            approach = new Approach(position);
        }

        if (mobile()) {
            BlockPos moved = mobilePosition(context);
            if (moved == null || mobileContainer(context).isEmpty()) {
                failureKind = FailureKind.MISSING;
                failureSummary = missingTargetSummary.apply(position == null ? BlockPos.ZERO : position);
                return TaskStatus.FAILED;
            }
            if (!moved.equals(position)) {
                position = moved;
                approach = new Approach(position);
                arrived = false;
            }
        }

        if (!arrived) {
            switch (approach.tick(context)) {
                case UNREACHABLE -> {
                    failureKind = FailureKind.UNREACHABLE;
                    failureSummary = "can't reach " + coords(position);
                    return TaskStatus.FAILED;
                }
                case MOVING -> {
                    return TaskStatus.RUNNING;
                }
                case IN_REACH -> arrived = true;
            }
        }

        Optional<Container> at = mobile() ? mobileContainer(context) : ContainerAccess.at(context.level(), position);
        if (at.isEmpty()) {
            failureKind = mobile() ? FailureKind.MISSING : absentKind(context, position);
            failureSummary = missingTargetSummary.apply(position);
            return TaskStatus.FAILED;
        }
        container = at.get();
        if (mobile()) {
            if (requestedEnderChest) {
                var owner = context.companion().owner().orElse(null);
                if (owner == null || owner.level() != context.level()) {
                    failureKind = FailureKind.MISSING;
                    failureSummary = missingTargetSummary.apply(position);
                    return TaskStatus.FAILED;
                }
            } else {
                var entity = context.level().getEntity(requestedEntity);
                if (entity == null || !context.companion().hands().canUseContainer(entity)) {
                    failureKind = FailureKind.LOCKED;
                    failureSummary = coords(position) + " is locked or blocked";
                    return TaskStatus.FAILED;
                }
            }
        } else {
            if (!context.companion().hands().canInteract(position)) {
                failureKind = FailureKind.PROTECTED;
                failureSummary = coords(position) + " is " + ProtectionText.describe(context, position);
                return TaskStatus.FAILED;
            }
            if (storage == null) {
                storage = context.companion().hands().openStorage(position);
                if (storage == null) {
                    failureKind = FailureKind.LOCKED;
                    failureSummary = coords(position) + " is locked or blocked";
                    return TaskStatus.FAILED;
                }
            }
        }
        boolean keepOpen = false;
        try {
            TaskStatus status = work.run(context, position, container);
            if (!mobile()) ContainerAccess.recordContents(context, position, container);
            keepOpen = status == TaskStatus.RUNNING;
            return status;
        } finally {
            if (!keepOpen) close(context);
        }
    }

    public void stop(TaskContext context) {
        if (approach != null) approach.stop(context);
        close(context);
    }

    public BlockPos destination() {
        return position != null ? position : requestedTarget;
    }

    public BlockPos position() {
        return position;
    }

    public Container container() {
        return container;
    }

    public String failureSummary() {
        return failureSummary;
    }

    public FailureKind failureKind() {
        return failureKind;
    }

    /** A container whose chunk is not loaded is absent for now, not gone; the two read differently to a caller. */
    private static FailureKind absentKind(TaskContext context, BlockPos pos) {
        return context.level().hasChunkAt(pos) ? FailureKind.MISSING : FailureKind.UNLOADED;
    }

    public List<DebugTarget> debugTargets() {
        BlockPos destination = destination();
        return destination == null
                ? List.of()
                : List.of(new DebugTarget(
                        destination.getX(), destination.getY(), destination.getZ(), DebugAction.USE, "container"));
    }

    private void close(TaskContext context) {
        if (storage != null) {
            storage.close();
            storage = null;
        }
    }

    private static String coords(BlockPos position) {
        return position.getX() + " " + position.getY() + " " + position.getZ();
    }
}
