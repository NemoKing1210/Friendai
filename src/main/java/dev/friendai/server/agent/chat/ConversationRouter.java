package dev.friendai.server.agent.chat;

import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.PendingClarifications;
import dev.friendai.features.conversation.AudienceOrigin;
import dev.friendai.features.conversation.CompanionPicker;
import dev.friendai.features.conversation.ConversationFocus;
import dev.friendai.features.conversation.ConversationPolicy;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import net.minecraft.server.level.ServerPlayer;

/**
 * Shared chat and voice resolution: explicit name, crew address, stored conversation focus, pending question
 * holder, then open-conversation selection. Crew lines are handed to {@link TeamOrdersHandler}; this class returns
 * the chosen individual companion for the channel handler to deliver.
 */
public final class ConversationRouter {

    /** What resolving one line decided, so each channel can acknowledge or deliver it. */
    public enum Outcome {
        /** Deliver to one companion; the caller runs its channel checks and records the accepted turn. */
        INDIVIDUAL,
        /** The crew handler consumed the line and reported the outcome itself. */
        CREW_ACCEPTED,
        CREW_REFUSED,
        CREW_CLARIFY,
        /** An ambiguous group address or plural form asks one short clarification. */
        CLARIFY_GROUP,
        /** The focused recipient is gone/out of hearing or the dimension changed; ask who should answer. */
        CLARIFY_FOCUS,
        /** An explicit companion name matched more than one reachable body. */
        AMBIGUOUS_NAME,
        /** An explicit companion name matched nobody reachable. */
        UNAVAILABLE_NAME,
        /** Nothing should hear the line (an unaddressed chat line with listening off, or nobody in earshot). */
        NOTHING
    }

    public record Result(
            Outcome outcome,
            CompanionRouting.Candidate target,
            String heard,
            CompanionPicker.Reason reason,
            boolean byDefaultName) {
        public Result {
            reason = reason == null ? CompanionPicker.Reason.NO_MATCH : reason;
        }

        static Result nothing(boolean byDefaultName) {
            return new Result(Outcome.NOTHING, null, "", CompanionPicker.Reason.NO_MATCH, byDefaultName);
        }
    }

    private ConversationRouter() {}

    /**
     * Resolves and, for crew lines, delivers one player line.
     *
     * @param explicitName a non-blank individual companion name, already stripped of the configured crew name
     * @param byDefaultName whether the line opened with the configured crew name
     * @param prefixed whether typed chat used the chat prefix (a deliberate selection of the companion)
     * @param listenAll whether an unaddressed typed chat line may open a conversation at all
     */
    public static Result resolve(
            ServerRuntime runtime,
            ServerPlayer player,
            String text,
            BrainEvent.Source source,
            String explicitName,
            boolean byDefaultName,
            boolean prefixed,
            boolean listenAll) {
        Audience audience = AudienceOrigin.of(source == BrainEvent.Source.VOICE);
        boolean named = explicitName != null && !explicitName.isBlank();
        if (!prefixed && !named && !byDefaultName) {
            TeamOrdersHandler.Intercept crew = TeamOrdersHandler.intercept(runtime, player, text, source);
            if (crew != TeamOrdersHandler.Intercept.NOT_HANDLED) {
                return new Result(crewOutcome(crew), null, text, CompanionPicker.Reason.NO_MATCH, false);
            }
        }
        List<CompanionRouting.Candidate> candidates = CompanionRouting.candidates(runtime, player);
        List<CompanionPicker.Candidate> pure =
                candidates.stream().map(CompanionRouting.Candidate::pure).toList();
        var cfg = runtime.config();
        ConversationFocus.Check focus = runtime.conversationFocus().check(runtime, player, audience);
        boolean shortReply = PendingClarifications.isShortReply(text);
        List<CompanionId> holders =
                shortReply ? runtime.sessions().pendingQuestionHolders(player.getUUID(), audience) : List.of();
        CompanionId watched = CompanionRouting.watchedId(player, candidates);
        ConversationPolicy.Decision decision = ConversationPolicy.decide(
                player.getUUID(),
                pure,
                cfg.chat.hearingRadius,
                cfg.chat.guestsEnabled,
                prefixed ? "" : (named ? explicitName : ""),
                false,
                false,
                prefixed ? new ConversationFocus.Check(ConversationFocus.Status.NONE, false, List.of()) : focus,
                shortReply,
                holders,
                watched);
        if (prefixed && decision.route() == ConversationPolicy.Route.NONE) {
            // A prefix selects the companion by crosshair/proximity even when chat listening is off; the policy
            // already tried watched/nearest, so nobody was reachable.
            return new Result(Outcome.UNAVAILABLE_NAME, null, text, decision.reason(), false);
        }
        Map<CompanionId, CompanionRouting.Candidate> byId = candidates.stream()
                .collect(Collectors.toMap(CompanionRouting.Candidate::id, Function.identity(), (a, b) -> a));
        return switch (decision.route()) {
            case EXPLICIT_INDIVIDUAL ->
                individual(
                        byId.get(decision.targets().getFirst()),
                        CompanionRouting.stripLeadingName(explicitName, text),
                        false);
            case FOCUS_INDIVIDUAL, PENDING_QUESTION ->
                individual(byId.get(decision.targets().getFirst()), text, byDefaultName);
            case WATCHED, NEAREST -> {
                CompanionRouting.Candidate target = byId.get(decision.targets().getFirst());
                if (target == null) {
                    yield Result.nothing(byDefaultName);
                }
                if (source == BrainEvent.Source.CHAT && !prefixed && !named) {
                    // Unaddressed typed chat keeps its gate: only the speaker's own companion hears it; the
                    // configured crew name opens it without listenAll, any other unaddressed line needs listenAll.
                    if (!target.owner().equals(player.getUUID()) || (!byDefaultName && !listenAll)) {
                        yield Result.nothing(byDefaultName);
                    }
                }
                yield individual(target, text, byDefaultName);
            }
            case FOCUS_CREW -> {
                List<CompanionRouting.Candidate> crew = new ArrayList<>();
                for (CompanionId id : decision.targets()) {
                    CompanionRouting.Candidate candidate = byId.get(id);
                    if (candidate != null) crew.add(candidate);
                }
                TeamOrdersHandler.Intercept result =
                        TeamOrdersHandler.continueCrew(runtime, player, text, source, crew);
                yield new Result(
                        result == TeamOrdersHandler.Intercept.NOT_HANDLED ? Outcome.NOTHING : crewOutcome(result),
                        null,
                        text,
                        CompanionPicker.Reason.NO_MATCH,
                        byDefaultName);
            }
            case CLARIFY_GROUP ->
                new Result(Outcome.CLARIFY_GROUP, null, text, CompanionPicker.Reason.NO_MATCH, byDefaultName);
            case CLARIFY_FOCUS ->
                new Result(Outcome.CLARIFY_FOCUS, null, text, CompanionPicker.Reason.NO_MATCH, byDefaultName);
            case CREW -> {
                // Crew addressed was already intercepted above; this path is unreachable without the crew flag.
                yield Result.nothing(byDefaultName);
            }
            case NONE -> {
                if (named) {
                    yield new Result(
                            decision.reason() == CompanionPicker.Reason.AMBIGUOUS
                                    ? Outcome.AMBIGUOUS_NAME
                                    : Outcome.UNAVAILABLE_NAME,
                            null,
                            text,
                            decision.reason(),
                            false);
                }
                yield Result.nothing(byDefaultName);
            }
        };
    }

    private static Outcome crewOutcome(TeamOrdersHandler.Intercept result) {
        return switch (result) {
            case ACCEPTED -> Outcome.CREW_ACCEPTED;
            case REFUSED -> Outcome.CREW_REFUSED;
            case CLARIFY -> Outcome.CREW_CLARIFY;
            case NOT_HANDLED -> Outcome.NOTHING;
        };
    }

    private static Result individual(CompanionRouting.Candidate target, String heard, boolean byDefaultName) {
        if (target == null) return Result.nothing(byDefaultName);
        return new Result(Outcome.INDIVIDUAL, target, heard, CompanionPicker.Reason.PICKED, byDefaultName);
    }
}
