package dev.friendai.agent.goal;

/** Compares the work-defining parts of a goal without its live plan link. */
public final class GoalRevision {
    private GoalRevision() {}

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
