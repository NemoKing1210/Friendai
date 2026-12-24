package dev.friendai.server.agent.chat;

import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.PendingClarifications;
import dev.friendai.features.conversation.AddressDetector;
import dev.friendai.features.conversation.AudienceOrigin;
import dev.friendai.features.conversation.CompanionPicker;
import dev.friendai.features.conversation.ConfirmationMatcher;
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
 * Shared chat and voice resolution: explicit address, live focus and pending replies, then selection by crosshair
 * or proximity. Crew lines are handed to {@link TeamOrdersHandler}; this class returns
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
            boolean byDefaultName,
            String selection,
            String refusal,
            String focus) {
        public Result {
            reason = reason == null ? CompanionPicker.Reason.NO_MATCH : reason;
            selection = selection == null ? "" : selection;
            refusal = refusal == null ? "" : refusal;
            focus = focus == null ? "" : focus;
        }

        /** The long-standing shape without selection metadata. */
        public Result(
                Outcome outcome,
                CompanionRouting.Candidate target,
                String heard,
                CompanionPicker.Reason reason,
                boolean byDefaultName) {
            this(outcome, target, heard, reason, byDefaultName, "", "", "");
        }

        static Result nothing(boolean byDefaultName, String refusal, String focus) {
            return new Result(
                    Outcome.NOTHING, null, "", CompanionPicker.Reason.NO_MATCH, byDefaultName, "", refusal, focus);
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
            boolean listenAll,
            boolean clearInput) {
        Result result = resolveInternal(
                runtime, player, text, source, explicitName, byDefaultName, prefixed, listenAll, clearInput);
        logSelection(runtime, player, source, result);
        return result;
    }

    private static Result resolveInternal(
            ServerRuntime runtime,
            ServerPlayer player,
            String text,
            BrainEvent.Source source,
            String explicitName,
            boolean byDefaultName,
            boolean prefixed,
            boolean listenAll,
            boolean clearInput) {
        Audience audience = AudienceOrigin.of(source == BrainEvent.Source.VOICE);
        boolean named = explicitName != null && !explicitName.isBlank();
        if (!prefixed && !named && !byDefaultName) {
            TeamOrdersHandler.Intercept crew = TeamOrdersHandler.intercept(runtime, player, text, source, clearInput);
            if (crew != TeamOrdersHandler.Intercept.NOT_HANDLED) {
                Outcome outcome = crewOutcome(crew);
                String refusal =
                        outcome == Outcome.CREW_ACCEPTED ? "" : outcome.name().toLowerCase(java.util.Locale.ROOT);
                return new Result(outcome, null, text, CompanionPicker.Reason.NO_MATCH, false, "crew", refusal, "none");
            }
        }
        List<CompanionRouting.Candidate> candidates = CompanionRouting.candidates(runtime, player);
        var cfg = runtime.config();
        boolean openChat = source == BrainEvent.Source.CHAT && !prefixed && !named && !byDefaultName;
        boolean ownAddress =
                byDefaultName && runtime.companions().roster().roster().countedSlots(player.getUUID()) > 0;
        List<CompanionRouting.Candidate> selectable = ownAddress
                ? candidates.stream()
                        .filter(c -> c.owner().equals(player.getUUID()))
                        .toList()
                : candidates;
        List<CompanionPicker.Candidate> pure =
                selectable.stream().map(CompanionRouting.Candidate::pure).toList();
        boolean deliberate = prefixed || named || byDefaultName;
        ConversationFocus.Check focus =
                deliberate ? null : runtime.conversationFocus().check(runtime, player, audience, pure);
        boolean shortReply = !deliberate && PendingClarifications.isShortReply(text);
        List<CompanionId> holders =
                shortReply ? runtime.sessions().pendingQuestionHolders(player.getUUID(), audience, text) : List.of();
        CompanionId watched = named
                ? null
                : CompanionRouting.watchedId(
                        player,
                        openChat
                                ? selectable.stream()
                                        .filter(c -> c.owner().equals(player.getUUID()))
                                        .toList()
                                : selectable);
        ConversationPolicy.Decision decision = ConversationPolicy.decide(
                player.getUUID(),
                pure,
                cfg.chat.hearingRadius,
                cfg.chat.guestsEnabled,
                explicitName,
                false,
                false,
                focus,
                shortReply,
                shortReply && ConfirmationMatcher.startsWithAnswer(text),
                holders,
                watched);
        String focusState = focusState(focus);
        if (prefixed && decision.route() == ConversationPolicy.Route.NONE) {
            // A prefix selects the companion by crosshair/proximity even when chat listening is off; the policy
            // already tried watched/nearest, so nobody was reachable.
            return new Result(
                    Outcome.UNAVAILABLE_NAME, null, text, decision.reason(), false, "", "unavailable-name", focusState);
        }
        Result result;
        Map<CompanionId, CompanionRouting.Candidate> byId = candidates.stream()
                .collect(Collectors.toMap(CompanionRouting.Candidate::id, Function.identity(), (a, b) -> a));
        result = switch (decision.route()) {
            case EXPLICIT_INDIVIDUAL ->
                individual(
                        byId.get(decision.targets().getFirst()),
                        AddressDetector.stripLeadingName(explicitName, text),
                        false,
                        named ? "name" : "prefix",
                        focusState);
            case FOCUS_INDIVIDUAL ->
                individual(byId.get(decision.targets().getFirst()), text, byDefaultName, "focus", focusState);
            case PENDING_QUESTION ->
                individual(
                        byId.get(decision.targets().getFirst()), text, byDefaultName, "pending-question", focusState);
            case WATCHED, NEAREST -> {
                CompanionRouting.Candidate target = byId.get(decision.targets().getFirst());
                if (target == null) {
                    yield Result.nothing(byDefaultName, "no-recipient", focusState);
                }
                if (openChat) {
                    boolean aimedDuringConversation = decision.route() == ConversationPolicy.Route.WATCHED
                            && focus != null
                            && (focus.valid() || focus.status() == ConversationFocus.Status.RECIPIENT_GONE);
                    if (!target.owner().equals(player.getUUID()) || (!listenAll && !aimedDuringConversation)) {
                        yield Result.nothing(byDefaultName, "unaddressed-chat", focusState);
                    }
                }
                String selection = prefixed
                        ? "prefix"
                        : decision.route() == ConversationPolicy.Route.WATCHED ? "crosshair" : "proximity";
                yield individual(target, text, byDefaultName, selection, focusState);
            }
            case FOCUS_CREW -> {
                if (!clearInput) {
                    yield new Result(
                            Outcome.CLARIFY_GROUP,
                            null,
                            text,
                            CompanionPicker.Reason.NO_MATCH,
                            byDefaultName,
                            "crew",
                            "group-clarify",
                            focusState);
                }
                List<CompanionRouting.Candidate> crew = new ArrayList<>();
                for (CompanionId id : decision.targets()) {
                    CompanionRouting.Candidate candidate = byId.get(id);
                    if (candidate != null) crew.add(candidate);
                }
                TeamOrdersHandler.Intercept inheriting =
                        TeamOrdersHandler.continueCrew(runtime, player, text, source, crew);
                Outcome outcome = inheriting == TeamOrdersHandler.Intercept.NOT_HANDLED
                        ? Outcome.NOTHING
                        : crewOutcome(inheriting);
                yield new Result(
                        outcome,
                        null,
                        text,
                        CompanionPicker.Reason.NO_MATCH,
                        byDefaultName,
                        "crew",
                        outcome == Outcome.CREW_ACCEPTED ? "" : outcome.name().toLowerCase(java.util.Locale.ROOT),
                        focusState);
            }
            case CLARIFY_GROUP ->
                new Result(
                        Outcome.CLARIFY_GROUP,
                        null,
                        text,
                        CompanionPicker.Reason.NO_MATCH,
                        byDefaultName,
                        "",
                        "group-clarify",
                        focusState);
            case CLARIFY_FOCUS ->
                new Result(
                        Outcome.CLARIFY_FOCUS,
                        null,
                        text,
                        CompanionPicker.Reason.NO_MATCH,
                        byDefaultName,
                        "",
                        "focus-lost",
                        focusState);
            case CREW -> {
                // Crew addressed was already intercepted above; this path is unreachable without the crew flag.
                yield Result.nothing(byDefaultName, "no-recipient", focusState);
            }
            case NONE -> {
                if (named) {
                    boolean ambiguous = decision.reason() == CompanionPicker.Reason.AMBIGUOUS;
                    yield new Result(
                            ambiguous ? Outcome.AMBIGUOUS_NAME : Outcome.UNAVAILABLE_NAME,
                            null,
                            text,
                            decision.reason(),
                            false,
                            "",
                            ambiguous ? "ambiguous-name" : "unavailable-name",
                            focusState);
                }
                yield Result.nothing(byDefaultName, openChat ? "unaddressed-chat" : "no-recipient", focusState);
            }
        };
        return result;
    }

    private static String focusState(ConversationFocus.Check focus) {
        if (focus == null) return "none";
        return switch (focus.status()) {
            case VALID -> focus.crew() ? "crew" : "valid";
            case EXPIRED -> "expired";
            case DIMENSION_CHANGED -> "dimension-changed";
            case RECIPIENT_GONE -> "recipient-gone";
            case NONE -> "none";
        };
    }

    private static void logSelection(
            ServerRuntime runtime, ServerPlayer player, BrainEvent.Source source, Result result) {
        if (runtime == null || player == null || result == null || runtime.sessions() == null) return;
        String channel = source == BrainEvent.Source.VOICE ? "voice" : "chat";
        Map<String, String> data = new java.util.LinkedHashMap<>();
        data.put("channel", channel);
        data.put("outcome", result.outcome().name().toLowerCase(java.util.Locale.ROOT));
        if (!result.selection().isBlank()) data.put("selection", result.selection());
        if (!result.refusal().isBlank()) data.put("refusal", result.refusal());
        data.put("reason", result.reason().name().toLowerCase(java.util.Locale.ROOT));
        if (!result.focus().isBlank()) data.put("focus", result.focus());
        String recipient = result.target() == null ? "" : result.target().id().toString();
        if (!recipient.isEmpty()) data.put("recipient", recipient);
        String message = "companion select channel=" + channel + " outcome=" + data.get("outcome")
                + (result.selection().isBlank() ? "" : " selection=" + result.selection())
                + (result.refusal().isBlank() ? "" : " refusal=" + result.refusal())
                + (result.focus().isBlank() ? "" : " focus=" + result.focus())
                + " reason=" + data.get("reason")
                + (recipient.isEmpty() ? "" : " recipient=" + recipient);
        runtime.sessions()
                .debug()
                .pipeline()
                .emit(new dev.friendai.foundation.diagnostics.LogRecord(
                        0L,
                        0L,
                        dev.friendai.foundation.diagnostics.LogLevel.INFO,
                        dev.friendai.foundation.diagnostics.LogCategory.BRAIN,
                        dev.friendai.foundation.diagnostics.LogKind.PLANNER,
                        dev.friendai.foundation.diagnostics.LogEvents.COMPANION_SELECT,
                        player.getUUID(),
                        result.target() == null
                                ? null
                                : result.target().companion().getUUID(),
                        "",
                        0L,
                        0L,
                        0L,
                        0L,
                        "",
                        0L,
                        -1L,
                        message,
                        data,
                        null));
    }

    private static Outcome crewOutcome(TeamOrdersHandler.Intercept result) {
        return switch (result) {
            case ACCEPTED -> Outcome.CREW_ACCEPTED;
            case REFUSED -> Outcome.CREW_REFUSED;
            case CLARIFY -> Outcome.CREW_CLARIFY;
            case NOT_HANDLED -> Outcome.NOTHING;
        };
    }

    private static Result individual(
            CompanionRouting.Candidate target,
            String heard,
            boolean byDefaultName,
            String selection,
            String focusState) {
        if (target == null) return Result.nothing(byDefaultName, "no-recipient", focusState);
        return new Result(
                Outcome.INDIVIDUAL,
                target,
                heard,
                CompanionPicker.Reason.PICKED,
                byDefaultName,
                selection,
                "",
                focusState);
    }
}
