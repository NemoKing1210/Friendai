package dev.friendai.features.mining.minecraft.task;

import dev.friendai.execution.TaskWorkResult;
import dev.friendai.features.mining.minecraft.mining.TreeFinder;
import dev.friendai.task.ProgressWatch;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.block.BlockMatcher;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

/**
 * Fells the exact tree a team assignment reserved, never another one.
 *
 * <p>An ordinary {@code fell_tree} call falls back to the nearest tree and, when it cannot see one, starts a search;
 * that is right for an owner's own order and wrong for a reserved target. This task is created only with the
 * footprint that was reserved before it was enqueued: at start and on every tick it checks that the reserved logs are
 * still a log cluster at the recorded base in the recorded dimension. If the target is gone or changed before the
 * first cut, the task fails with a typed refusal instead of looking for a replacement; once cutting has begun the
 * inner {@link FellTreeTask} continues from the logs it already knew.
 */
public final class AssignedFellTask implements Task {
    /** How many ticks the reserved tree must be inspected again for a plausible recheck. */
    static final int RECHECK_TICKS = 4;

    private final TreeFinder.TreeInfo tree;
    private final BlockMatcher matcher;
    private final String dimension;
    private final boolean collect;
    private FellTreeTask inner;
    private int ticksSinceCheck;
    private String summary = "";

    public AssignedFellTask(TreeFinder.TreeInfo tree, BlockMatcher matcher, String dimension, boolean collect) {
        this.tree = tree;
        this.matcher = matcher;
        this.dimension = dimension == null ? "" : dimension.strip();
        this.collect = collect;
    }

    @Override
    public String type() {
        return "fell_tree";
    }

    @Override
    public void start(TaskContext c) {
        String problem = verify(c);
        if (!problem.isEmpty()) {
            summary = problem;
            return;
        }
        inner = new FellTreeTask(tree, matcher, 0, collect);
        inner.start(c);
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (inner == null) {
            summary = verify(c);
            return TaskStatus.FAILED;
        }
        if (++ticksSinceCheck >= RECHECK_TICKS) {
            ticksSinceCheck = 0;
            // A reserved target that vanished mid-cut is evidence the world changed under the assignment; the inner
            // task still only cuts the logs it knew, so this check guards the summary rather than the choice.
            if (inner.cutCount() == 0) {
                String problem = verify(c);
                if (!problem.isEmpty()) {
                    summary = problem;
                    inner.stop(c);
                    return TaskStatus.FAILED;
                }
            }
        }
        TaskStatus status = inner.tick(c);
        summary = inner.resultSummary();
        return status;
    }

    /**
     * The reserved tree as the world now holds it: the base log still there, the dimension unchanged, and at least
     * one log still standing. A different tree where the base stood is refused rather than cut.
     */
    private String verify(TaskContext c) {
        if (!(c.level() instanceof ServerLevel level)) {
            return "the world is not a server level";
        }
        String current = level.dimension().identifier().toString();
        if (!dimension.isEmpty() && !dimension.equals(current)) {
            return "the reserved tree is in " + dimension + ", not " + current;
        }
        BlockPos base = tree.base();
        if (!level.hasChunkAt(base)) {
            return "the chunk with the reserved tree is not loaded";
        }
        if (!matcher.test(level.getBlockState(base))) {
            return "the reserved tree at " + coords(base) + " is no longer there";
        }
        boolean anyLog =
                tree.logs().stream().filter(level::hasChunkAt).anyMatch(pos -> matcher.test(level.getBlockState(pos)));
        if (!anyLog) {
            return "the reserved tree at " + coords(base) + " has no logs left";
        }
        return "";
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    /**
     * An ordinary felling re-finds the same trunk after a reload, which is why it checkpoints. A reserved target is
     * different: the checkpoint names the tree and the logs still to cut, and re-finding the trunk by the ordinary
     * path could pick a replacement when the reserved one is gone, so this task does not save one. Its job is
     * re-queued whole instead, which re-checks the reserved tree before any cut.
     */
    @Override
    public String saveData() {
        return null;
    }

    @Override
    public void stop(TaskContext c) {
        if (inner != null) inner.stop(c);
    }

    @Override
    public void onTerminal(TaskContext c) {
        if (inner != null) inner.onTerminal(c);
    }

    @Override
    public Task cleanupAfterCancel(TaskContext c) {
        return inner == null ? null : inner.cleanupAfterCancel(c);
    }

    @Override
    public String describe() {
        return inner != null ? inner.describe() : "felling the reserved tree at " + coords(tree.base());
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    /**
     * The measured receipt of the felling this task performed: a team assignment reports each worker's verified
     * quantity from the same evidence an ordinary felling does, so the order's aggregate is derived from work results
     * and never from a second accounting. Before the inner task exists there is nothing measured.
     */
    @Override
    public Optional<TaskWorkResult> workResult() {
        return inner == null ? Optional.empty() : inner.workResult();
    }

    @Override
    public long progressStamp() {
        return inner == null ? ProgressWatch.UNKNOWN : inner.progressStamp();
    }

    @Override
    public List<BlockPos> workClaims() {
        return inner != null ? inner.workClaims() : List.copyOf(tree.logs());
    }

    @Override
    public int waitingTicks() {
        return inner == null ? -1 : inner.waitingTicks();
    }

    @Override
    public int waitingLimitTicks() {
        return inner == null ? 0 : inner.waitingLimitTicks();
    }

    @Override
    public String debugStatus() {
        return (inner != null ? inner.debugStatus() : "awaiting-recheck") + " assigned=" + dimension + "/"
                + coords(tree.base());
    }

    @Override
    public List<dev.friendai.debug.WorkSet> debugWorkSets() {
        return inner == null ? List.of() : inner.debugWorkSets();
    }
}
