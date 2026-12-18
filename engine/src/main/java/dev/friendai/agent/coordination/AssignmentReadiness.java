package dev.friendai.agent.coordination;

/**
 * The bounded pre-admission decision for one teammate assignment. A worker reports a typed readiness before the
 * leader commits work: ready, missing a named prerequisite, busy/deferred, or refused because the owner stopped or
 * paused the body. It grants no authority and never starts a task by itself.
 */
public final class AssignmentReadiness {
    public enum Status {
        READY,
        MISSING_PREREQUISITE,
        BUSY,
        REFUSED
    }

    /** The facts an adapter gathered for one target and requested tool; no world is read in the pure policy. */
    public record Facts(
            boolean alive,
            boolean stoppedByOrder,
            boolean pausedOrSuspended,
            boolean held,
            boolean busy,
            boolean needsTool,
            boolean hasTool,
            boolean needsSpace,
            boolean hasSpace) {}

    public record Result(Status status, String reason) {
        public Result {
            status = status == null ? Status.REFUSED : status;
            reason = reason == null ? "" : reason.strip();
        }

        public boolean isReady() {
            return status == Status.READY;
        }

        public static Result accept() {
            return new Result(Status.READY, "");
        }

        public static Result missing(String reason) {
            return new Result(Status.MISSING_PREREQUISITE, reason);
        }

        public static Result busy(String reason) {
            return new Result(Status.BUSY, reason);
        }

        public static Result refused(String reason) {
            return new Result(Status.REFUSED, reason);
        }
    }

    private AssignmentReadiness() {}

    /** Evaluates the hard readiness gates in a stable order: present, owner control, availability, tool, space. */
    public static Result evaluate(Facts facts) {
        if (facts == null || !facts.alive()) {
            return Result.refused("this companion is not available right now");
        }
        if (facts.stoppedByOrder()) {
            return Result.refused("the owner stopped this companion's work");
        }
        if (facts.pausedOrSuspended()) {
            return Result.refused("the owner paused this companion");
        }
        if (facts.held()) {
            return Result.refused("this companion is holding its current work");
        }
        if (facts.busy()) {
            return Result.busy("this companion is busy with another task right now");
        }
        if (facts.needsTool() && !facts.hasTool()) {
            return Result.missing("this companion does not carry a suitable tool for that work");
        }
        if (facts.needsSpace() && !facts.hasSpace()) {
            return Result.missing("this companion has no free inventory space for that work");
        }
        return Result.accept();
    }
}
