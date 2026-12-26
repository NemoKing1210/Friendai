package dev.friendai.server.agent.chat;

import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.features.conversation.*;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import java.util.Optional;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/** Sends chat messages addressed to a companion to the companion that should hear them. */
public final class ChatRouter {
    private ChatRouter() {}

    public static void register() {
        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> {
            var server = sender.level().getServer();
            if (server != null) {
                ServerRuntimeRegistry.find(server)
                        .ifPresent(runtime -> onChat(runtime, sender, message.signedContent()));
            }
        });
    }

    /**
     * Routes one line.
     *
     * <p>An addressed line names a companion: by the chat prefix, or by opening with one of the speaker's
     * companions' names. That name wins over proximity, is stripped before the brain reads the order, and an
     * ambiguous name asks instead of guessing. A crew address takes the crew path; an unnamed follow-up continues
     * the stored conversation focus for this channel; otherwise an unaddressed line only reaches the speaker's own
     * nearby companion when {@code listenAll} is on.
     */
    public static void onChat(ServerRuntime runtime, ServerPlayer player, String text) {
        boolean ownNear = CompanionRouting.ownWithinHearing(runtime, player);
        // An owner's yes or no to a pending small-chore offer is resolved before the brain sees the line, and only
        // for the owner within hearing of the offering companion.
        if (runtime.activityOffers().answer(runtime, player, text)) {
            return;
        }
        // A yes/no answer to a pending trust request is handled before any companion sees the line,
        // but only when the companion is close enough to have heard it.
        if (ownNear && runtime.trust().answer(player, text)) {
            return;
        }
        ServerConfig cfg = runtime.config();
        AddressDetector detector = new AddressDetector(cfg.chat.prefix, cfg.chat.prefix, false, false);
        Optional<String> prefixed = detector.match(text);
        String addressedText = prefixed.orElse(text);
        String named = CompanionRouting.leadingName(runtime, player, addressedText);
        // The configured default name is how a player addresses their crew as a whole: it routes by proximity
        // exactly as an unaddressed line does, and still reaches nobody when no companion is in hearing.
        boolean byDefaultName = !named.isBlank() && CompanionRouting.isConfiguredName(runtime, named);
        String explicitName = !named.isBlank() && !byDefaultName ? named : "";
        String routeText = byDefaultName ? AddressDetector.stripLeadingName(named, addressedText) : addressedText;
        ConversationRouter.Result routed = ConversationRouter.resolve(
                runtime,
                player,
                routeText,
                BrainEvent.Source.CHAT,
                explicitName,
                byDefaultName,
                prefixed.isPresent(),
                cfg.chat.listenAll,
                true);
        switch (routed.outcome()) {
            case INDIVIDUAL -> {
                CompanionRouting.Candidate target = routed.target();
                String heard = routed.heard();
                runtime.conversationFocus().acceptedIndividual(runtime, player, AudienceOrigin.of(false), target.id());
                if (TeamOrdersHandler.interceptIndividualFollow(
                        runtime, player, target, heard, BrainEvent.Source.CHAT, AudienceOrigin.of(false))) {
                    return;
                }
                if (LocalOrderExecutor.tryRun(
                        runtime,
                        player,
                        target.owner(),
                        heard,
                        target.id(),
                        dev.friendai.foundation.conversation.Audience.PUBLIC)) {
                    return;
                }
                CompanionRouting.deliver(
                        runtime,
                        player,
                        target.owner(),
                        target.id(),
                        heard,
                        BrainEvent.Source.CHAT,
                        AudienceOrigin.of(false));
            }
            case CLARIFY_GROUP -> ConversationFeedback.groupClarify(player);
            case CLARIFY_FOCUS -> ConversationFeedback.focusLost(player);
            case AMBIGUOUS_NAME -> player.sendSystemMessage(Component.translatable("friendai.companion.ambiguous"));
            case UNAVAILABLE_NAME -> {
                if (prefixed.isPresent() || (!named.isBlank() && !byDefaultName)) {
                    // The line was addressed to a companion, but no reachable one can hear it.
                    player.sendSystemMessage(Component.translatable("friendai.companion.too_far"));
                }
            }
            case NOTHING -> {
                // The configured name is a crew address, so nobody reached it. Its owner still learns why instead of
                // silence when a body of theirs exists but stands out of earshot, exactly as a typed companion name
                // says.
                if (byDefaultName && runtime.companions().roster().roster().countedSlots(player.getUUID()) > 0) {
                    player.sendSystemMessage(Component.translatable("friendai.companion.too_far"));
                }
            }
            case CREW_ACCEPTED, CREW_REFUSED, CREW_CLARIFY -> {
                // TeamOrdersHandler delivered or reported the line itself.
            }
        }
    }
}
