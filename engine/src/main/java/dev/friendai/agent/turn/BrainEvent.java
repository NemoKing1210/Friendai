package dev.friendai.agent.turn;

import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.features.conversation.AudienceOrigin;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.conversation.Audience;
import java.util.Optional;
import java.util.UUID;

/** Something the companion's brain should react to. Prompt lines are English, LLM-facing. */
public sealed interface BrainEvent {
    /** The line used by the debug log, without a role. */
    String toPromptLine();

    /** The line the model sees in a turn that acts for {@code speaker}. */
    default String toPromptLine(AccessLevel speaker) {
        return toPromptLine();
    }

    /** The suffix an event line gets when the agent layer has facts or a diagnosis to add. */
    private static String withExtra(String extra) {
        return extra == null || extra.isBlank() ? "" : " " + extra;
    }

    /** A bounded, single-line fact string safe to show the model in an event line. */
    private static String fact(String value, int limit) {
        if (value == null) {
            return "";
        }
        String text = value.replace('\n', ' ').replace('\r', ' ').strip().replaceAll("\\s{2,}", " ");
        return text.length() <= limit ? text : text.substring(0, limit);
    }

    private static String quoted(String value) {
        return value.isBlank() ? "" : " \"" + value + "\"";
    }

    private static String detailSuffix(String detail, String prefix) {
        return detail == null || detail.isBlank() ? "" : prefix + detail;
    }

    enum Source {
        CHAT,
        VOICE
    }

    record SkillOutcome(
            String outcomeId, dev.friendai.foundation.teaching.TeachingContext.OutcomeKind kind, String summary)
            implements BrainEvent {
        public SkillOutcome {
            if (outcomeId == null || outcomeId.length() > 120 || kind == null)
                throw new IllegalArgumentException("Invalid outcome.");
            summary = summary == null ? "" : summary.substring(0, Math.min(summary.length(), 512));
        }

        @Override
        public String toPromptLine() {
            return "[event] completed work outcome: " + kind + ": " + summary
                    + ". If a reusable procedure was learned, manage_skill may save it. Personal facts belong in remember. "
                    + "Do not create another goal or shift just to teach yourself. Otherwise reply [silent].";
        }
    }

    /** A stalled plan the owner or an adapter asks the planner to repair; the plan keeps its id and completed work. */
    record Replan(long planId, String reason) implements BrainEvent {
        public Replan {
            if (planId <= 0) throw new IllegalArgumentException("a replan needs a plan id");
            reason = reason == null ? "" : reason.strip();
            if (reason.length() > 200) reason = reason.substring(0, 200);
        }

        @Override
        public String toPromptLine() {
            return "[event] the unfinished work stalled" + (reason.isBlank() ? "" : ": " + reason)
                    + ". Keep what is already done and change only what remains.";
        }
    }

    /**
     * @param referent what the speaker pointed at when the line was accepted, or empty when nothing was captured
     */
    /**
     * @param conversationOnly a group greeting or status question: answer in words only, never call a tool for it
     */
    record PlayerSaid(
            UUID playerUuid,
            String playerName,
            String text,
            Source source,
            Audience audience,
            Optional<UtteranceReferent> referent,
            boolean conversationOnly)
            implements BrainEvent {
        public PlayerSaid {
            audience = audience == null ? AudienceOrigin.of(source == Source.VOICE) : audience;
            referent = referent == null ? Optional.empty() : referent;
        }

        /** Keeps the historical constructors working: typed chat is public and voice is private. */
        public PlayerSaid(UUID playerUuid, String playerName, String text, Source source) {
            this(
                    playerUuid,
                    playerName,
                    text,
                    source,
                    AudienceOrigin.of(source == Source.VOICE),
                    Optional.empty(),
                    false);
        }

        public PlayerSaid(UUID playerUuid, String playerName, String text, Source source, Audience audience) {
            this(playerUuid, playerName, text, source, audience, Optional.empty(), false);
        }

        public PlayerSaid(
                UUID playerUuid,
                String playerName,
                String text,
                Source source,
                Audience audience,
                UtteranceReferent referent) {
            this(playerUuid, playerName, text, source, audience, Optional.ofNullable(referent), false);
        }

        public PlayerSaid(
                UUID playerUuid,
                String playerName,
                String text,
                Source source,
                Audience audience,
                Optional<UtteranceReferent> referent) {
            this(playerUuid, playerName, text, source, audience, referent, false);
        }

        public PlayerSaid(
                UUID playerUuid,
                String playerName,
                String text,
                Source source,
                Audience audience,
                UtteranceReferent referent,
                boolean conversationOnly) {
            this(playerUuid, playerName, text, source, audience, Optional.ofNullable(referent), conversationOnly);
        }

        @Override
        public String toPromptLine() {
            String who = source == Source.VOICE ? playerName + ", by voice" : playerName;
            return "[" + who + "]: " + text;
        }

        @Override
        public String toPromptLine(AccessLevel speaker) {
            String who = playerName + " (" + speaker.label() + ")" + (source == Source.VOICE ? ", by voice" : "");
            return "[" + who + "]: " + text;
        }
    }

    /** @param extra verified facts and diagnosis appended to the line, or empty */
    record TaskFinished(
            int taskId,
            long planId,
            long goalId,
            String toolName,
            TaskDisposition disposition,
            String summary,
            String extra,
            Optional<TaskWorkResult> workResult)
            implements BrainEvent {
        public TaskFinished {
            disposition = disposition == null ? TaskDisposition.FAILED : disposition;
            workResult = workResult == null ? Optional.empty() : workResult;
        }

        public TaskFinished(
                int taskId,
                long planId,
                long goalId,
                String toolName,
                boolean success,
                String summary,
                String extra,
                Optional<TaskWorkResult> workResult) {
            this(
                    taskId,
                    planId,
                    goalId,
                    toolName,
                    success ? TaskDisposition.SUCCESS : TaskDisposition.FAILED,
                    summary,
                    extra,
                    workResult);
        }

        public TaskFinished(
                int taskId, long planId, long goalId, String toolName, boolean success, String summary, String extra) {
            this(taskId, planId, goalId, toolName, success, summary, extra, Optional.empty());
        }

        public TaskFinished(int taskId, String toolName, boolean success, String summary, String extra) {
            this(taskId, 0, 0, toolName, success, summary, extra, Optional.empty());
        }

        public TaskFinished(int taskId, String toolName, boolean success, String summary) {
            this(taskId, 0, 0, toolName, success, summary, "", Optional.empty());
        }

        public boolean success() {
            return disposition == TaskDisposition.SUCCESS;
        }

        @Override
        public String toPromptLine() {
            // The correlation is what lets the next turn connect this result to the goal it was meant to prove.
            String about = goalId > 0 ? " (goal #" + goalId + ")" : "";
            return "[event] task #" + taskId + " " + toolName + " " + disposition.promptVerb() + ": " + summary
                    + about + withExtra(extra)
                    + workResult.map(result -> " " + result.compact()).orElse("");
        }
    }

    record TaskCancelled(int taskId, String toolName, String reason) implements BrainEvent {
        @Override
        public String toPromptLine() {
            return "[event] task #" + taskId + " " + toolName + " cancelled: " + reason;
        }
    }

    record PlanFinished(
            long planId,
            String goal,
            TaskDisposition disposition,
            String summary,
            String extra,
            Optional<TaskWorkResult> workResult)
            implements BrainEvent {
        public PlanFinished(long planId, String goal, boolean success, String summary) {
            this(planId, goal, success ? TaskDisposition.SUCCESS : TaskDisposition.FAILED, summary, "");
        }

        public PlanFinished(long planId, String goal, boolean success, String summary, String extra) {
            this(planId, goal, success ? TaskDisposition.SUCCESS : TaskDisposition.FAILED, summary, extra);
        }

        public PlanFinished(long planId, String goal, TaskDisposition disposition, String summary) {
            this(planId, goal, disposition, summary, "");
        }

        public PlanFinished(long planId, String goal, TaskDisposition disposition, String summary, String extra) {
            this(planId, goal, disposition, summary, extra, Optional.empty());
        }

        public PlanFinished {
            disposition = disposition == null ? TaskDisposition.FAILED : disposition;
            extra = extra == null ? "" : extra;
            workResult = workResult == null ? Optional.empty() : workResult;
        }

        public boolean success() {
            return disposition == TaskDisposition.SUCCESS;
        }

        @Override
        public String toPromptLine() {
            return "[event] work on \"" + goal + "\" " + disposition.promptVerb() + ": " + summary
                    + withExtra(extra)
                    + workResult.map(result -> " " + result.compact()).orElse("");
        }
    }

    record PlanBlocked(
            long planId,
            String goal,
            long jobId,
            String toolName,
            String reason,
            int remaining,
            boolean remainingExact,
            String extra,
            Optional<TaskWorkResult> workResult)
            implements BrainEvent {
        public PlanBlocked(long planId, String goal, long jobId, String toolName, String reason, int remaining) {
            this(planId, goal, jobId, toolName, reason, remaining, true, "");
        }

        public PlanBlocked(
                long planId, String goal, long jobId, String toolName, String reason, int remaining, String extra) {
            this(planId, goal, jobId, toolName, reason, remaining, true, extra);
        }

        public PlanBlocked(
                long planId,
                String goal,
                long jobId,
                String toolName,
                String reason,
                int remaining,
                boolean remainingExact,
                String extra) {
            this(planId, goal, jobId, toolName, reason, remaining, remainingExact, extra, Optional.empty());
        }

        public PlanBlocked {
            extra = extra == null ? "" : extra;
            workResult = workResult == null ? Optional.empty() : workResult;
        }

        /** The same blocker, carrying what the failed step measured before it stopped. */
        public PlanBlocked withWorkResult(Optional<TaskWorkResult> result) {
            return new PlanBlocked(
                    planId,
                    goal,
                    jobId,
                    toolName,
                    reason,
                    remaining,
                    remainingExact,
                    extra,
                    result == null ? Optional.empty() : result);
        }

        @Override
        public String toPromptLine() {
            return "[event] work on \"" + goal + "\" stopped at " + toolName + ": " + reason + "; "
                    + dev.friendai.execution.queue.QueueText.remainingSteps(remaining, remainingExact)
                    + ". Internal next step: read the current queue, fix the cause, then use queue_edit action=retry"
                    + " or action=update on the stopped step."
                    + withExtra(extra)
                    + workResult.map(work -> " " + work.compact()).orElse("");
        }
    }

    /**
     * A planner answer for an owner request whose turn ended after the acknowledgement, so the owner heard the
     * reply before the planner returned. The note is an internal instruction the model answers from in its own
     * words; the follow-up turn never quotes it.
     */
    record PlanFollowUp(String note, Audience audience, String playerName, boolean readOnly) implements BrainEvent {
        static final int MAX_NOTE = 65_536;
        static final int MAX_NAME = 64;

        public PlanFollowUp(String note) {
            this(note, Audience.NEARBY, "", false);
        }

        public PlanFollowUp(String note, Audience audience, String playerName) {
            this(note, audience, playerName, false);
        }

        public PlanFollowUp {
            note = note == null ? "" : note.strip();
            if (note.length() > MAX_NOTE) note = note.substring(0, MAX_NOTE);
            audience = audience == null ? Audience.NEARBY : audience;
            playerName = fact(playerName, MAX_NAME);
        }

        @Override
        public String toPromptLine() {
            return "[event] Internal instruction (never quote or mention it to the player): " + note;
        }
    }

    /**
     * The queue is idle but the goal is not finished: a nudge to continue or to say what blocks it. Blocked team
     * facts name the teammate and item that still hold the goal open, and the possession flag asks the turn to see
     * what the owner holds.
     */
    record GoalTick(String goal, java.util.List<String> unmet, java.util.List<String> blocked, boolean checkPossession)
            implements BrainEvent {
        static final int MAX_BLOCKERS = 4;
        static final int MAX_BLOCKER_CHARS = 180;

        public GoalTick(String goal, java.util.List<String> unmet) {
            this(goal, unmet, java.util.List.of(), false);
        }

        public GoalTick(String goal, java.util.List<String> unmet, java.util.List<String> blocked) {
            this(goal, unmet, blocked, false);
        }

        public GoalTick {
            unmet = java.util.List.copyOf(unmet);
            java.util.List<String> clean = new java.util.ArrayList<>();
            if (blocked != null) {
                for (String line : blocked) {
                    String bounded = fact(line, MAX_BLOCKER_CHARS);
                    if (!bounded.isBlank() && clean.size() < MAX_BLOCKERS) {
                        clean.add(bounded);
                    }
                }
            }
            blocked = java.util.List.copyOf(clean);
        }

        @Override
        public String toPromptLine() {
            String state = unmet.isEmpty()
                    ? "nothing is confirmed missing, check whether it is done"
                    : "not yet done: " + String.join("; ", unmet);
            String team = blocked.isEmpty()
                    ? ""
                    : "; team not done: " + String.join("; ", blocked) + " (use team_status to check the team)";
            String held = checkPossession ? "; check your owner's inventory" : "";
            return "[event] your goal \"" + goal + "\" is still open; " + state + team + held
                    + "; nothing is running for it now. Pick it up, or tell your owner in one plain sentence what you"
                    + " need from them. If you already told them, reply exactly [silent].";
        }
    }

    /** An autonomous companion with nothing to do: it may ask its owner what is next, but must not act on its own. */
    record IdleNudge() implements BrainEvent {
        @Override
        public String toPromptLine() {
            return "[event] you have no goal and nothing queued. If something useful comes to mind, ask your owner "
                    + "one short question about what to do next; do not start any work without an answer, and if "
                    + "there is nothing worth asking reply exactly [silent].";
        }
    }

    /**
     * Free time: the companion may choose its own next activity. The director answers with one
     * {@code choose_activity} call; the planner then turns the choice into a low-priority plan.
     *
     * @param agenda the needs, most urgent first, already rendered as lines
     * @param ladder the development line
     * @param recent the last shifts, newest first
     * @param wish the owner's hint, or empty
     */
    record FreeTimeShift(
            java.util.List<String> agenda,
            String ladder,
            java.util.List<String> recent,
            java.util.List<String> lessons,
            String wish,
            String development,
            String preference)
            implements BrainEvent {
        public FreeTimeShift {
            agenda = java.util.List.copyOf(agenda);
            recent = java.util.List.copyOf(recent);
            lessons = java.util.List.copyOf(lessons);
            ladder = ladder == null ? "" : ladder;
            wish = wish == null ? "" : wish;
            development = development == null ? "" : development;
            preference = preference == null ? "" : preference;
        }

        public FreeTimeShift(
                java.util.List<String> agenda,
                String ladder,
                java.util.List<String> recent,
                java.util.List<String> lessons,
                String wish,
                String development) {
            this(agenda, ladder, recent, lessons, wish, development, "");
        }

        public FreeTimeShift(
                java.util.List<String> agenda,
                String ladder,
                java.util.List<String> recent,
                java.util.List<String> lessons,
                String wish) {
            this(agenda, ladder, recent, lessons, wish, "", "");
        }

        @Override
        public String toPromptLine() {
            return toPromptLine(true);
        }

        /**
         * The event line for a turn that still has a pending choice, or one whose choice already settled. A stale
         * event must not ask the model to choose again while a shift is running; it says plainly that nothing waits.
         */
        public String toPromptLine(boolean choicePending) {
            StringBuilder sb = new StringBuilder(
                    "[event] free time: you decide what to do next. Think several steps ahead: the development "
                            + "milestone and roadmap below show where you are headed, so choose the activity that "
                            + "advances the first incomplete step while the later steps stay reachable. Act like a "
                            + "survival player working for the base: keep the companion safe and fed, improve the gear, "
                            + "bring loot home.");
            sb.append("\nAgenda:");
            agenda.forEach(line -> sb.append('\n').append(line));
            if (!ladder.isBlank()) {
                sb.append('\n').append(ladder);
            }
            if (!development.isBlank()) {
                sb.append("\nDevelopment milestone: ").append(development);
            }
            if (!preference.isBlank()) {
                sb.append("\nOwner free-time preference: ")
                        .append(preference)
                        .append(
                                "; favor eligible work for it while keeping safety, owner orders and existing wishes first.");
            }
            section(sb, "Recent shifts:", recent);
            section(sb, "Lessons:", lessons);
            if (!wish.isBlank()) {
                sb.append("\nOwner wish: ").append(wish);
            }
            if (choicePending) {
                sb.append("\nCall choose_activity exactly once with one concrete activity and the agenda need it "
                        + "serves, or reply exactly [silent] if nothing is worth doing.");
            } else {
                sb.append("\nNo free-time activity is waiting to be chosen now: the shift already started or ended. "
                        + "Do not call choose_activity; reply exactly [silent].");
            }
            sb.append("\nFree time happens on its own: the owner is not a destination. Never walk to them, and do "
                    + "not put approaching or following the owner into the plan.");
            return sb.toString();
        }

        private static void section(StringBuilder sb, String title, java.util.List<String> lines) {
            if (!lines.isEmpty()) {
                sb.append('\n').append(title);
                lines.forEach(line -> sb.append("\n- ").append(line));
            }
        }
    }

    /**
     * An unprompted line the companion may say: what happened, a topic of its own, or both, with no tools and at most
     * one question. The owner can switch ambient speech off; a refusal is a switch, never a prompt hint.
     */
    record SocialOpening(
            Urgency urgency,
            java.util.List<String> happenings,
            String topic,
            boolean mayAsk,
            dev.friendai.features.social.OwnerConversation.Kind kind)
            implements BrainEvent {
        /** HIGH waits for the owner to be near and free; ORDINARY rides the cadence. */
        public enum Urgency {
            HIGH,
            ORDINARY
        }

        public SocialOpening {
            happenings = happenings == null ? java.util.List.of() : java.util.List.copyOf(happenings);
            topic = topic == null ? "" : topic;
        }

        /** The long-standing form without a casual kind; its prompt line stays exactly as before. */
        public SocialOpening(Urgency urgency, java.util.List<String> happenings, String topic, boolean mayAsk) {
            this(urgency, happenings, topic, mayAsk, null);
        }

        @Override
        public String toPromptLine() {
            StringBuilder line =
                    new StringBuilder("[event] social: say one short line to your owner, or reply exactly [silent]."
                            + " No tools, no task, no coordinates, no logs, task reports or diagnostics, never repeat"
                            + " yourself."
                            + " The happenings are grounded facts and the topic is a subject to raise; phrase them"
                            + " in your own words in your owner's language, add no event, place or shared experience"
                            + " they do not, and stay silent when they support nothing worth saying.");
            if (kind != null) {
                line.append(" Kind: ").append(kindClause(kind)).append('.');
            }
            if (!happenings.isEmpty()) {
                line.append(" Happenings:");
                for (String happening : happenings) {
                    line.append(' ').append(happening);
                    if (!happening.endsWith(".")) {
                        line.append('.');
                    }
                }
            }
            if (!topic.isBlank()) {
                line.append(" Topic: ").append(topic.strip()).append('.');
            }
            if (!mayAsk) {
                line.append(" Do not ask a question this time.");
            }
            return line.toString();
        }

        private static String kindClause(dev.friendai.features.social.OwnerConversation.Kind kind) {
            return switch (kind) {
                case SMALL_OBSERVATION -> "one small observation grounded only in the facts given here";
                case USEFUL_TIP -> "one short useful tip grounded only in the facts given here";
                case LIGHT_JOKE_OR_STORY ->
                    "one short light joke or playful line in your own words; invent no place or shared experience";
                case QUESTION -> "one short question; ask at most one";
                case CASUAL_REMARK -> "one short casual remark grounded only in the facts given here";
            };
        }
    }

    /**
     * A quiet-moment invitation to offer one small chore. The model phrases the question; the owner's yes or no is
     * resolved by the server's offer session, never by a promise the model makes on its own.
     */
    record ActivityOffer(String kind, String target) implements BrainEvent {
        public ActivityOffer {
            kind = fact(kind, 40);
            target = fact(target, 120);
            if (kind.isBlank()) throw new IllegalArgumentException("an activity offer needs a kind");
        }

        @Override
        public String toPromptLine() {
            String what = kind.replace('_', ' ');
            return "[event] quiet moment: your owner is nearby and free. You may offer in one short question to "
                    + what + (target.isBlank() ? "" : " (" + target + ")")
                    + " if they would like you to do it. Ask yes or no in your own words and wait for their answer;"
                    + " do not start any work now and do not call tools. Reply exactly [silent] if you would rather"
                    + " not offer it.";
        }
    }

    /** A received crew line. Only a question can open a turn; an answer is a terminal observation. */
    record TeammateSaid(
            CompanionId senderId,
            String senderName,
            String text,
            long tick,
            boolean expectsReply,
            java.util.List<String> priorLines,
            boolean answersQuestion)
            implements BrainEvent {
        public static final int MAX_TEXT = 200;
        public static final int MAX_PRIOR_LINES = 6;
        public static final int MAX_PRIOR_CHARS = 600;

        public TeammateSaid(
                CompanionId senderId,
                String senderName,
                String text,
                long tick,
                boolean expectsReply,
                java.util.List<String> priorLines) {
            this(senderId, senderName, text, tick, expectsReply, priorLines, false);
        }

        public TeammateSaid(CompanionId senderId, String senderName, String text, long tick) {
            this(senderId, senderName, text, tick, false, java.util.List.of());
        }

        public TeammateSaid(CompanionId senderId, String senderName, String text, long tick, boolean expectsReply) {
            this(senderId, senderName, text, tick, expectsReply, java.util.List.of());
        }

        public TeammateSaid {
            if (senderId == null) throw new IllegalArgumentException("a teammate message needs a sender");
            senderName = senderName == null || senderName.isBlank() ? "a teammate" : senderName.strip();
            text = text == null ? "" : text.strip();
            if (text.isEmpty()) throw new IllegalArgumentException("a teammate message cannot be empty");
            text = dev.friendai.agent.coordination.TeammateText.clip(text, MAX_TEXT);
            priorLines = priorLines == null ? java.util.List.of() : java.util.List.copyOf(priorLines);
        }

        @Override
        public String toPromptLine() {
            // The model must be able to tell an answer to its own question from an unprompted remark: only the answer
            // is offered as grounded context the asker can act on after verifying it.
            String verb = expectsReply ? " asks: " : answersQuestion ? " answers: " : " says: ";
            return "[event] teammate " + senderName + verb + text;
        }
    }

    /**
     * The leader handed this companion one queued task or its share of a crew order. The worker answers once in its
     * own words through tell_teammate, or the brain falls back to the localized acknowledgement when the turn ends
     * without a line. It never grants general authority to accept owner orders.
     */
    record AssignmentGiven(CompanionId fromId, String fromName, String summary) implements BrainEvent {
        public static final int MAX_SUMMARY = 200;

        public AssignmentGiven {
            if (fromId == null) throw new IllegalArgumentException("an assignment needs its leader");
            fromName = fromName == null || fromName.isBlank() ? "your leader" : fromName.strip();
            summary = summary == null ? "" : summary.strip();
            if (summary.isEmpty()) summary = "a queued task";
            summary = dev.friendai.agent.coordination.TeammateText.clip(summary, MAX_SUMMARY);
        }

        @Override
        public String toPromptLine() {
            return "[event] your leader " + fromName + " assigned you " + summary
                    + ". Answer them once with tell_teammate and expects_reply=false, accepting briefly or saying you"
                    + " cannot take it. Do not ask questions or start other work.";
        }
    }

    /** A nearby, available teammate may be approached with one short social line. */
    record TeammateOpening(CompanionId targetId, String targetName, String topic) implements BrainEvent {
        public TeammateOpening {
            java.util.Objects.requireNonNull(targetId);
            targetName = targetName == null || targetName.isBlank() ? "a teammate" : targetName.strip();
            topic = topic == null ? "" : topic.strip();
            topic = dev.friendai.agent.coordination.TeammateText.clip(topic, TeammateSaid.MAX_TEXT);
        }

        @Override
        public String toPromptLine() {
            return "[event] a chance to talk to teammate " + targetName
                    + (topic.isEmpty() ? "" : ". Subject to raise in your own words: " + topic);
        }
    }

    /** Something the companion noticed in the world, like a furnace finishing. Belongs to the owner. */
    record WorldNotice(String text) implements BrainEvent {
        @Override
        public String toPromptLine() {
            return "[event] " + text;
        }
    }

    /**
     * A grounded autonomous report: free time or a routine changed state, and the owner may hear about it in the
     * companion's own words. Only the facts travel here; the model writes any line.
     */
    record AutonomyNotice(Kind kind, String subject, String detail) implements BrainEvent {
        public enum Kind {
            FREE_TIME_STARTED,
            WISH_REFUSED,
            ROUTINE_EXHAUSTED,
            ROUTINE_PAUSED,
            ROUTINE_DONE,
            ROUTINE_FAILED,
            ROUTINE_INTERRUPTED,
            SHIFT_FAILED
        }

        public AutonomyNotice {
            if (kind == null) throw new IllegalArgumentException("an autonomy notice needs a kind");
            subject = fact(subject, 80);
            detail = fact(detail, 200);
        }

        /** A failure or refused owner request stays speakable even when routine chatter is switched off. */
        public boolean important() {
            return switch (kind) {
                case WISH_REFUSED, ROUTINE_FAILED, ROUTINE_INTERRUPTED, SHIFT_FAILED -> true;
                default -> false;
            };
        }

        @Override
        public String toPromptLine() {
            return switch (kind) {
                case FREE_TIME_STARTED ->
                    "[event] free time has started: nothing from your owner is queued, so you may choose your own next"
                            + " activity. Say one short, natural line to your owner about starting on your own, or"
                            + " reply exactly [silent].";
                case WISH_REFUSED ->
                    "[event] the free-time activity your owner asked for could not be started"
                            + quoted(subject)
                            + detailSuffix(detail, " (")
                            + (detail.isBlank() ? "" : ")")
                            + ". Tell your owner in one plain sentence, in your own words, what got in the way, or"
                            + " reply exactly [silent].";
                case ROUTINE_EXHAUSTED ->
                    "[event] your routine"
                            + quoted(subject)
                            + " has finished all its planned runs and will not run again. Tell your owner in one"
                            + " short, natural line, or reply exactly [silent].";
                case ROUTINE_PAUSED ->
                    "[event] your routine"
                            + quoted(subject)
                            + " is paused because free time is off or initiative is passive. Tell your owner in one"
                            + " short, natural"
                            + " line, or reply exactly [silent].";
                case ROUTINE_DONE ->
                    "[event] your routine"
                            + quoted(subject)
                            + " finished its run"
                            + detailSuffix(detail, ": ")
                            + ". Tell your owner in one short, natural line what came of it, or reply exactly"
                            + " [silent].";
                case ROUTINE_FAILED ->
                    "[event] your routine"
                            + quoted(subject)
                            + " could not finish"
                            + detailSuffix(detail, ": ")
                            + ". Tell your owner in one plain sentence, in your own words, what went wrong, or"
                            + " reply exactly [silent].";
                case ROUTINE_INTERRUPTED ->
                    "[event] your routine"
                            + quoted(subject)
                            + " was interrupted"
                            + detailSuffix(detail, ": ")
                            + ". Tell your owner in one plain sentence what happened, or reply exactly [silent].";
                case SHIFT_FAILED ->
                    "[event] your free-time activity"
                            + quoted(subject)
                            + " could not finish"
                            + detailSuffix(detail, ": ")
                            + ". Tell your owner in one plain sentence, in your own words, what got in the way, or"
                            + " reply exactly [silent].";
            };
        }
    }

    /** Grounded facts saved while the owner was away, offered together when they return. */
    record AwayReport(java.util.List<String> facts) implements BrainEvent {
        public static final int MAX_FACTS = 8;

        public AwayReport {
            java.util.List<String> cleaned = new java.util.ArrayList<>();
            if (facts != null) {
                for (String fact : facts) {
                    String bounded = fact(fact, 200);
                    if (!bounded.isBlank() && cleaned.size() < MAX_FACTS) {
                        cleaned.add(bounded);
                    }
                }
            }
            facts = java.util.List.copyOf(cleaned);
        }

        @Override
        public String toPromptLine() {
            StringBuilder line = new StringBuilder(
                    "[event] your owner was away; these grounded facts happened while" + " they were gone:");
            for (String entry : facts) {
                line.append("\n- ").append(entry);
            }
            return line.append("\nTell your owner the important ones in one short, natural line or two, in your own"
                            + " words, or reply exactly [silent].")
                    .toString();
        }
    }

    /** A crew-order state the companion may announce to the owner or its named teammate in its own words. */
    record TeamNotice(Kind kind, String subject, String detail) implements BrainEvent {
        public enum Kind {
            CREW_ORDER_STARTED,
            ASSIGNMENT_REQUESTED
        }

        public TeamNotice {
            if (kind == null) throw new IllegalArgumentException("a team notice needs a kind");
            subject = fact(subject, 80);
            detail = fact(detail, 120);
        }

        @Override
        public String toPromptLine() {
            return switch (kind) {
                case CREW_ORDER_STARTED ->
                    "[event] your crew order has started: work: "
                            + subject
                            + detailSuffix(detail, " (")
                            + (detail.isBlank() ? "" : ")")
                            + ". Tell your owner and crew in one short, natural sentence that you are taking on the"
                            + " order, or reply exactly [silent].";
                case ASSIGNMENT_REQUESTED ->
                    "[event] you are handing teammate "
                            + subject
                            + " their part of the work"
                            + detailSuffix(detail, ": ")
                            + ". Tell them in one short, natural line, in your own words, what you want them to do, or"
                            + " reply exactly [silent].";
            };
        }
    }
}
