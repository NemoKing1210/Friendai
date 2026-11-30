package dev.friendai.features.acquisition;

import java.util.ArrayList;
import java.util.List;

/**
 * Which candidates of one material need get planned, when a recipe accepts several interchangeable ingredients.
 *
 * <p>The candidates arrive in the recipe's preference order, which is a hint and not evidence: a tag listing eleven
 * plank species says nothing about which of them grows nearby. The batch used to plan only the first three, so when
 * those three could only be had by walking to a remembered site or exploring, a fourth member obtainable right where
 * the companion stood was never planned at all — the order alone decided the trip. This window keeps the small slice
 * while it is conclusive and widens, within a bound, until one planned candidate can be supplied where the companion
 * stands.
 *
 * <p>The window never plans more than {@link #LOCAL} candidates for one need, so a wide tag costs a bounded amount of
 * work in the same tick, and a candidate the shared allowance could not pay for does not stop its neighbours. The
 * widened part keeps its preference order too: it is the candidate the recipe listed next that gets tried, not a
 * re-ranking.
 */
public final class CandidateWindow {
    /** The slice planned before the question of widening arises: the recipe's own preference order. */
    public static final int PREFERENCE = 3;

    /** The most candidates one need is planned against, whichever evidence the wider part offers. */
    public static final int LOCAL = 6;

    /**
     * The plan of one extra candidate, or {@code null} when the shared allowance cannot pay for another pass: a
     * missing plan is never read as evidence that the candidate is unobtainable.
     */
    @FunctionalInterface
    public interface CandidatePlanner {
        ObtainPlan plan(String item);
    }

    private CandidateWindow() {}

    /**
     * The planned candidates, in preference order. Every candidate of the first {@link #PREFERENCE} is planned; past
     * that slice, planning continues only while none of the plans so far can be supplied locally, and stops at
     * {@link #LOCAL}. A {@code null} plan only says the pass could not pay for that one — subsequent candidates may be
     * cheaper — so it is skipped like its neighbours, until the bound's end.
     */
    public static List<NeedAllocation.Candidate> plan(List<String> candidates, CandidatePlanner planner) {
        List<NeedAllocation.Candidate> planned = new ArrayList<>();
        if (candidates == null || planner == null) {
            return planned;
        }
        int limit = Math.min(candidates.size(), LOCAL);
        for (int preference = 0; preference < limit; preference++) {
            if (preference >= PREFERENCE && NeedAllocation.anyLocal(planned)) {
                break;
            }
            ObtainPlan plan = planner.plan(candidates.get(preference));
            if (plan == null) {
                continue;
            }
            planned.add(new NeedAllocation.Candidate(candidates.get(preference), plan, preference));
        }
        return planned;
    }
}
