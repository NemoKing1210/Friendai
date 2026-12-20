package dev.friendai.agent.goal;

import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.GuardFacts;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Whether a goal is provably complete from the world, independent of the model saying so.
 *
 * <p>The model can call {@code finish_goal}, but a goal whose every criterion already holds — and whose order, when
 * it names one, is covered by those criteria — is done whether or not the provider ever speaks again. This class is
 * the one reusable rule both callers share: {@code finish_goal}'s own validation and the automatic close that runs
 * at a task's terminal boundary. It only says yes on complete evidence: a free-form criterion the world cannot test
 * keeps the goal open, an unmet checkable one keeps it open, and an order with a missing requested item, quantity or
 * build part is not complete even when its listed checks pass.
 *
 * <p>Pure: it reads the goal's own fields and the caller's {@link GuardFacts}, never the world directly.
 */
public final class GoalCompletion {
    /** Why a goal is or is not provably complete, so a caller can log a closure or stay quiet about keeping it open. */
    public record Verdict(boolean complete, String reason) {
        public Verdict {
            reason = reason == null ? "" : reason.strip();
        }

        public static final Verdict OPEN_UNCHECKED = new Verdict(false, "an unchecked criterion remains");
        public static final Verdict OPEN_UNMET = new Verdict(false, "a criterion does not hold in the world");
        public static final Verdict OPEN_COVERAGE = new Verdict(false, "the order is not fully covered");
        public static final Verdict COMPLETE = new Verdict(true, "");
    }

    private GoalCompletion() {}

    /**
     * Whether {@code goal} is provably complete right now.
     *
     * @param facts the live, server-thread world facts; a null fact source means nothing is provable
     */
    public static Verdict check(Goal goal, GuardFacts facts) {
        if (goal == null || facts == null) return Verdict.OPEN_UNMET;
        if (goal.status() != GoalStatus.ACTIVE) return Verdict.OPEN_UNMET;
        List<Criterion> criteria = goal.criteria();
        if (criteria.isEmpty()) {
            // A goal with no checkable criterion has nothing the world can prove; only the model may close it.
            return Verdict.OPEN_UNCHECKED;
        }
        List<String> unchecked = new ArrayList<>();
        List<String> unmet = new ArrayList<>();
        for (Criterion criterion : criteria) {
            Optional<Guard> check = criterion.check();
            if (check.isEmpty()) {
                unchecked.add(criterion.text());
            } else if (!check.get().holds(facts)) {
                unmet.add(criterion.text());
            }
        }
        if (!unchecked.isEmpty()) return Verdict.OPEN_UNCHECKED;
        if (!unmet.isEmpty()) return Verdict.OPEN_UNMET;
        // The criteria all hold; the order they were meant to satisfy must also be covered, so a plan that proved
        // only part of a multi-item or build order cannot close on the checks it happened to add.
        OrderIntent intent = goal.intent().withBuildSites(goal.sites());
        if (intent.recognised()) {
            var coverage = GoalCoverage.checkProof(intent, criteria);
            if (!coverage.covered()) {
                return new Verdict(false, coverage.describeMissing());
            }
        }
        return Verdict.COMPLETE;
    }
}
