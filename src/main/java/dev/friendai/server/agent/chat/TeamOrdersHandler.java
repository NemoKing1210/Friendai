package dev.friendai.server.agent.chat;

import dev.friendai.agent.chat.TeamOrders;
import dev.friendai.agent.chat.TeamWorkload;
import dev.friendai.agent.coordination.TeamAssignment;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.common.Components;
import dev.friendai.features.conversation.AudienceOrigin;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.List;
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
 * <p>One body is not a crew: when hearing leaves exactly one companion the order is that companion's ordinary line
 * and nothing team-shaped happens. With several bodies, a divisible workload (today tree felling) is split once by
 * {@code ServerCoordination} and dispensed through the shared team admission; the owner gets exactly one
 * acknowledgement and no body is asked to start the same work again. A workload this build cannot divide keeps the
 * typed refusal, so a crew order never turns into one body quietly doing the work alone.
 */
public final class TeamOrdersHandler {

    /** What {@link #intercept} did with one line, so voice can acknowledge a refusal honestly. */
    public enum Intercept {
        /** The line did not address the crew; ordinary routing continues. */
        NOT_HANDLED,
        /** The line was taken by the crew (delivered to one body, handed off, or a crew order started). */
        ACCEPTED,
        /** The line addressed the crew but was refused and reported on screen. */
        REFUSED
    }

    private TeamOrdersHandler() {}

    /**
     * Handles one line before ordinary routing.
     *
     * @return whether the line addressed the crew and this method consumed it, and whether it was accepted
     */
    public static Intercept intercept(
            ServerRuntime runtime, ServerPlayer sender, String text, BrainEvent.Source source) {
        if (text == null || !TeamOrders.isTeamAddress(text)) {
            return Intercept.NOT_HANDLED;
        }
        String order = TeamOrders.parse(text).orElse(null);
        if (order == null) {
            // "everyone!" names the crew but asks for nothing; let an ordinary picker read it as a sentence.
            return Intercept.NOT_HANDLED;
        }
        if (!CompanionRouting.leadingName(runtime, sender, order, true).isEmpty()) {
            // A member address anywhere in the parsed order ("Everyone, Ada, come here") wins over the crew form; the
            // crew words are stripped first, so the name check must read the order that will actually be delivered.
            return Intercept.NOT_HANDLED;
        }
        List<CompanionRouting.Candidate> crew = CompanionRouting.ownCrewInHearing(runtime, sender);
        if (crew.isEmpty()) {
            boolean owns = CompanionRouting.candidates(runtime, sender).stream()
                    .anyMatch(candidate -> candidate.owner().equals(sender.getUUID()));
            sender.sendSystemMessage(
                    Component.translatable(owns ? "friendai.companion.too_far" : "friendai.voice.need_companion"));
            return Intercept.REFUSED;
        }
        if (crew.size() == 1) {
            // One body hearing the crew address is simply that body's order.
            CompanionRouting.deliver(
                    runtime,
                    sender,
                    sender.getUUID(),
                    crew.getFirst().id(),
                    order,
                    source,
                    AudienceOrigin.of(source == BrainEvent.Source.VOICE));
            return Intercept.ACCEPTED;
        }
        TeamWorkload.Parsed parsed = TeamWorkload.parse(order);
        if (parsed.workload() == TeamAssignment.Workload.UNSUPPORTED) {
            if (TeamWorkload.namesGatheringWork(order)) {
                // A gathering verb with no supported target is an incomplete divisible order, not a general task.
                sender.sendSystemMessage(
                        Components.of(UserMessage.of("friendai.team.unsupported", Integer.toString(crew.size()))));
                return Intercept.REFUSED;
            }
            boolean forwarded = runtime.coordination()
                    .forwardOwnerOrder(
                            sender,
                            crew.stream()
                                    .map(CompanionRouting.Candidate::companion)
                                    .toList(),
                            order,
                            source);
            if (!forwarded) {
                sender.sendSystemMessage(
                        Components.of(UserMessage.of("friendai.team.unsupported", Integer.toString(crew.size()))));
                return Intercept.REFUSED;
            }
            sender.sendSystemMessage(Components.of(UserMessage.of("friendai.team.handed_off")));
            return Intercept.ACCEPTED;
        }
        runtime.coordination()
                .startCrewOrder(
                        sender,
                        crew.stream().map(CompanionRouting.Candidate::companion).toList(),
                        parsed);
        return Intercept.ACCEPTED;
    }
}
