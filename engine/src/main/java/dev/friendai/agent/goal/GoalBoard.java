package dev.friendai.agent.goal;

import dev.friendai.execution.queue.GuardFacts;
import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * The companion's persistent intentions: at most one primary goal and a few background ones. Pure; the
 * {@link GoalRepository} persists the encoded form ({@link GoalSave}) in an independent goal record. A finished goal
 * leaves the active list but stays readable for a while, because a dependent plan may ask whether it was met.
 */
public final class GoalBoard {
    public static final int MAX_TEXT = 200;
    public static final int MAX_CRITERIA = 6;
    public static final int MAX_CRITERION_TEXT = 160;
    public static final int MAX_ORDER = 400;
    public static final int MAX_LESSONS = 5;
    public static final int MAX_LESSON_TEXT = 160;
    /** How many finished goals stay readable as evidence for dependents. */
    public static final int MAX_FINISHED = 8;
    /** Bound on durable irreversible-event records kept beside the active goals. */
    public static final int MAX_COMMITTED = 32;

    public record Finished(Goal goal, String reason) {}

    private int maxBackground;
    private int maxReplans;
    private final List<Goal> goals = new ArrayList<>();
    private final List<Goal> finished = new ArrayList<>();
    /** Finished goals a live queue guard names right now; see {@link #remember}. */
    private final java.util.Set<Long> retainedGoalIds = new java.util.HashSet<>();
    /** Typed irreversible outcomes recorded for active goals, each carrying its own dimension and place. */
    private final java.util.Map<Long, List<dev.friendai.execution.queue.CommittedEvent>> committed =
            new java.util.LinkedHashMap<>();

    private long nextId = 1;

    public GoalBoard(int maxBackground, int maxReplans) {
        this.maxBackground = maxBackground;
        this.maxReplans = maxReplans;
    }

    /** Applies a live config change; an already-loaded board does not keep the limits it was restored with. */
    public void applyLimits(int maxBackground, int maxReplans) {
        this.maxBackground = Math.max(0, maxBackground);
        this.maxReplans = Math.max(0, maxReplans);
    }

    /** Rebuilds a board from saved parts; used by {@link GoalSave}. */
    static GoalBoard restore(int maxBackground, int maxReplans, long nextId, List<Goal> saved) {
        return restore(maxBackground, maxReplans, nextId, saved, java.util.Map.of());
    }

    static GoalBoard restore(
            int maxBackground,
            int maxReplans,
            long nextId,
            List<Goal> saved,
            java.util.Map<Long, List<dev.friendai.execution.queue.CommittedEvent>> committed) {
        return restore(maxBackground, maxReplans, nextId, saved, committed, java.util.Set.of());
    }

    static GoalBoard restore(
            int maxBackground,
            int maxReplans,
            long nextId,
            List<Goal> saved,
            java.util.Map<Long, List<dev.friendai.execution.queue.CommittedEvent>> committed,
            java.util.Collection<Long> retainedIds) {
        GoalBoard board = new GoalBoard(maxBackground, maxReplans);
        if (retainedIds != null) {
            for (Long id : retainedIds) {
                if (id != null) board.retainedGoalIds.add(id);
            }
        }
        for (Goal goal : saved) {
            if (goal.status().terminal()) board.remember(goal);
            else board.goals.add(goal);
            board.nextId = Math.max(board.nextId, goal.id() + 1);
        }
        if (committed != null) {
            for (var entry : committed.entrySet()) {
                if (entry.getKey() != null
                        && entry.getValue() != null
                        && !entry.getValue().isEmpty()) {
                    board.committed.put(entry.getKey(), new ArrayList<>(entry.getValue()));
                }
            }
        }
        board.pruneCommitted();
        board.nextId = Math.max(board.nextId, nextId);
        return board;
    }

    /** The durable irreversible events currently attached to active goals, for persistence. */
    public java.util.Map<Long, List<dev.friendai.execution.queue.CommittedEvent>> committedEvents() {
        pruneCommitted();
        java.util.Map<Long, List<dev.friendai.execution.queue.CommittedEvent>> copy = new java.util.LinkedHashMap<>();
        committed.forEach((goal, events) -> copy.put(goal, List.copyOf(events)));
        return java.util.Map.copyOf(copy);
    }

    /** Records one irreversible event for an active goal; the record expires when that goal or stage settles. */
    public boolean recordCommitted(long goalId, dev.friendai.execution.queue.CommittedEvent event) {
        if (event == null) return false;
        Optional<Goal> goal = find(goalId);
        if (goal.isEmpty() || goal.get().status() != GoalStatus.ACTIVE) return false;
        pruneCommitted();
        List<dev.friendai.execution.queue.CommittedEvent> events =
                committed.computeIfAbsent(goalId, ignored -> new ArrayList<>());
        if (events.stream()
                .noneMatch(known -> known.matches(event.kind(), event.dimension(), event.x(), event.y(), event.z()))) {
            events.add(event);
        }
        while (events.size() > 8) events.remove(0);
        while (totalCommitted() > MAX_COMMITTED) {
            long oldest = committed.keySet().iterator().next();
            List<dev.friendai.execution.queue.CommittedEvent> list = committed.get(oldest);
            if (list != null && list.size() > 1) {
                list.remove(0);
            } else {
                committed.remove(oldest);
            }
        }
        return true;
    }

    /**
     * Whether the named goal (and no other) carries this committed event. A stage or criterion is proved by its own
     * goal's events: another goal's irreversible action at the same place must not satisfy it.
     */
    public boolean hasCommittedForGoal(
            long goalId, dev.friendai.execution.queue.CommittedEvent.Kind kind, String dimension, int x, int y, int z) {
        if (kind == null || dimension == null) return false;
        pruneCommitted();
        String normalized = dimension.strip().toLowerCase(java.util.Locale.ROOT);
        List<dev.friendai.execution.queue.CommittedEvent> events = committed.get(goalId);
        if (events == null) return false;
        for (dev.friendai.execution.queue.CommittedEvent event : events) {
            if (event.matches(kind, normalized, x, y, z)) return true;
        }
        return false;
    }

    /** Whether an active goal carries this exact committed event, in this exact dimension and position. */
    public boolean hasCommitted(
            dev.friendai.execution.queue.CommittedEvent.Kind kind, String dimension, int x, int y, int z) {
        if (kind == null || dimension == null) return false;
        pruneCommitted();
        String normalized = dimension.strip().toLowerCase(java.util.Locale.ROOT);
        for (List<dev.friendai.execution.queue.CommittedEvent> events : committed.values()) {
            for (dev.friendai.execution.queue.CommittedEvent event : events) {
                if (event.matches(kind, normalized, x, y, z)) return true;
            }
        }
        return false;
    }

    private int totalCommitted() {
        int total = 0;
        for (List<dev.friendai.execution.queue.CommittedEvent> events : committed.values()) total += events.size();
        return total;
    }

    private void pruneCommitted() {
        committed.entrySet().removeIf(entry -> {
            Optional<Goal> goal = find(entry.getKey());
            return goal.isEmpty() || goal.get().status() != GoalStatus.ACTIVE;
        });
    }

    public GoalResult<Goal> set(String text, List<Criterion> criteria, boolean background, long tick) {
        return set(text, criteria, background, tick, 0L);
    }

    /** @param deadlineTick the absolute game tick the goal is due at, or zero for no deadline */
    public GoalResult<Goal> set(
            String text, List<Criterion> criteria, boolean background, long tick, long deadlineTick) {
        return set(text, criteria, background, tick, deadlineTick, "");
    }

    /**
     * @param order the owner phrase this goal answers, preserved so completion can be judged against it later
     */
    public GoalResult<Goal> set(
            String text, List<Criterion> criteria, boolean background, long tick, long deadlineTick, String order) {
        String cleaned = clean(text, MAX_TEXT);
        if (cleaned.isEmpty()) {
            return GoalResult.fail("The goal needs a short text.");
        }
        GoalResult<List<Criterion>> checked = checkCriteria(criteria);
        if (!checked.ok()) {
            return GoalResult.fail(checked.error());
        }
        if (background) {
            if (background().size() >= maxBackground) {
                return GoalResult.fail(
                        "There are already " + maxBackground + " background goals; finish one before adding another.");
            }
        } else if (primary().isPresent()) {
            return GoalResult.fail("There is already a primary goal (#"
                    + primary().get().id() + "); finish or update it first, or add this one as a background goal.");
        }
        Goal goal = new Goal(
                nextId++,
                cleaned,
                checked.value(),
                GoalStatus.ACTIVE,
                0,
                0,
                List.of(),
                tick,
                background,
                deadlineTick,
                clean(order, MAX_ORDER));
        goals.add(goal);
        return GoalResult.ok(goal);
    }

    public Optional<Goal> primary() {
        return goals.stream().filter(g -> !g.background()).findFirst();
    }

    /**
     * Chooses one eligible background goal while the primary goal is absent or waiting: active, not already met, with
     * owner-order priority first, then the nearest deadline, fewer replan lessons (risk) and oldest creation.
     */
    public Optional<Goal> selectBackground(GuardFacts facts, long nowTick) {
        return goals.stream()
                .filter(Goal::background)
                .filter(goal -> goal.status() == GoalStatus.ACTIVE)
                .filter(goal ->
                        goal.criteria().isEmpty() || !unmet(goal.id(), facts).isEmpty())
                .min(java.util.Comparator.comparing((Goal goal) -> goal.order().isBlank())
                        .thenComparingLong(goal -> goal.deadlineTick() > 0 ? goal.deadlineTick() : Long.MAX_VALUE)
                        .thenComparingInt(goal -> goal.lessons().size())
                        .thenComparingLong(Goal::createdTick));
    }

    public List<Goal> background() {
        return goals.stream().filter(Goal::background).toList();
    }

    public List<Goal> all() {
        return List.copyOf(goals);
    }

    /** The most recently finished goals, oldest first, at most {@link #MAX_FINISHED}. */
    public List<Goal> finished() {
        return List.copyOf(finished);
    }

    long nextId() {
        return nextId;
    }

    /**
     * The goal a plan id belongs to, judged by the companion whose queue counted that id. Plan ids are counted per
     * companion queue, so the number alone does not say which body runs the plan: a failure of companion B's plan #N
     * must never charge, teach or block companion A's goal #N. A legacy link without an owner matches as before when
     * the acting companion is unknown; with a known acting body it matches only a goal that names no other owner.
     */
    public Optional<Goal> goalOfPlan(long planId, CompanionId owner) {
        if (planId == 0) return Optional.empty();
        for (Goal goal : goals) {
            if (goal.planId() != planId) continue;
            if (owner == null) return Optional.of(goal);
            if (goal.planOwner() == null || goal.planOwner().equals(owner)) return Optional.of(goal);
        }
        return Optional.empty();
    }

    public Optional<Goal> find(long id) {
        return goals.stream().filter(g -> g.id() == id).findFirst();
    }

    /**
     * Edits a goal; status may only move between ACTIVE and BLOCKED here (use {@link #finish} to end it).
     *
     * @param deadline the absolute game tick to be due at; empty keeps the current deadline, zero clears it
     */
    public GoalResult<Goal> update(
            long id,
            Optional<String> text,
            Optional<List<Criterion>> criteria,
            Optional<GoalStatus> status,
            Optional<Long> deadline) {
        Optional<Goal> found = find(id);
        if (found.isEmpty()) {
            return GoalResult.fail("No goal #" + id + ".");
        }
        Goal goal = found.get();
        if (text.isPresent()) {
            String cleaned = clean(text.get(), MAX_TEXT);
            if (cleaned.isEmpty()) {
                return GoalResult.fail("The goal needs a short text.");
            }
            goal = goal.withText(cleaned);
        }
        if (criteria.isPresent()) {
            GoalResult<List<Criterion>> checked = checkCriteria(criteria.get());
            if (!checked.ok()) {
                return GoalResult.fail(checked.error());
            }
            goal = goal.withCriteria(checked.value());
        }
        if (status.isPresent()) {
            if (status.get().terminal()) {
                return GoalResult.fail("Use finish_goal to end a goal.");
            }
            if (status.get() == GoalStatus.ACTIVE && goal.status() == GoalStatus.BLOCKED) {
                // The owner (or the model, on their word) lifted the block: start over with a fresh budget.
                goal = goal.withReplans(0);
            }
            goal = goal.withStatus(status.get());
        }
        if (deadline.isPresent()) {
            goal = goal.withDeadline(deadline.get());
        }
        replace(goal);
        return GoalResult.ok(goal);
    }

    /** Ends a goal as done or abandoned and removes it from the board. */
    public GoalResult<Finished> finish(long id, boolean done, String reason) {
        Optional<Goal> found = find(id);
        if (found.isEmpty()) {
            return GoalResult.fail("No goal #" + id + ".");
        }
        Goal ended = found.get().withStatus(done ? GoalStatus.DONE : GoalStatus.ABANDONED);
        goals.removeIf(g -> g.id() == id);
        committed.remove(id);
        remember(ended);
        return GoalResult.ok(new Finished(ended, reason));
    }

    /**
     * Keeps a finished goal as evidence for dependents, dropping the oldest beyond {@link #MAX_FINISHED}.
     *
     * <p>Queued work may still ask whether a goal was met — a held step's {@code goal_met} guard names its id — and
     * an evicted record turns that answer into "unknown", leaving the step blocked behind a goal that already
     * settled. The count is therefore a bound on the unreferenced history, not on the record itself: a finished goal
     * named by a live guard stays while it is referenced and is released again by {@link #releaseFinished} once
     * nothing names it.
     */
    private void remember(Goal ended) {
        finished.removeIf(g -> g.id() == ended.id());
        finished.add(ended);
        trimFinished();
    }

    /**
     * Drops the oldest finished goals beyond {@link #MAX_FINISHED}, keeping every goal a live queue guard still
     * names. Called with the goal ids live work references whenever the queue changes, so an unreferenced record
     * leaves the moment the last guard referring to it goes with its plan.
     */
    public void releaseFinished(Collection<Long> referencedGoalIds) {
        retainedGoalIds.clear();
        if (referencedGoalIds != null) {
            for (Long id : referencedGoalIds) {
                if (id != null) retainedGoalIds.add(id);
            }
        }
        trimFinished();
    }

    /** The finished goal ids currently pinned as evidence, for persistence across a reload with unloaded bodies. */
    public java.util.Set<Long> retainedGoalIds() {
        return java.util.Set.copyOf(retainedGoalIds);
    }

    /** The finished goals a live guard still names; only bounded by how much queued work exists. */
    public List<Goal> retainedFinished() {
        return finished.stream()
                .filter(goal -> retainedGoalIds.contains(goal.id()))
                .toList();
    }

    /**
     * Drops the oldest finished goal that no live guard references, for a payload that would otherwise exceed what the
     * store accepts. Returns false when only referenced evidence is left, so the caller stops trying.
     */
    public boolean dropOldestHistory() {
        for (int i = 0; i < finished.size(); i++) {
            Goal goal = finished.get(i);
            if (retainedGoalIds.contains(goal.id())) continue;
            finished.remove(i);
            return true;
        }
        return false;
    }

    /** How many finished goals are kept only as recent history rather than for a live reference. */
    public int historySize() {
        return (int) finished.stream()
                .filter(goal -> !retainedGoalIds.contains(goal.id()))
                .count();
    }

    private void trimFinished() {
        int history = historySize();
        for (int i = 0; i < finished.size() && history > MAX_FINISHED; i++) {
            Goal goal = finished.get(i);
            if (retainedGoalIds.contains(goal.id())) {
                continue;
            }
            finished.remove(i--);
            history--;
        }
    }

    /** The finished record of one goal, whether or not it is still on the board's history. */
    public Optional<Goal> finishedById(long id) {
        return finished.stream().filter(goal -> goal.id() == id).findFirst();
    }

    public void linkPlan(long goalId, long planId) {
        linkPlan(goalId, planId, List.of(), null);
    }

    /**
     * Links a goal to the plan that serves it and records the places that plan will build at. A later plan replaces
     * them, because it is the current contract; a plan that builds nothing leaves the earlier places alone. The places
     * outlive the link: {@link #releasePlan} zeroes the plan id and keeps them, so completion is still proved where the
     * build was meant to happen after the plan has ended.
     */
    public void linkPlan(long goalId, long planId, List<OrderIntent.BuildNeed> sites) {
        linkPlan(goalId, planId, sites, null);
    }

    /**
     * The same link recording the body whose queue holds {@code planId}. Plan ids are counted per companion queue,
     * so the number alone would let a sibling mistake another body's plan for its own; {@code owner == null} keeps
     * the legacy link that names no body.
     */
    public void linkPlan(long goalId, long planId, List<OrderIntent.BuildNeed> sites, CompanionId owner) {
        find(goalId)
                .ifPresent(goal -> replace(
                        sites == null || sites.isEmpty()
                                ? goal.withPlan(planId, owner)
                                : goal.withPlan(planId, owner).withSites(sites)));
    }

    /**
     * Forgets a plan that has ended, so the goal it served can accept the next one. Only a live goal whose link is
     * that exact plan is touched; a goal that already moved to another plan keeps it, and the goal's own status,
     * criteria and spent replan budget stay as they were.
     */
    public void releasePlan(long planId) {
        releasePlan(planId, null);
    }

    /**
     * Releases a plan link only from the body that owns it, or a legacy link that names no owner. A sibling's plan
     * carrying the same number leaves the link alone.
     */
    public void releasePlan(long planId, CompanionId owner) {
        if (planId <= 0) return;
        for (Goal goal : List.copyOf(goals)) {
            if (goal.planId() != planId) continue;
            if (owner != null && goal.planOwner() != null && !goal.planOwner().equals(owner)) continue;
            replace(goal.withPlan(0));
        }
    }

    /** Releases every goal link owned by a retired companion identity; the goal may then take a new plan. */
    public int releasePlanForOwner(CompanionId owner) {
        if (owner == null) return 0;
        int released = 0;
        for (Goal goal : List.copyOf(goals)) {
            if (goal.planOwner() != null && goal.planOwner().equals(owner) && goal.planId() != 0) {
                replace(goal.withPlan(0));
                released++;
            }
        }
        return released;
    }

    /**
     * Records the bounded stage the goal is working on. A live goal only: a finished or unknown goal is not touched.
     */
    public boolean setStage(long goalId, GoalStage stage) {
        Optional<Goal> found = find(goalId);
        if (found.isEmpty()) return false;
        committed.remove(goalId);
        replace(found.get().withStage(stage));
        return true;
    }

    /**
     * Clears the goal's stage when its done condition is confirmed by live facts. A false or unknown answer keeps the
     * stage exactly as it was, so a failed check never advances a goal to the next stage.
     */
    public boolean advanceStage(long goalId, GuardFacts facts) {
        Optional<Goal> found = find(goalId);
        if (found.isEmpty() || found.get().stage() == null || facts == null) return false;
        if (found.get().stage().doneWhen().evaluate(facts) != dev.friendai.execution.queue.Guard.Truth.TRUE) {
            return false;
        }
        committed.remove(goalId);
        replace(found.get().withStage(null));
        return true;
    }

    /**
     * Blocks a goal with a bounded reason the planner reported: automatic nudges stop until the owner resumes it, and
     * the reason stays as the latest lesson for the prompt.
     */
    public boolean block(long goalId, String reason) {
        Optional<Goal> found = find(goalId);
        if (found.isEmpty() || found.get().status().terminal()) return false;
        String cleaned = clean(reason, MAX_LESSON_TEXT);
        Goal blocked = found.get().withStatus(GoalStatus.BLOCKED);
        replace(blocked);
        if (!cleaned.isEmpty()) {
            addLesson(goalId, "blocked: " + cleaned);
        }
        return true;
    }

    /** Spends one replan; returns false and blocks the goal when the budget is already used up. */
    public boolean recordReplan(long goalId) {
        Optional<Goal> found = find(goalId);
        if (found.isEmpty()) {
            return false;
        }
        Goal goal = found.get();
        if (goal.replans() >= maxReplans) {
            replace(goal.withStatus(GoalStatus.BLOCKED));
            return false;
        }
        replace(goal.withReplans(goal.replans() + 1));
        return true;
    }

    public void addLesson(long goalId, String lesson) {
        Optional<Goal> found = find(goalId);
        String cleaned = clean(lesson, MAX_LESSON_TEXT);
        if (found.isEmpty() || cleaned.isEmpty() || found.get().lessons().contains(cleaned)) {
            return;
        }
        List<String> lessons = new ArrayList<>(found.get().lessons());
        lessons.add(cleaned);
        while (lessons.size() > MAX_LESSONS) {
            lessons.remove(0);
        }
        replace(found.get().withLessons(lessons));
    }

    /** Criteria the world does not yet confirm: a failing guard, or a criterion with no guard at all. */
    public List<Criterion> unmet(long goalId, GuardFacts facts) {
        return find(goalId)
                .map(g -> g.criteria().stream()
                        .filter(c -> c.check().isEmpty() || !c.check().get().holds(facts))
                        .toList())
                .orElse(List.of());
    }

    /**
     * The prompt view of the primary goal; empty when there is none. The risk class is derived from the tools the
     * goal's queued work uses, so it is never stored and follows a replan.
     *
     * @param nowTick the game tick the deadline is measured against, so the prompt can say due or overdue
     */
    public GoalView view(String planStatus, GuardFacts facts, Collection<String> tools, long nowTick) {
        return view(planStatus, facts, tools, nowTick, false);
    }

    /**
     * The prompt view with the fact the planning policy needs: whether the goal's plan still has queued work. The
     * board cannot see the queue, so the caller that can answers it.
     */
    public GoalView view(
            String planStatus, GuardFacts facts, Collection<String> tools, long nowTick, boolean planQueued) {
        Optional<Goal> primary = primary();
        if (primary.isEmpty()) {
            return GoalView.EMPTY;
        }
        Goal goal = primary.get();
        List<String> lessons = goal.lessons();
        return new GoalView(
                goal.text(),
                unmet(goal.id(), facts).stream().map(Criterion::text).toList(),
                planStatus == null ? "" : planStatus,
                lessons.isEmpty() ? "" : lessons.get(lessons.size() - 1),
                ToolRisk.of(tools),
                GoalDeadline.describe(goal.deadlineTick(), nowTick),
                goal.id(),
                planQueued);
    }

    private void replace(Goal updated) {
        for (int i = 0; i < goals.size(); i++) {
            if (goals.get(i).id() == updated.id()) {
                goals.set(i, updated);
                return;
            }
        }
    }

    private static GoalResult<List<Criterion>> checkCriteria(List<Criterion> criteria) {
        if (criteria.size() > MAX_CRITERIA) {
            return GoalResult.fail("At most " + MAX_CRITERIA + " criteria per goal.");
        }
        List<Criterion> cleaned = new ArrayList<>();
        for (Criterion c : criteria) {
            String text = clean(c.text(), MAX_CRITERION_TEXT);
            if (text.isEmpty()) {
                return GoalResult.fail("A criterion needs text.");
            }
            cleaned.add(new Criterion(text, c.check()));
        }
        return GoalResult.ok(cleaned);
    }

    private static String clean(String text, int max) {
        if (text == null) {
            return "";
        }
        String single = text.strip().replaceAll("\\s+", " ");
        return single.length() > max ? single.substring(0, max) : single;
    }
}
