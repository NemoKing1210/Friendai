package dev.friendai.features.mining.minecraft.task;

import dev.friendai.features.mining.minecraft.mining.TreeFinder;
import dev.friendai.features.mining.tree.TreeCandidateRanker;
import dev.friendai.features.mining.tree.TreeCell;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.perception.resource.FocusedLook;
import dev.friendai.task.ProgressWatch;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.block.BlockMatcher;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Waits for a recent or remembered tree, then hands the work to {@link FellTreeTask}. A tree that is merely
 * remembered must still be visible from where the companion stands; {@link TreeFinder#findObserved} validates it.
 */
public final class FellTreeSearchTask implements Task {
    /**
     * How long the companion looks around before saying there is no tree. A trunk ten blocks off is a narrow target
     * for one sweep's rays, so a companion summoned a moment ago needs several sweeps to see it; five seconds made
     * "chop some wood" fail beside a tree in plain view.
     */
    static final int TREE_SEARCH_WAIT_TICKS = 300;
    /** A loaded server may drain a sweep slowly; cap the grace so a stalled observer cannot hold the task forever. */
    private static final int TREE_SEARCH_MAX_WAIT_TICKS = 1_200;

    private static final int MAX_OBSERVATIONS = 1_024;
    private static final int NEARBY_LOOK_RADIUS = 12;
    /** Rebuilding the observation maps every tick spends the same 1024 entries for no new evidence. */
    private static final int SCAN_INTERVAL_TICKS = 5;

    private final BlockMatcher type;
    private final BlockPos origin;
    private final int radius;
    private final boolean collect;
    private final boolean treesOnly;
    private final BlockMatcher logs;
    private final int remaining;
    private final Set<BlockPos> excludedBases;
    private FellTreeTask delegate;
    private int waited;
    private long lastScan;
    private boolean lookedNearby;
    private String summary = "";
    private BlockPos selectedBase;

    public FellTreeSearchTask(BlockMatcher type, BlockPos origin, int radius, int ignoredLimit, boolean collect) {
        this(
                type,
                origin,
                radius,
                ignoredLimit,
                collect,
                type == null || type.label().startsWith("#"));
    }

    public FellTreeSearchTask(
            BlockMatcher type, BlockPos origin, int radius, int ignoredLimit, boolean collect, boolean treesOnly) {
        this(type, origin, radius, ignoredLimit, collect, treesOnly, 0, Set.of());
    }

    /** A positive remaining count enables cost and yield ranking for an obtain-logs request. */
    public FellTreeSearchTask(
            BlockMatcher type,
            BlockPos origin,
            int radius,
            int ignoredLimit,
            boolean collect,
            boolean treesOnly,
            int remaining,
            Set<BlockPos> excludedBases) {
        this.type = type;
        this.origin = origin.immutable();
        this.radius = Math.max(1, radius);
        this.collect = collect;
        this.logs = type != null ? type : BlockMatcher.parse("#minecraft:logs").orElseThrow();
        this.treesOnly = treesOnly;
        this.remaining = Math.max(0, remaining);
        this.excludedBases = excludedBases.stream()
                .map(BlockPos::immutable)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    @Override
    public String type() {
        return "fell_tree";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (delegate != null) {
            TaskStatus status = delegate.tick(c);
            summary = delegate.resultSummary();
            return status;
        }
        waited++;
        boolean pending = remaining <= 0
                && waited > TREE_SEARCH_WAIT_TICKS
                && c.observations().observer(c.companion()).queuedJobs() > 0;
        boolean timedOut = waited > TREE_SEARCH_WAIT_TICKS && (!pending || waited > TREE_SEARCH_MAX_WAIT_TICKS);
        long now = c.level().getGameTime();
        if (!timedOut && lastScan != 0 && now - lastScan < SCAN_INTERVAL_TICKS) {
            return TaskStatus.RUNNING;
        }
        lastScan = now;
        var resources = c.resources();
        int evidenceRadius = Math.min(128, c.companion().blockPosition().distManhattan(origin) + radius);
        Map<BlockPos, String> observed = new LinkedHashMap<>();
        resources
                .recentOrRememberedBlockIds(c.companion(), evidenceRadius, MAX_OBSERVATIONS)
                .forEach((pos, id) -> {
                    if (pos.distSqr(origin) > (double) radius * radius) return;
                    Identifier parsed = Identifier.tryParse(id);
                    if (parsed == null || !BuiltInRegistries.BLOCK.containsKey(parsed)) return;
                    BlockState block = BuiltInRegistries.BLOCK.getValue(parsed).defaultBlockState();
                    if (logs.test(block)) observed.put(pos, id);
                });
        BlockMatcher leaves = BlockMatcher.parse("#minecraft:leaves").orElseThrow();
        Set<BlockPos> observedLeaves =
                resources.recentOrRemembered(c.companion(), leaves, evidenceRadius, MAX_OBSERVATIONS).stream()
                        .filter(pos -> pos.distSqr(origin) <= (double) radius * radius)
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
        int searchLimit = remaining > 0 ? 64 : 16;
        List<TreeFinder.TreeInfo> observedTrees = TreeFinder.findObserved(
                        (ServerLevel) c.level(), origin, observed, observedLeaves, searchLimit, remaining <= 0)
                .stream()
                .filter(tree -> !treesOnly || tree.kind() != TreeFinder.Kind.LOG_STRUCTURE)
                .toList();
        int claimedSkipped = 0;
        List<TreeFinder.TreeInfo> found = observedTrees;
        if (!found.isEmpty() && c.companion().ownerUuid() != null) {
            java.util.Set<BlockPos> claimed = c.claimedBlockPositions(c.companion());
            if (!claimed.isEmpty()) {
                found = found.stream().filter(tree -> !claimed(tree, claimed)).toList();
                claimedSkipped = observedTrees.size() - found.size();
            }
        }
        if (found.isEmpty()) {
            if (timedOut) {
                if (claimedSkipped > 0) {
                    summary = "no free " + logs.label() + " tree within " + radius + " blocks; " + claimedSkipped
                            + (claimedSkipped == 1 ? " is" : " are") + " already being worked on by another companion";
                } else {
                    summary = (pending ? "observation incomplete; " : "") + "no " + logs.label()
                            + " tree observed or remembered within " + radius
                            + " blocks; use search_resource to search for it, or look_around for a visible exposure";
                }
                recordExhausted(c, observedTrees.size(), 0, 0, 0, 0);
                return TaskStatus.FAILED;
            }
            c.observations()
                    .observer(c.companion())
                    .scheduleSweep(c.level().getServer().overworld().getGameTime());
            summary = claimedSkipped > 0
                    ? "waiting for another companion to finish the " + logs.label() + " tree nearby"
                    : "looking for a " + logs.label() + " tree within " + radius + " blocks";
            return TaskStatus.RUNNING;
        }

        if (remaining > 0) {
            return chooseRankedTree(c, found, observed, observedLeaves, timedOut);
        }
        TreeFinder.TreeInfo chosen = found.get(0);
        selectedBase = chosen.base().immutable();
        delegate = new FellTreeTask(chosen, logs, 0, collect);
        delegate.start(c);
        summary = delegate.describe();
        return TaskStatus.RUNNING;
    }

    /** Whether a tree overlaps any position a sibling has claimed. */
    public static boolean claimed(TreeFinder.TreeInfo tree, java.util.Set<BlockPos> claimed) {
        if (tree == null || claimed == null || claimed.isEmpty()) return false;
        return claimed.contains(tree.base()) || tree.logs().stream().anyMatch(claimed::contains);
    }

    /** Ranks at most eight cheap observed groups, then expands and revalidates only the chosen group. */
    private TaskStatus chooseRankedTree(
            TaskContext c,
            List<TreeFinder.TreeInfo> found,
            Map<BlockPos, String> observed,
            Set<BlockPos> observedLeaves,
            boolean timedOut) {
        Map<TreeCell, TreeFinder.TreeInfo> byBase = new LinkedHashMap<>();
        int excludedTrees = 0;
        for (TreeFinder.TreeInfo tree : found) {
            if (excluded(tree.base())) {
                excludedTrees++;
                continue;
            }
            byBase.putIfAbsent(cell(tree.base()), tree);
        }
        List<TreeFinder.TreeInfo> candidates = byBase.values().stream().limit(8).toList();
        Map<TreeCell, TreeCandidateRanker.Candidate> facts = new LinkedHashMap<>();
        for (TreeFinder.TreeInfo tree : candidates) {
            TreeCandidateRanker.Candidate estimate = FellTreeTask.rankFacts(c, tree, logs, collect);
            facts.put(cell(tree.base()), estimate);
        }
        List<TreeCandidateRanker.Candidate> ranked = TreeCandidateRanker.rank(List.copyOf(facts.values()), remaining);
        for (TreeCandidateRanker.Candidate candidate : ranked) {
            TreeFinder.TreeInfo visible = byBase.get(candidate.base());
            if (visible == null) continue;
            RankedTree chosen = validateRankedTree(c, visible, observed, observedLeaves);
            if (chosen == null) continue;
            String selection = "ranked";
            if (chosen.facts().approachCost() > NEARBY_LOOK_RADIUS) {
                if (!lookedNearby) {
                    lookedNearby = true;
                    // Do not commit to a long walk on the strength of the first distant sighting alone.
                    FocusedLook.Result look = FocusedLook.lookFor(
                            c.level(), c.companion(), c.resources(), logs::test, Math.min(radius, NEARBY_LOOK_RADIUS));
                    if (look.seen() > 0) {
                        lastScan = 0;
                        summary = "checking nearby " + logs.label() + " trees";
                        return TaskStatus.RUNNING;
                    }
                }
                // Compare one close trunk after expansion. A partial seed may have appeared too short to supply
                // the requested logs, even though its connected tree is the best safe source.
                TreeFinder.TreeInfo nearby = candidates.stream()
                        .filter(tree -> tree != visible
                                && tree.base().distSqr(c.companion().blockPosition())
                                        <= NEARBY_LOOK_RADIUS * NEARBY_LOOK_RADIUS)
                        .findFirst()
                        .orElse(null);
                if (nearby != null) {
                    RankedTree checkedNearby = validateRankedTree(c, nearby, observed, observedLeaves);
                    if (checkedNearby != null
                            && TreeCandidateRanker.rank(List.of(chosen.facts(), checkedNearby.facts()), remaining)
                                            .getFirst()
                                    == checkedNearby.facts()) {
                        chosen = checkedNearby;
                        selection = "nearby_revalidated";
                    }
                }
                if ("ranked".equals(selection)) selection = "distant_after_nearby_check";
            } else if (lookedNearby) {
                selection = "nearby_after_focused_look";
            }
            selectedBase = chosen.tree().base().immutable();
            c.decision(
                    LogEvents.RESOURCE_DECISION,
                    "tree_selected",
                    Map.of(
                            "target", logs.label(),
                            "base", selectedBase.toShortString(),
                            "distance",
                                    Double.toString(Math.sqrt(
                                            selectedBase.distSqr(c.companion().blockPosition()))),
                            "selection", selection));
            delegate = new FellTreeTask(chosen.tree(), logs, 0, collect);
            delegate.start(c);
            summary = delegate.describe();
            return TaskStatus.RUNNING;
        }
        if (timedOut) {
            summary = "no eligible " + logs.label() + " tree within " + radius + " blocks after " + waited
                    + " ticks (" + found.size() + " observed, " + excludedTrees + " already tried, "
                    + (candidates.size() - ranked.size()) + " rejected during ranking, " + ranked.size()
                    + " rejected during validation)";
            recordExhausted(
                    c,
                    found.size(),
                    excludedTrees,
                    candidates.size() - ranked.size(),
                    ranked.size(),
                    byBase.size() - candidates.size());
            return TaskStatus.FAILED;
        }
        c.observations()
                .observer(c.companion())
                .scheduleSweep(c.level().getServer().overworld().getGameTime());
        summary = "looking for a safe " + logs.label() + " tree within " + radius + " blocks";
        return TaskStatus.RUNNING;
    }

    private record RankedTree(TreeFinder.TreeInfo tree, TreeCandidateRanker.Candidate facts) {}

    private RankedTree validateRankedTree(
            TaskContext c, TreeFinder.TreeInfo visible, Map<BlockPos, String> observed, Set<BlockPos> observedLeaves) {
        Map<BlockPos, String> seedIds = new LinkedHashMap<>();
        for (BlockPos pos : visible.logs()) {
            String id = observed.get(pos);
            if (id != null) seedIds.put(pos, id);
        }
        List<TreeFinder.TreeInfo> validated =
                TreeFinder.findObserved(c.level(), origin, seedIds, observedLeaves, 2, true);
        TreeFinder.TreeInfo chosen = validated.stream()
                .filter(tree -> !treesOnly || tree.kind() != TreeFinder.Kind.LOG_STRUCTURE)
                .filter(tree ->
                        tree.logs().stream().anyMatch(pos -> logs.test(c.level().getBlockState(pos))))
                .findFirst()
                .orElse(null);
        if (chosen == null || excluded(chosen.base())) return null;
        if (c.companion().ownerUuid() != null && claimed(chosen, c.claimedBlockPositions(c.companion()))) {
            return null;
        }
        TreeCandidateRanker.Candidate checked = FellTreeTask.rankFacts(c, chosen, logs, collect);
        return TreeCandidateRanker.rank(List.of(checked), remaining).isEmpty() ? null : new RankedTree(chosen, checked);
    }

    private void recordExhausted(
            TaskContext c, int observed, int excluded, int rankRejected, int validationRejected, int beyondRankLimit) {
        c.decision(
                LogEvents.RESOURCE_DECISION,
                "tree_search_exhausted",
                Map.of(
                        "target", logs.label(),
                        "waitTicks", Integer.toString(waited),
                        "observedTrees", Integer.toString(observed),
                        "excluded", Integer.toString(excluded),
                        "rankRejected", Integer.toString(rankRejected),
                        "validationRejected", Integer.toString(validationRejected),
                        "beyondRankLimit", Integer.toString(beyondRankLimit),
                        "detail", summary));
    }

    private boolean excluded(BlockPos base) {
        return excludedBases.stream().anyMatch(pos -> pos.getX() == base.getX() && pos.getZ() == base.getZ());
    }

    private static TreeCell cell(BlockPos pos) {
        return new TreeCell(pos.getX(), pos.getY(), pos.getZ());
    }

    /** Base selected for this attempt, including after the child task finishes. */
    public BlockPos selectedBase() {
        return selectedBase == null ? null : selectedBase.immutable();
    }

    @Override
    public void stop(TaskContext c) {
        if (delegate != null) {
            delegate.stop(c);
        } else {
            c.companion().getNavigation().stop();
        }
    }

    @Override
    public Task cleanupAfterCancel(TaskContext c) {
        return delegate == null ? null : delegate.cleanupAfterCancel(c);
    }

    @Override
    public String describe() {
        return delegate != null
                ? delegate.describe()
                : "looking for a " + logs.label() + " tree within " + radius + " blocks";
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public long progressStamp() {
        return delegate == null ? ProgressWatch.UNKNOWN : delegate.progressStamp();
    }

    @Override
    public List<BlockPos> workClaims() {
        return delegate == null ? List.of() : delegate.workClaims();
    }

    @Override
    public int waitingTicks() {
        return delegate == null ? -1 : delegate.waitingTicks();
    }

    @Override
    public int waitingLimitTicks() {
        return delegate == null ? 0 : delegate.waitingLimitTicks();
    }

    @Override
    public String debugStatus() {
        if (delegate != null) return delegate.debugStatus();
        return "searching radius=" + radius + " waited=" + waited + (summary.isEmpty() ? "" : " summary=" + summary);
    }

    @Override
    public String saveData() {
        return delegate == null ? null : delegate.saveData();
    }
}
