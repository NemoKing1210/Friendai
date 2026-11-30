package dev.friendai.features.acquisition;

import dev.friendai.foundation.spatial.TickWorkBudget;
import java.util.Objects;
import java.util.function.IntConsumer;

/**
 * How much search one planning pass may spend, and what it actually spent.
 *
 * <p>The planner already bounds a single pass ({@link #DEFAULT_EVALUATIONS}, {@link #DEFAULT_COPIES}), but a batch
 * that asks several questions in one server tick — a station check, an allocation, a reserve refresh — would otherwise
 * spend that bound once per call. A caller that owns the tick creates one allowance, {@link #claim} hands the next pass
 * its share, and {@link #spend} returns what the pass really used, so the sum of every pass in the tick stays within
 * the caller's budget. An allowance is only reduced by work that happened, never by a question answered from a cache.
 *
 * <p>A pass never receives less than {@link TickWorkBudget#MINIMUM_UNITS}, so an exhausted allowance makes a pass
 * report itself work-limited rather than silently deciding the item is absent; {@code BatchObtainTask} then waits for
 * the next tick instead of failing the order on a budget.
 */
public final class WorkAllowance {
    /** The default cap on provider evaluations in one pass, unchanged from the planner's own bound. */
    public static final int DEFAULT_EVALUATIONS = 20_000;

    /** The default cap on simulated-inventory copies in one pass, unchanged from the planner's own bound. */
    public static final int DEFAULT_COPIES = 40_000;

    /** The smallest evaluation count any pass receives, whatever the tick has left. */
    public static final int MINIMUM_EVALUATIONS = TickWorkBudget.MINIMUM_UNITS;

    private int evaluationsLeft;
    private int copiesLeft;
    private int spentEvaluations;
    private int spentCopies;
    /** Where spent evaluations go when this allowance is a share of a server-wide ledger. */
    private IntConsumer ledger;

    private WorkAllowance(int evaluations, int copies, IntConsumer ledger) {
        this.evaluationsLeft = Math.max(0, evaluations);
        this.copiesLeft = Math.max(0, copies);
        this.ledger = ledger;
    }

    /** The whole planner default, for a caller that does not share its work with another pass in the tick. */
    public static WorkAllowance standard() {
        return new WorkAllowance(DEFAULT_EVALUATIONS, DEFAULT_COPIES, null);
    }

    /** A caller-owned allowance; a zero or negative remainder is read as spent. */
    public static WorkAllowance of(int evaluations, int copies) {
        return new WorkAllowance(evaluations, copies, null);
    }

    /**
     * A share of a server-wide ledger: what this pass spends is reported to {@code ledger}, which the next planner in
     * the same tick reads as its remainder.
     */
    public static WorkAllowance sharing(int evaluations, int copies, IntConsumer ledger) {
        return new WorkAllowance(evaluations, copies, ledger);
    }

    /**
     * The share the next pass may spend: what is left, never more than one pass's default and never less than the
     * minimum. The copies share is twice the evaluations (the planner's own ratio) against the same remainder, so a
     * book that copies much for one evaluation is bounded too.
     */
    public Claim claim() {
        int evaluations = Math.min(DEFAULT_EVALUATIONS, Math.max(MINIMUM_EVALUATIONS, evaluationsLeft));
        int copies = Math.min(DEFAULT_COPIES, Math.max(evaluations * 2, copiesLeft));
        return new Claim(evaluations, copies);
    }

    /** Returns what one pass really spent, so the next pass sees the smaller remainder. */
    public void spend(ObtainPlan plan) {
        Objects.requireNonNull(plan, "plan");
        spend(plan.work());
    }

    /** Returns measured work the allowance has not seen yet. */
    public void spend(ObtainPlan.Work work) {
        if (work == null) {
            return;
        }
        spentEvaluations += work.evaluations();
        spentCopies += work.copies();
        evaluationsLeft = Math.max(0, evaluationsLeft - work.evaluations());
        copiesLeft = Math.max(0, copiesLeft - work.copies());
        if (ledger != null && work.evaluations() > 0) {
            ledger.accept(work.evaluations());
        }
    }

    /** Everything this allowance has paid for, for a status line or a test. */
    public int spentEvaluations() {
        return spentEvaluations;
    }

    /** Every simulated copy this allowance has paid for. */
    public int spentCopies() {
        return spentCopies;
    }

    /** What one pass may spend, passed to the planner. */
    public record Claim(int evaluations, int copies) {
        public Claim {
            if (evaluations < 1 || copies < 1) {
                throw new IllegalArgumentException("a claim is positive: " + evaluations + "/" + copies);
            }
        }
    }
}
