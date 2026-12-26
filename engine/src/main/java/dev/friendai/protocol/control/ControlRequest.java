package dev.friendai.protocol.control;

import dev.friendai.features.companion.view.RosterPageView;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.protocol.ClientRequest;
import dev.friendai.protocol.ProtocolFamily;
import java.util.Locale;
import java.util.Optional;

public sealed interface ControlRequest extends ClientRequest
        permits ControlRequest.Subscribe,
                ControlRequest.Unsubscribe,
                ControlRequest.Summon,
                ControlRequest.Dismiss,
                ControlRequest.Stop,
                ControlRequest.Teleport,
                ControlRequest.Rename,
                ControlRequest.SetAutoRespawn,
                ControlRequest.SetCreativeMode,
                ControlRequest.SetFollowMode,
                ControlRequest.ToggleOutline,
                ControlRequest.FreeTimeToggle,
                ControlRequest.SendChat,
                ControlRequest.InvokeTool,
                ControlRequest.SetPaused,
                ControlRequest.RetryLast,
                ControlRequest.RetryJob,
                ControlRequest.UpdateGoal,
                ControlRequest.QueueEdit,
                ControlRequest.Roster,
                ControlRequest.Create,
                ControlRequest.Call,
                ControlRequest.DismissNamed,
                ControlRequest.RenameNamed,
                ControlRequest.StopNamed,
                ControlRequest.TeleportNamed,
                ControlRequest.SelectCompanion,
                ControlRequest.Promote,
                ControlRequest.Team,
                ControlRequest.StopTeam,
                ControlRequest.PlanDecision,
                ControlRequest.QueueJobEdit,
                ControlRequest.SetFollowTarget {
    @Override
    default ProtocolFamily family() {
        return ProtocolFamily.CONTROL;
    }

    record Subscribe() implements ControlRequest {
        @Override
        public int operationId() {
            return 1;
        }
    }

    record Unsubscribe() implements ControlRequest {
        @Override
        public int operationId() {
            return 2;
        }
    }

    record Summon() implements ControlRequest {
        @Override
        public int operationId() {
            return 3;
        }
    }

    record Dismiss() implements ControlRequest {
        @Override
        public int operationId() {
            return 4;
        }
    }

    record Stop() implements ControlRequest {
        @Override
        public int operationId() {
            return 5;
        }
    }

    record Teleport() implements ControlRequest {
        @Override
        public int operationId() {
            return 6;
        }
    }

    record SetAutoRespawn(boolean enabled) implements ControlRequest {
        @Override
        public int operationId() {
            return 8;
        }
    }

    record SetCreativeMode(boolean enabled) implements ControlRequest {
        @Override
        public int operationId() {
            return 9;
        }
    }

    record SetFollowMode(boolean enabled) implements ControlRequest {
        @Override
        public int operationId() {
            return 10;
        }
    }

    record FreeTimeToggle() implements ControlRequest {
        @Override
        public int operationId() {
            return 11;
        }
    }

    /** Flips this world's outline switch; the value itself is kept with the companion's other life preferences. */
    record ToggleOutline() implements ControlRequest {
        @Override
        public int operationId() {
            return 18;
        }
    }

    record SendChat(String text) implements ControlRequest {
        @Override
        public int operationId() {
            return 12;
        }
    }

    record Rename(String name) implements ControlRequest {
        @Override
        public int operationId() {
            return 7;
        }
    }

    record InvokeTool(String name, String argumentsJson) implements ControlRequest {
        @Override
        public int operationId() {
            return 13;
        }
    }

    /** The owner holds the companion's work or lets it continue. */
    record SetPaused(boolean paused) implements ControlRequest {
        @Override
        public int operationId() {
            return 14;
        }
    }

    /** The owner edits the wording of a goal from the menu; the criteria and status stay as they are. */
    record UpdateGoal(long goalId, String text) implements ControlRequest {
        @Override
        public int operationId() {
            return 16;
        }

        public UpdateGoal {
            text = text == null ? "" : text;
        }
    }

    /**
     * The owner pauses, resumes or defers one live job row, naming the companion tab and the row identity the owner
     * clicked. A stale card after a tab switch, replacement or settlement is refused instead of acting on another body.
     */
    record QueueJobEdit(
            long jobId, CompanionId companion, String expectedTool, String expectedState, String action, long delay)
            implements ControlRequest {
        public QueueJobEdit {
            if (jobId <= 0) throw new IllegalArgumentException("job id");
            if (companion == null) throw new IllegalArgumentException("companion");
            expectedTool = expectedTool == null ? "" : expectedTool.strip();
            expectedState = expectedState == null ? "" : expectedState.strip();
            action = action == null ? "" : action.strip();
            if (expectedTool.length() > 64 || expectedState.length() > 16) {
                throw new IllegalArgumentException("expected job identity is too long");
            }
            if (!action.equals("pause") && !action.equals("resume") && !action.equals("defer")) {
                throw new IllegalArgumentException("queue job edit action");
            }
            if (delay < 0 || delay > 72_000) throw new IllegalArgumentException("delay");
        }

        @Override
        public int operationId() {
            return 32;
        }
    }

    /**
     * Sets the shown companion's owner follow target (owner, leader, stay, companion:&lt;id&gt;, or next to cycle).
     * The server validates self-targets, ownership, live identity and follow cycles before storing it.
     */
    record SetFollowTarget(String target) implements ControlRequest {
        public SetFollowTarget {
            target = target == null ? "" : target.strip();
            if (target.isEmpty() || target.length() > 160) {
                throw new IllegalArgumentException("follow target is empty or too long");
            }
        }

        @Override
        public int operationId() {
            return 33;
        }
    }

    /** The owner pauses, resumes or defers one plan or job from the menu. */
    record QueueEdit(String action, long planId, long jobId, long delay, String reason) implements ControlRequest {
        public QueueEdit {
            action = action == null ? "" : action.strip();
            if (!action.equals("pause") && !action.equals("resume") && !action.equals("defer")) {
                throw new IllegalArgumentException("queue edit action");
            }
            if ((planId <= 0) == (jobId <= 0)) throw new IllegalArgumentException("name one plan or one job");
            if (delay < 0 || delay > 72_000) throw new IllegalArgumentException("delay");
            reason = reason == null ? "" : reason.strip();
            if (reason.length() > 160) throw new IllegalArgumentException("reason is too long");
        }

        @Override
        public int operationId() {
            return 17;
        }
    }

    /** The owner asks for the last direct job again, after it failed or was stopped. */
    record RetryLast() implements ControlRequest {
        @Override
        public int operationId() {
            return 15;
        }
    }

    /**
     * The owner retries one named job from the history they are looking at. The status is what that row showed, so a
     * server with newer state can refuse the click instead of replaying a job that meanwhile succeeded.
     */
    record RetryJob(long jobId, String expectedStatus) implements ControlRequest {
        public static final int MAX_STATUS_CHARS = 16;

        public RetryJob {
            if (jobId <= 0) throw new IllegalArgumentException("retry needs a job id");
            expectedStatus =
                    expectedStatus == null ? "" : expectedStatus.strip().toUpperCase(Locale.ROOT);
            if (expectedStatus.length() > MAX_STATUS_CHARS) throw new IllegalArgumentException("status is too long");
        }

        @Override
        public int operationId() {
            return 19;
        }
    }

    /** One page of the owner's roster; an empty cursor asks for the first page. */
    record Roster(Optional<CompanionId> after, int limit) implements ControlRequest {
        public Roster {
            after = after == null ? Optional.empty() : after;
            if (limit < 1 || limit > RosterPageView.MAX_ENTRIES) throw new IllegalArgumentException("limit");
        }

        @Override
        public int operationId() {
            return 20;
        }
    }

    /** Asks for a new companion; empty means the server picks the next address from its name pool. */
    record Create(String name) implements ControlRequest {
        public static final int MAX_NAME_CHARS = 64;

        public Create {
            name = name == null ? "" : name.strip();
            if (name.length() > MAX_NAME_CHARS) throw new IllegalArgumentException("name is too long");
        }

        @Override
        public int operationId() {
            return 21;
        }
    }

    /** Calls one named companion; the caller's connection supplies the owner. */
    record Call(CompanionId target) implements ControlRequest {
        public Call {
            if (target == null) throw new IllegalArgumentException("target");
        }

        @Override
        public int operationId() {
            return 22;
        }
    }

    /** Dismisses one named companion. */
    record DismissNamed(CompanionId target) implements ControlRequest {
        public DismissNamed {
            if (target == null) throw new IllegalArgumentException("target");
        }

        @Override
        public int operationId() {
            return 23;
        }
    }

    /** Renames one named companion. */
    record RenameNamed(CompanionId target, String name) implements ControlRequest {
        public RenameNamed {
            if (target == null) throw new IllegalArgumentException("target");
            name = name == null ? "" : name.strip();
            if (name.isEmpty() || name.length() > Create.MAX_NAME_CHARS)
                throw new IllegalArgumentException("name is empty or too long");
        }

        @Override
        public int operationId() {
            return 24;
        }
    }

    /** Stops the current work of one named companion. */
    record StopNamed(CompanionId target) implements ControlRequest {
        public StopNamed {
            if (target == null) throw new IllegalArgumentException("target");
        }

        @Override
        public int operationId() {
            return 25;
        }
    }

    /** Teleports one named companion to its owner, the explicit menu shortcut for that action. */
    record TeleportNamed(CompanionId target) implements ControlRequest {
        public TeleportNamed {
            if (target == null) throw new IllegalArgumentException("target");
        }

        @Override
        public int operationId() {
            return 26;
        }
    }

    /**
     * Tells the server which companion this connection's menu shows, so the next snapshot, the terrain map and every
     * per-companion control describe and act on that companion instead of the owner's primary. The server validates
     * the target against the caller's own live roster and falls back to the primary for anything it cannot serve; a
     * client that never sends this keeps the primary exactly as before.
     */
    record SelectCompanion(CompanionId target) implements ControlRequest {
        public SelectCompanion {
            if (target == null) throw new IllegalArgumentException("target");
        }

        @Override
        public int operationId() {
            return 27;
        }
    }

    /** Asks for the owner's current or most recent crew plan view. */
    record Team() implements ControlRequest {
        @Override
        public int operationId() {
            return 29;
        }
    }

    /** Stops only the crew order named by the caller's own plan, leaving unrelated work running. */
    record StopTeam() implements ControlRequest {
        @Override
        public int operationId() {
            return 30;
        }
    }

    /**
     * Makes one of the caller's own live companions the owner's leader, which is the primary the crew and legacy
     * owner-keyed operations resolve to. The server validates the target against the caller's roster.
     */
    /** Approves or rejects one exact pending validated plan shown in the menu card. */
    record PlanDecision(long proposalId, boolean approve) implements ControlRequest {
        public PlanDecision {
            if (proposalId <= 0) throw new IllegalArgumentException("proposal id");
        }

        @Override
        public int operationId() {
            return 31;
        }
    }

    record Promote(CompanionId target) implements ControlRequest {
        public Promote {
            if (target == null) throw new IllegalArgumentException("target");
        }

        @Override
        public int operationId() {
            return 28;
        }
    }
}
