package dev.friendai.server.agent.chat;

import com.google.gson.JsonObject;
import dev.friendai.agent.chat.FollowOrders;
import dev.friendai.agent.chat.TeamOrders;
import dev.friendai.agent.chat.TeamWorkload;
import dev.friendai.agent.coordination.TeamAssignment;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.common.Components;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.conversation.AddressDetector;
import dev.friendai.features.conversation.AudienceOrigin;
import dev.friendai.features.conversation.CompanionPicker;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * One authenticated input the owner addresses to the whole crew.
 *
 * <p>A team order is claimed only by an explicit crew address ("everyone", "team", "all of you"), runs under the
 * original caller's authority, and reaches only the owner's own loaded bodies that can hear the speaker - never
 * another owner's companion and never a body standing in another dimension. A line naming one companion inside the
 * crew address still reaches that companion.
 *
 * <p>Natural group greetings and plural questions are conversation, not work: one member answers, a per-member
 * question invites up to three members in turn through {@link ConversationFocusService}, and the brain turn carries
 * the conversation-only flag so no tool call or task can start. Ambiguous plural/quoted/mention forms ask one short
 * clarification instead of guessing.
 *
 * <p>One body is not a crew: when hearing leaves exactly one companion a crew order is that companion's ordinary
 * line and nothing team-shaped happens. With several bodies, a divisible workload (today tree felling and mining)
 * is split once by {@code ServerCoordination} and dispensed through the shared team admission; the owner gets
 * exactly one acknowledgement and no body is asked to start the same work again. A workload this build cannot
 * divide keeps the typed refusal, so a crew order never turns into one body quietly doing the work alone.
 */
public final class TeamOrdersHandler {

    /** What {@link #intercept} did with one line, so voice can acknowledge a refusal honestly. */
    public enum Intercept {
        /** The line did not address the crew; ordinary routing continues. */
        NOT_HANDLED,
        /** The line was taken by the crew (delivered to one body, answered in group conversation, or a crew order started). */
        ACCEPTED,
        /** The line addressed the crew but was refused and reported on screen. */
        REFUSED,
        /** The group address was uncertain; one short clarification was asked and nothing was started. */
        CLARIFY
    }

    private TeamOrdersHandler() {}

    /**
     * Handles one line that explicitly addresses the crew before ordinary routing.
     *
     * @return how the line was consumed, so callers can acknowledge or continue routing
     */
    public static Intercept intercept(
            ServerRuntime runtime, ServerPlayer sender, String text, BrainEvent.Source source, boolean clearInput) {
        if (text == null) {
            return Intercept.NOT_HANDLED;
        }
        TeamOrders.CrewSpeech speech = TeamOrders.classify(text);
        if (speech.kind() == TeamOrders.CrewSpeechKind.NONE) {
            return Intercept.NOT_HANDLED;
        }
        if (!clearInput && speech.kind() == TeamOrders.CrewSpeechKind.ORDER) {
            ConversationFeedback.groupClarify(sender);
            return Intercept.CLARIFY;
        }
        return handle(runtime, sender, text, source, speech, true);
    }

    /**
     * Handles an unnamed follow-up of a valid crew focus without repeating the crew address.
     *
     * <p>A clear greeting/question continues as group conversation; a question or short confirmation stays with the
     * crew's leader; a divisible order reuses the shared crew allocation and any other order is handed to the
     * coordinator exactly once, without the explicit hand-off chat notice.
     */
    public static Intercept continueCrew(
            ServerRuntime runtime,
            ServerPlayer sender,
            String text,
            BrainEvent.Source source,
            List<CompanionRouting.Candidate> crew) {
        if (text == null || crew == null || crew.isEmpty()) {
            return Intercept.NOT_HANDLED;
        }
        TeamOrders.CrewSpeech speech = TeamOrders.classify(text);
        if (speech.kind() != TeamOrders.CrewSpeechKind.NONE) {
            // A clear crew address in the line itself belongs to the explicit path.
            if (speech.kind() == TeamOrders.CrewSpeechKind.ORDER
                    || speech.kind() == TeamOrders.CrewSpeechKind.GREETING
                    || speech.kind() == TeamOrders.CrewSpeechKind.SHARED_QUESTION
                    || speech.kind() == TeamOrders.CrewSpeechKind.EACH_QUESTION
                    || speech.kind() == TeamOrders.CrewSpeechKind.CLARIFY) {
                return handle(runtime, sender, text, source, speech, false);
            }
        }
        Audience audience = audienceOf(source);
        if (TeamOrders.looksLikeQuestion(text)) {
            return groupConversation(
                    runtime, sender, text, source, crew, TeamOrders.CrewSpeechKind.SHARED_QUESTION, false);
        }
        FollowOrders.Parsed follow = FollowOrders.parse(text);
        if (follow.isOrder()) {
            return crewFollow(runtime, sender, text, source, crew, follow, false, audience);
        }
        if (follow.isClarify()) {
            ConversationFeedback.groupClarify(sender);
            return Intercept.CLARIFY;
        }
        TeamWorkload.Parsed parsed = TeamWorkload.parse(text);
        if (parsed.workload() != TeamAssignment.Workload.UNSUPPORTED || TeamWorkload.namesGatheringWork(text)) {
            return crewOrder(runtime, sender, text, source, crew, parsed, false, audience);
        }
        return handOffOrder(runtime, sender, text, source, crew, false, audience);
    }

    private static Intercept handle(
            ServerRuntime runtime,
            ServerPlayer sender,
            String text,
            BrainEvent.Source source,
            TeamOrders.CrewSpeech speech,
            boolean explicitAddress) {
        Audience audience = audienceOf(source);
        return switch (speech.kind()) {
            case NONE -> Intercept.NOT_HANDLED;
            case CLARIFY -> {
                ConversationFeedback.groupClarify(sender);
                yield Intercept.CLARIFY;
            }
            case GREETING, SHARED_QUESTION, EACH_QUESTION -> {
                List<CompanionRouting.Candidate> crew = CompanionRouting.ownCrewInHearing(runtime, sender);
                if (crew.isEmpty()) {
                    yield refuseNoCrew(runtime, sender);
                }
                yield groupConversation(runtime, sender, text, source, crew, speech.kind(), explicitAddress);
            }
            case ORDER -> {
                String order = speech.content();
                String member = CompanionRouting.leadingName(runtime, sender, order);
                if (!member.isBlank() && !CompanionRouting.isConfiguredName(runtime, member)) {
                    yield memberOrder(runtime, sender, order, member, source, audience);
                }
                List<CompanionRouting.Candidate> crew = CompanionRouting.ownCrewInHearing(runtime, sender);
                if (crew.isEmpty()) {
                    yield refuseNoCrew(runtime, sender);
                }
                FollowOrders.Parsed follow = FollowOrders.parse(order);
                if (follow.isOrder()) {
                    yield crewFollow(runtime, sender, order, source, crew, follow, explicitAddress, audience);
                }
                if (follow.isClarify()) {
                    ConversationFeedback.groupClarify(sender);
                    yield Intercept.CLARIFY;
                }
                TeamWorkload.Parsed parsed = TeamWorkload.parse(order);
                yield crewOrder(runtime, sender, order, source, crew, parsed, explicitAddress, audience);
            }
        };
    }

    /** One member named after the crew address wins over the crew form. */
    private static Intercept memberOrder(
            ServerRuntime runtime,
            ServerPlayer sender,
            String order,
            String member,
            BrainEvent.Source source,
            Audience audience) {
        CompanionRouting.Picked picked = CompanionRouting.pick(runtime, sender, member);
        if (!picked.picked()) {
            if (picked.reason() == CompanionPicker.Reason.AMBIGUOUS) {
                sender.sendSystemMessage(Component.translatable("friendai.companion.ambiguous"));
                return Intercept.REFUSED;
            }
            sender.sendSystemMessage(Component.translatable("friendai.companion.too_far"));
            return Intercept.REFUSED;
        }
        String heard = AddressDetector.stripLeadingName(member, order);
        CompanionRouting.Candidate target = picked.candidate().orElseThrow();
        ConversationFeedback.voiceEcho(source, sender, order, ConversationFeedback.companionName(target.name()));
        runtime.conversationFocus().acceptedIndividual(runtime, sender, audience, target.id());
        CompanionRouting.deliver(runtime, sender, target.owner(), target.id(), heard, source, audience);
        return Intercept.ACCEPTED;
    }

    private static Intercept groupConversation(
            ServerRuntime runtime,
            ServerPlayer sender,
            String text,
            BrainEvent.Source source,
            List<CompanionRouting.Candidate> crew,
            TeamOrders.CrewSpeechKind kind,
            boolean explicitAddress) {
        Audience audience = audienceOf(source);
        runtime.conversationFocus().acceptedCrew(runtime, sender, audience, crew);
        List<CompanionRouting.Candidate> ordered = runtime.conversationFocus().orderedCrew(runtime, sender, crew);
        CompanionRouting.Candidate responder = ordered.getFirst();
        ConversationFeedback.voiceEcho(
                source,
                sender,
                text,
                explicitAddress ? ConversationFeedback.crew() : ConversationFeedback.companionName(responder.name()));
        if (kind == TeamOrders.CrewSpeechKind.EACH_QUESTION) {
            List<dev.friendai.foundation.companion.CompanionId> responders =
                    ordered.stream().map(CompanionRouting.Candidate::id).toList();
            runtime.conversationFocus().startEachRound(runtime, sender, audience, responders, text, source);
        } else {
            CompanionRouting.deliverConversation(
                    runtime, sender, sender.getUUID(), responder.id(), text, source, audience);
        }
        return Intercept.ACCEPTED;
    }

    private static Intercept crewOrder(
            ServerRuntime runtime,
            ServerPlayer sender,
            String order,
            BrainEvent.Source source,
            List<CompanionRouting.Candidate> crew,
            TeamWorkload.Parsed parsed,
            boolean explicitAddress,
            Audience audience) {
        if (crew.size() == 1) {
            // One body hearing the crew address is simply that body's order.
            CompanionRouting.Candidate only = crew.getFirst();
            ConversationFeedback.voiceEcho(source, sender, order, ConversationFeedback.companionName(only.name()));
            runtime.conversationFocus().acceptedCrew(runtime, sender, audience, crew);
            CompanionRouting.deliver(runtime, sender, sender.getUUID(), only.id(), order, source, audience);
            return Intercept.ACCEPTED;
        }
        if (parsed.workload() == TeamAssignment.Workload.UNSUPPORTED) {
            if (TeamWorkload.namesGatheringWork(order)) {
                sender.sendSystemMessage(
                        Components.of(UserMessage.of("friendai.team.unsupported", Integer.toString(crew.size()))));
                return Intercept.REFUSED;
            }
            return handOffOrder(runtime, sender, order, source, crew, explicitAddress, audience);
        }
        boolean started = runtime.coordination()
                .startCrewOrder(
                        sender,
                        crew.stream().map(CompanionRouting.Candidate::companion).toList(),
                        parsed);
        if (!started) {
            return Intercept.REFUSED;
        }
        runtime.conversationFocus().acceptedCrew(runtime, sender, audience, crew);
        ConversationFeedback.voiceEcho(source, sender, order, ConversationFeedback.crew());
        return Intercept.ACCEPTED;
    }

    private static Intercept handOffOrder(
            ServerRuntime runtime,
            ServerPlayer sender,
            String order,
            BrainEvent.Source source,
            List<CompanionRouting.Candidate> crew,
            boolean explicitAddress,
            Audience audience) {
        if (crew.size() == 1) {
            CompanionRouting.Candidate only = crew.getFirst();
            ConversationFeedback.voiceEcho(source, sender, order, ConversationFeedback.companionName(only.name()));
            CompanionRouting.deliver(runtime, sender, sender.getUUID(), only.id(), order, source, audience);
            runtime.conversationFocus().acceptedCrew(runtime, sender, audience, crew);
            return Intercept.ACCEPTED;
        }
        boolean forwarded = runtime.coordination()
                .forwardOwnerOrder(
                        sender,
                        crew.stream().map(CompanionRouting.Candidate::companion).toList(),
                        order,
                        source);
        if (!forwarded) {
            sender.sendSystemMessage(
                    Components.of(UserMessage.of("friendai.team.unsupported", Integer.toString(crew.size()))));
            return Intercept.REFUSED;
        }
        if (explicitAddress) {
            sender.sendSystemMessage(Components.of(UserMessage.of("friendai.team.handed_off")));
        }
        runtime.conversationFocus().acceptedCrew(runtime, sender, audience, crew);
        ConversationFeedback.voiceEcho(source, sender, order, ConversationFeedback.crew());
        return Intercept.ACCEPTED;
    }

    /** One companion addressed by an ordinary line that says "follow ..."; true when the line was consumed. */
    public static boolean interceptIndividualFollow(
            ServerRuntime runtime,
            ServerPlayer sender,
            CompanionRouting.Candidate target,
            String text,
            BrainEvent.Source source,
            Audience audience) {
        if (target == null || sender == null || !sender.getUUID().equals(target.owner())) {
            return false;
        }
        FollowOrders.Parsed parsed = FollowOrders.parse(text);
        if (parsed.kind() == FollowOrders.ResultKind.NONE) {
            return false;
        }
        if (parsed.isClarify()) {
            ConversationFeedback.groupClarify(sender);
            return true;
        }
        FollowTarget resolved = resolveFollowTarget(runtime, sender, parsed, audience);
        if (!resolved.error().isEmpty()) {
            sender.sendSystemMessage(
                    Components.of(UserMessage.of("friendai.team.follow_unavailable", resolved.name())));
            return true;
        }
        if (resolved.id() != null && resolved.id().equals(target.id())) {
            sender.sendSystemMessage(Components.of(UserMessage.of("friendai.team.follow_unavailable", target.name())));
            return true;
        }
        ToolCall call = followCall(resolved);
        ToolResult result = runtime.sessions()
                .runOwnerOrder(target.companion(), call, sender.getName().getString());
        if (result.error()) {
            sender.sendSystemMessage(Component.translatable("friendai.local_order.failed", result.content()));
        } else {
            sender.sendSystemMessage(Components.of(UserMessage.of("friendai.team.following", resolved.name())));
        }
        return true;
    }

    private record FollowTarget(CompanionId id, String name, boolean owner, boolean leaderRole, String error) {}

    private static ToolCall followCall(FollowTarget target) {
        JsonObject args = new JsonObject();
        if (target.leaderRole()) {
            args.addProperty("name", "leader");
        } else if (!target.owner() && target.id() != null) {
            args.addProperty("name", target.name());
        }
        return new ToolCall("follow-" + UUID.randomUUID(), "follow_player", args, args.toString(), null);
    }

    private static FollowTarget resolveFollowTarget(
            ServerRuntime runtime, ServerPlayer sender, FollowOrders.Parsed parsed, Audience audience) {
        UUID owner = sender.getUUID();
        var roster = runtime.companions().roster().roster();
        if (parsed.target() == FollowOrders.TargetKind.OWNER) {
            return new FollowTarget(null, sender.getName().getString(), true, false, "");
        }
        if (parsed.target() == FollowOrders.TargetKind.FOCUSED) {
            var focused = runtime.conversationFocus().focusedIndividual(runtime, sender, audience);
            if (focused.isEmpty()) {
                return new FollowTarget(null, "that companion", false, false, "no focused companion");
            }
            String shown = roster.entry(focused.get())
                    .map(dev.friendai.foundation.companion.CompanionRoster.Entry::name)
                    .filter(name -> !name.isBlank())
                    .orElse(focused.get().toString());
            return checkLoaded(runtime, sender, focused.get(), shown, false);
        }
        if (parsed.target() == FollowOrders.TargetKind.LEADER) {
            CompanionId leader = roster.primaryId(owner).orElse(null);
            if (leader == null) {
                return new FollowTarget(null, "the leader", false, true, "the crew has no leader yet");
            }
            String shown = roster.entry(leader)
                    .map(dev.friendai.foundation.companion.CompanionRoster.Entry::name)
                    .filter(name -> !name.isBlank())
                    .orElse("the leader");
            return checkLoaded(runtime, sender, leader, shown, true);
        }
        var entry = roster.findByName(owner, parsed.name()).orElse(null);
        if (entry == null) {
            return new FollowTarget(null, parsed.name(), false, false, "no such companion");
        }
        return checkLoaded(runtime, sender, entry.id(), entry.name(), false);
    }

    private static FollowTarget checkLoaded(
            ServerRuntime runtime, ServerPlayer sender, CompanionId id, String shown, boolean leaderRole) {
        var body = runtime.companions().findById(id).orElse(null);
        if (body == null || !body.isAlive() || body.isRemoved() || body.level() != sender.level()) {
            return new FollowTarget(null, shown, false, leaderRole, "the companion is not here right now");
        }
        return new FollowTarget(id, shown, false, leaderRole, "");
    }

    private static Intercept crewFollow(
            ServerRuntime runtime,
            ServerPlayer sender,
            String order,
            BrainEvent.Source source,
            List<CompanionRouting.Candidate> crew,
            FollowOrders.Parsed parsed,
            boolean explicitAddress,
            Audience audience) {
        FollowTarget target = resolveFollowTarget(runtime, sender, parsed, audience);
        if (!target.error().isEmpty()) {
            sender.sendSystemMessage(Components.of(UserMessage.of("friendai.team.follow_unavailable", target.name())));
            return Intercept.REFUSED;
        }
        List<CompanionRouting.Candidate> followers = new ArrayList<>();
        for (CompanionRouting.Candidate candidate : crew) {
            if (target.id() == null || !candidate.id().equals(target.id())) {
                followers.add(candidate);
            }
        }
        if (followers.isEmpty()) {
            sender.sendSystemMessage(Components.of(UserMessage.of("friendai.team.follow_unavailable", target.name())));
            return Intercept.REFUSED;
        }
        ToolCall call = followCall(target);
        int applied = 0;
        for (CompanionRouting.Candidate follower : followers) {
            ToolResult result = runtime.sessions()
                    .runOwnerOrder(follower.companion(), call, sender.getName().getString());
            if (!result.error()) applied++;
        }
        if (applied == 0) {
            sender.sendSystemMessage(Components.of(UserMessage.of("friendai.team.follow_unavailable", target.name())));
            return Intercept.REFUSED;
        }
        if (explicitAddress) {
            sender.sendSystemMessage(Components.of(UserMessage.of("friendai.team.following", target.name())));
        }
        runtime.conversationFocus().acceptedCrew(runtime, sender, audience, followers);
        ConversationFeedback.voiceEcho(
                source,
                sender,
                order,
                explicitAddress ? ConversationFeedback.crew() : ConversationFeedback.companionName(target.name()));
        return Intercept.ACCEPTED;
    }

    private static Intercept refuseNoCrew(ServerRuntime runtime, ServerPlayer sender) {
        boolean owns = CompanionRouting.candidates(runtime, sender).stream()
                .anyMatch(candidate -> candidate.owner().equals(sender.getUUID()));
        sender.sendSystemMessage(
                Component.translatable(owns ? "friendai.companion.too_far" : "friendai.voice.need_companion"));
        return Intercept.REFUSED;
    }

    private static Audience audienceOf(BrainEvent.Source source) {
        return AudienceOrigin.of(source == BrainEvent.Source.VOICE);
    }
}
