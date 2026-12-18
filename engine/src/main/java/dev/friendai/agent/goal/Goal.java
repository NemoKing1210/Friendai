package dev.friendai.agent.goal;

import dev.friendai.foundation.companion.CompanionId;
import java.util.List;

/**
 * @param planId the linked queue plan, or zero when none
 * @param background true for the up-to-three side goals, false for the one primary goal
 * @param deadlineTick the absolute game tick the goal is due at, or zero when it has no deadline
 * @param order the owner phrase this goal answers, or empty when the goal did not come from one order
 * @param sites the places the goal's builds will happen, learned from the plan it follows and kept after that plan
 *     ends: completion is proved at those places, not at any block that happens to match
 * @param planOwner the companion whose own queue holds {@code planId}, or null for a link recorded before the owner
 *     was kept: plan ids are counted per companion queue, so the number alone does not say which body runs it
 * @param stage the bounded stage the goal is working on, or null when it has none; a verified stage is cleared so the
 *     next plan names the next stage
 */
public record Goal(
        long id,
        String text,
        List<Criterion> criteria,
        GoalStatus status,
        long planId,
        int replans,
        List<String> lessons,
        long createdTick,
        boolean background,
        long deadlineTick,
        String order,
        List<OrderIntent.BuildNeed> sites,
        CompanionId planOwner,
        GoalStage stage) {
    public Goal {
        criteria = List.copyOf(criteria);
        lessons = List.copyOf(lessons);
        deadlineTick = Math.max(0L, deadlineTick);
        order = order == null ? "" : order.strip();
        sites = sites == null
                ? List.of()
                : List.copyOf(
                        sites.stream().filter(OrderIntent.BuildNeed::hasSite).toList());
    }

    /** A goal recorded before stages existed. */
    public Goal(
            long id,
            String text,
            List<Criterion> criteria,
            GoalStatus status,
            long planId,
            int replans,
            List<String> lessons,
            long createdTick,
            boolean background,
            long deadlineTick,
            String order,
            List<OrderIntent.BuildNeed> sites,
            CompanionId planOwner) {
        this(
                id,
                text,
                criteria,
                status,
                planId,
                replans,
                lessons,
                createdTick,
                background,
                deadlineTick,
                order,
                sites,
                planOwner,
                null);
    }

    /** A goal whose plan link does not name its owner, as every record kept before the owner existed. */
    public Goal(
            long id,
            String text,
            List<Criterion> criteria,
            GoalStatus status,
            long planId,
            int replans,
            List<String> lessons,
            long createdTick,
            boolean background,
            long deadlineTick,
            String order,
            List<OrderIntent.BuildNeed> sites) {
        this(
                id,
                text,
                criteria,
                status,
                planId,
                replans,
                lessons,
                createdTick,
                background,
                deadlineTick,
                order,
                sites,
                null,
                null);
    }

    /** A goal that has not learned a build site yet. */
    public Goal(
            long id,
            String text,
            List<Criterion> criteria,
            GoalStatus status,
            long planId,
            int replans,
            List<String> lessons,
            long createdTick,
            boolean background,
            long deadlineTick,
            String order) {
        this(
                id,
                text,
                criteria,
                status,
                planId,
                replans,
                lessons,
                createdTick,
                background,
                deadlineTick,
                order,
                null,
                null,
                null);
    }

    /**
     * The measurable order this goal answers: the owner's stored line, never the model's own goal text. A goal that
     * carried no order when it was set measures nothing, which is the same answer a plan label gets.
     */
    public OrderIntent intent() {
        OrderIntent parsed = OrderIntent.parse(order);
        if (parsed.recognised()) return parsed;
        OrderIntent typed = OrderIntent.fromCriteria(order, criteria);
        return typed.recognised() ? typed : parsed;
    }

    /** A goal without a deadline; zero is the built-in "no deadline", never a fixed date. */
    public Goal(
            long id,
            String text,
            List<Criterion> criteria,
            GoalStatus status,
            long planId,
            int replans,
            List<String> lessons,
            long createdTick,
            boolean background) {
        this(id, text, criteria, status, planId, replans, lessons, createdTick, background, 0L, "", null, null, null);
    }

    /** A goal recorded before the original order was carried. */
    public Goal(
            long id,
            String text,
            List<Criterion> criteria,
            GoalStatus status,
            long planId,
            int replans,
            List<String> lessons,
            long createdTick,
            boolean background,
            long deadlineTick) {
        this(
                id,
                text,
                criteria,
                status,
                planId,
                replans,
                lessons,
                createdTick,
                background,
                deadlineTick,
                "",
                null,
                null,
                null);
    }

    Goal withText(String t) {
        return new Goal(
                id,
                t,
                criteria,
                status,
                planId,
                replans,
                lessons,
                createdTick,
                background,
                deadlineTick,
                order,
                sites,
                planOwner,
                stage);
    }

    Goal withCriteria(List<Criterion> c) {
        return new Goal(
                id,
                text,
                c,
                status,
                planId,
                replans,
                lessons,
                createdTick,
                background,
                deadlineTick,
                order,
                sites,
                planOwner,
                stage);
    }

    Goal withStatus(GoalStatus s) {
        return new Goal(
                id,
                text,
                criteria,
                s,
                planId,
                replans,
                lessons,
                createdTick,
                background,
                deadlineTick,
                order,
                sites,
                planOwner,
                stage);
    }

    /** The same goal carrying a plan number whose owning body is unknown; an old link is cleared with it. */
    Goal withPlan(long p) {
        return withPlan(p, null);
    }

    /** The same goal linked to a plan owned by {@code owner}; a zero plan clears the owner with it. */
    Goal withPlan(long p, CompanionId owner) {
        return new Goal(
                id,
                text,
                criteria,
                status,
                p,
                replans,
                lessons,
                createdTick,
                background,
                deadlineTick,
                order,
                sites,
                p <= 0 ? null : owner,
                stage);
    }

    Goal withReplans(int r) {
        return new Goal(
                id,
                text,
                criteria,
                status,
                planId,
                r,
                lessons,
                createdTick,
                background,
                deadlineTick,
                order,
                sites,
                planOwner,
                stage);
    }

    Goal withLessons(List<String> l) {
        return new Goal(
                id,
                text,
                criteria,
                status,
                planId,
                replans,
                l,
                createdTick,
                background,
                deadlineTick,
                order,
                sites,
                planOwner,
                stage);
    }

    /** The same goal with the build places its current plan will place, replacing any earlier ones. */
    public Goal withSites(List<OrderIntent.BuildNeed> places) {
        return new Goal(
                id,
                text,
                criteria,
                status,
                planId,
                replans,
                lessons,
                createdTick,
                background,
                deadlineTick,
                order,
                places,
                planOwner,
                stage);
    }

    Goal withDeadline(long tick) {
        return new Goal(
                id,
                text,
                criteria,
                status,
                planId,
                replans,
                lessons,
                createdTick,
                background,
                tick,
                order,
                sites,
                planOwner,
                stage);
    }

    /** The same goal working on {@code next}, or with no stage when it is null. */
    public Goal withStage(GoalStage next) {
        return new Goal(
                id,
                text,
                criteria,
                status,
                planId,
                replans,
                lessons,
                createdTick,
                background,
                deadlineTick,
                order,
                sites,
                planOwner,
                next);
    }
}
