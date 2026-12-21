package dev.friendai.agent.goal;

/** Compares the work-defining parts of a goal without its live plan link. */
public final class GoalRevision {
    private GoalRevision() {}

    /**
     * True when both goals describe the same work, budget and owner, but ignoring the current stage. A plan boundary
     * advances the goal's stage before the prepared next-stage plan is admitted, so the stage differs by exactly the
     * progress the just-finished plan proved; everything else must still match, or the plan is genuinely stale.
     */
    public static boolean sameIgnoringStage(Goal a, Goal b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return a.id() == b.id()
                && a.text().equals(b.text())
                && a.criteria().equals(b.criteria())
                && a.status() == b.status()
                && a.replans() == b.replans()
                && a.lessons().equals(b.lessons())
                && a.createdTick() == b.createdTick()
                && a.background() == b.background()
                && a.deadlineTick() == b.deadlineTick()
                && a.order().equals(b.order())
                && a.sites().equals(b.sites())
                && java.util.Objects.equals(a.planOwner(), b.planOwner());
    }

    /** True when both goals describe the same work, stage and budget; the plan link may differ. */
    public static boolean same(Goal a, Goal b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return a.id() == b.id()
                && a.text().equals(b.text())
                && a.criteria().equals(b.criteria())
                && a.status() == b.status()
                && a.replans() == b.replans()
                && a.lessons().equals(b.lessons())
                && a.createdTick() == b.createdTick()
                && a.background() == b.background()
                && a.deadlineTick() == b.deadlineTick()
                && a.order().equals(b.order())
                && a.sites().equals(b.sites())
                && java.util.Objects.equals(a.stage(), b.stage());
    }
}
